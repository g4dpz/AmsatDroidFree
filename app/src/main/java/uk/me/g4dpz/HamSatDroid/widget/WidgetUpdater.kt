// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.widget

import android.content.Context
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp
import uk.me.g4dpz.HamSatDroid.data.LocationText
import uk.me.g4dpz.HamSatDroid.data.createAggregatedKepsRepository
import uk.me.g4dpz.HamSatDroid.data.createKepsRepository
import uk.me.g4dpz.HamSatDroid.domain.HomeLocation
import uk.me.g4dpz.HamSatDroid.domain.MergedPassCalculator
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import uk.me.g4dpz.HamSatDroid.domain.SatelliteChoice
import uk.me.g4dpz.HamSatDroid.domain.SatelliteMotion
import uk.me.g4dpz.satellite.GroundStationPosition
import uk.me.g4dpz.satellite.InvalidTleException
import uk.me.g4dpz.satellite.PassPredictor
import uk.me.g4dpz.satellite.SatNotFoundException
import uk.me.g4dpz.satellite.TLE
import java.time.Instant
import java.util.Date

/**
 * Works out what the next-pass widget should show, using the same prediction code as the app. The decision of which
 * state to show is a pure function ([decide]) so it can be unit tested; [compute] wires in the stored keps, the last
 * selected satellite (or chosen satellites in [PassesMode.MINE]) and the home location.
 */
object WidgetUpdater {

    /**
     * The widget state for the given inputs, without any prediction: whether there is a location, a selected
     * satellite in the keps, and (when a pass was found) the pass. [nextPass] is the result of running the predictor,
     * or null if none/failed; it is only consulted when a location and satellite are present.
     */
    fun decide(
        latitude: Double?,
        longitude: Double?,
        tle: TLE?,
        nextPass: PassSummary?,
        predictionFailed: Boolean,
    ): WidgetState = when {
        latitude == null || longitude == null -> WidgetState.NoLocation
        tle == null -> WidgetState.NoSatellite
        predictionFailed -> WidgetState.Error
        nextPass == null -> WidgetState.Error
        else -> WidgetState.Ready(tle.name, nextPass)
    }

    /** Loads the current data and computes the state. Safe to call off the main thread (it does I/O and prediction). */
    suspend fun compute(context: Context, nowMillis: Long = System.currentTimeMillis()): WidgetState {
        val settings = (context.applicationContext as HamSatDroidApp).settings
        val latitude = LocationText.toDegrees(settings.homeLat.value)
        val longitude = LocationText.toDegrees(settings.homeLon.value)
        if (latitude == null || longitude == null) return WidgetState.NoLocation
        if (!HomeLocation.isSet(settings.homeLat.value, settings.homeLon.value)) return WidgetState.NoLocation

        val allTles = createAggregatedKepsRepository(context).loadTles()
            ?: createKepsRepository(context).load().tles
        if (settings.passesMode.value == PassesMode.MINE) {
            return computeMerged(
                allTles, settings.mySatellites.value, latitude, longitude, nowMillis, settings.overviewMinElevation.value,
            )
        }

        val catnum = settings.selectedCatnum.value.takeIf { it > 0 }
        val tle = catnum?.let { c -> allTles.firstOrNull { it.catnum == c } }
        if (tle == null) return WidgetState.NoSatellite

        return try {
            if (SatelliteMotion.isStationary(tle)) {
                // No pass search for a satellite that never crosses the horizon; show where it sits instead.
                return WidgetState.Stationary(tle.name, SatelliteMotion.fixedPosition(tle, latitude, longitude, Date(nowMillis)))
            }
            val predictor = PassPredictor(tle, GroundStationPosition(latitude, longitude, 0.0))
            val pass = predictor.nextSatPass(Date(nowMillis))
            // The library reports "nothing" as a pass with zero max elevation.
            if (pass.maxEl == 0.0) {
                WidgetState.Error
            } else {
                WidgetState.Ready(tle.name, PassSummary.from(pass, tle.catnum, tle.name))
            }
        } catch (e: InvalidTleException) {
            WidgetState.Error
        } catch (e: SatNotFoundException) {
            WidgetState.Error
        } catch (e: RuntimeException) {
            WidgetState.Error
        }
    }

    /**
     * Earliest upcoming (or in-progress) pass across the user's chosen satellites, for [PassesMode.MINE] (M5): the
     * same calculation as the merged list ([MergedPassCalculator], in parallel, Next pass only), so it applies the
     * same minimum elevation and the widget shows the pass at the top of that list. Falls back to an Always up
     * stationary satellite when no chosen satellite has a pass; a stationary satellite below the horizon is never
     * shown (the merged list leaves it out too).
     */
    suspend fun computeMerged(
        allTles: List<TLE>,
        chosen: Set<Int>,
        latitude: Double,
        longitude: Double,
        nowMillis: Long,
        minElevationDeg: Int = 0,
        calculator: MergedPassCalculator = MergedPassCalculator(),
    ): WidgetState {
        if (SatelliteChoice.forSearch(allTles, chosen).tles.isEmpty()) return WidgetState.NoSatellite
        val result = calculator.calculate(
            allTles = allTles,
            chosen = chosen,
            latitude = latitude,
            longitude = longitude,
            start = Instant.ofEpochMilli(nowMillis),
            hoursAhead = 0,
            minElevationDeg = minElevationDeg,
            noPassSearchHours = NO_PASS_SEARCH_HOURS,
        )
        val earliest = result.passes.minByOrNull { it.summary.start }?.summary
        val alwaysUp = result.alwaysUp.firstOrNull()
        return when {
            earliest != null -> WidgetState.Ready(earliest.satName, earliest)
            alwaysUp != null -> WidgetState.Stationary(alwaysUp.name, alwaysUp.position)
            else -> WidgetState.Error
        }
    }

    /** How far ahead a minimum-elevation search looks, as on the passes screen. */
    private const val NO_PASS_SEARCH_HOURS = 24
}
