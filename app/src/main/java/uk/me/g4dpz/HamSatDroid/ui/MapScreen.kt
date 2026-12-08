// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.domain.GeoPoint
import uk.me.g4dpz.HamSatDroid.domain.MapProjection
import uk.me.g4dpz.HamSatDroid.domain.TimedGeoPoint
import uk.me.g4dpz.HamSatDroid.ui.components.KeepScreenOn
import uk.me.g4dpz.HamSatDroid.utils.IaruLocator
import uk.me.g4dpz.satellite.SatelliteFactory
import java.util.Date
import kotlin.math.abs

/** How often the satellite marker and its footprint move. */
private const val POSITION_REFRESH_MILLIS = 1_000L

/** The ground track slides forward every 30 seconds (matching its 30-second sample spacing). */
private const val TRACK_REFRESH_MILLIS = 30_000L

/** What the map needs about the satellite right now. */
private data class MapReading(
    val subPoint: GeoPoint,
    val footprint: List<GeoPoint>,
    val rangeKm: Double,
)

/**
 * The map view as a piece that can be placed on its own screen or in a pane: the satellite's ground track for about
 * three orbits, its footprint and position, and the home location, with the latitude, longitude and range as text. The
 * position updates every second while it is visible. It does not scroll by itself.
 */
@Composable
fun MapContent(viewModel: AppViewModel, state: AppUiState, keepScreenOn: Boolean, modifier: Modifier = Modifier) {
    val formats = rememberDisplayFormats()
    val settings = (LocalContext.current.applicationContext as HamSatDroidApp).settings
    val activeCatnum = state.activeCatnum
    val tle = remember(activeCatnum, state.satellites) { activeCatnum?.let(viewModel::tleFor) }
    val satellite = remember(tle) { tle?.let { SatelliteFactory.createSatellite(it) } }
    val homeLat by settings.homeLat.state.collectAsStateWithLifecycle()
    val homeLon by settings.homeLon.state.collectAsStateWithLifecycle()
    val home = remember(homeLat, homeLon) { viewModel.newGroundStation() }
    val homePoint = remember(home) { home?.let { GeoPoint(it.latitude, it.longitude) } }
    val homeGridSquare = remember(home) { home?.let { IaruLocator(it.latitude, it.longitude).toMaidenhead() } }
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapCentre by viewModel.mapCentreDeg.collectAsStateWithLifecycle()

    // Live 1-second position and footprint: kept as State<MapReading?> so updates redraw WorldMap and the readout
    // below without recomposing MapContent or rebuilding the ground track path.
    val readingState = produceState<MapReading?>(null, satellite, homeLat, homeLon, lifecycleOwner) {
        val s = satellite
        if (s == null) {
            value = null
            return@produceState
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val station = viewModel.newGroundStation()
            if (station == null) {
                value = null
                return@repeatOnLifecycle
            }
            while (true) {
                value = withContext(Dispatchers.Default) {
                    val pos = s.getPosition(station, Date())
                    MapReading(
                        subPoint = GeoPoint(Math.toDegrees(pos.latitude), Math.toDegrees(pos.longitude)),
                        footprint = MapProjection.footprint(pos.rangeCircle),
                        rangeKm = pos.range,
                    )
                }
                delay(POSITION_REFRESH_MILLIS)
            }
        }
    }

    // About three orbits from now: slides forward every 30 s (propagating ~1 new point) rather than recalculating all ~600.
    val track by produceState<List<GeoPoint>?>(null, tle, homeLat, homeLon, lifecycleOwner) {
        val t = tle
        if (t == null) {
            value = null
            return@produceState
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val station = viewModel.newGroundStation()
            if (station == null) {
                value = null
                return@repeatOnLifecycle
            }
            val trackSat = SatelliteFactory.createSatellite(t)
            val orbitMinutes = (24 * 60 / t.meanmo).toInt()
            var samples = emptyList<TimedGeoPoint>()
            while (true) {
                val updated = withContext(Dispatchers.Default) {
                    MapProjection.slideGroundTrack(samples, trackSat, station, System.currentTimeMillis(), orbitMinutes * 3)
                }
                samples = updated
                value = updated.map { it.point }
                delay(TRACK_REFRESH_MILLIS)
            }
        }
    }

    KeepScreenOn(keepScreenOn)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (tle == null) {
            Text(stringResource(R.string.map_no_satellite), style = MaterialTheme.typography.bodyMedium)
        }

        WorldMap(
            track = track,
            footprint = { readingState.value?.footprint },
            satellite = { readingState.value?.subPoint },
            home = homePoint,
            modifier = Modifier.fillMaxWidth(),
            centreLongitudeDeg = mapCentre,
        )

        if (home != null && homeGridSquare != null) {
            Column {
                Text(geoLine(R.string.map_home_latitude, home.latitude, true, formats))
                Text(geoLine(R.string.map_home_longitude, home.longitude, false, formats))
                Text(stringResource(R.string.sky_home_gridsquare, homeGridSquare))
            }
        }
        SatelliteMapReadout(readingState, formats)
    }
}

/** Reads [readingState] in its own scope so 1-second updates recompose only these three lines. */
@Composable
private fun SatelliteMapReadout(readingState: State<MapReading?>, formats: DisplayFormats) {
    val r = readingState.value ?: return
    // The library reports longitude 0..360; show it as -180..180 with E or W.
    val lon = if (r.subPoint.longitudeDeg > 180.0) r.subPoint.longitudeDeg - 360.0 else r.subPoint.longitudeDeg
    Column {
        Text(geoLine(R.string.map_satellite_latitude, r.subPoint.latitudeDeg, true, formats))
        Text(geoLine(R.string.map_satellite_longitude, lon, false, formats))
        Text(stringResource(R.string.sky_range, formats.integer(r.rangeKm)))
    }
}

/** The map as a screen of its own, with a back arrow. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(viewModel: AppViewModel, keepScreenOn: Boolean, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.activeSatelliteName ?: stringResource(R.string.nav_map)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        MapContent(
            viewModel, state, keepScreenOn,
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
        )
    }
}

/** For example "Home latitude: 51.5° N". */
@Composable
private fun geoLine(labelRes: Int, value: Double, isLatitude: Boolean, formats: DisplayFormats): String {
    val direction = stringResource(
        when {
            isLatitude && value >= 0 -> R.string.compass_north
            isLatitude -> R.string.compass_south
            value >= 0 -> R.string.compass_east
            else -> R.string.compass_west
        }
    )
    return stringResource(R.string.map_geo_value, stringResource(labelRes), formats.oneDecimal(abs(value)), direction)
}
