// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.widget

import android.content.Context
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp
import uk.me.g4dpz.HamSatDroid.data.LocationText
import uk.me.g4dpz.HamSatDroid.data.createKepsRepository
import uk.me.g4dpz.HamSatDroid.domain.CalcResult
import uk.me.g4dpz.HamSatDroid.domain.HomeLocation
import uk.me.g4dpz.HamSatDroid.domain.PassCalculator
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import uk.me.g4dpz.HamSatDroid.domain.SatelliteChoice
import uk.me.g4dpz.HamSatDroid.domain.SatelliteMotion
import uk.me.g4dpz.satellite.GroundStationPosition
import uk.me.g4dpz.satellite.InvalidTleException
import uk.me.g4dpz.satellite.PassPredictor
import uk.me.g4dpz.satellite.SatNotFoundException
import uk.me.g4dpz.satellite.TLE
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
    fun compute(context: Context, nowMillis: Long = System.currentTimeMillis()): WidgetState {
        val settings = (context.applicationContext as HamSatDroidApp).settings
        val latitude = LocationText.toDegrees(settings.homeLat.value)
        val longitude = LocationText.toDegrees(settings.homeLon.value)
        if (latitude == null || longitude == null) return WidgetState.NoLocation
        if (!HomeLocation.isSet(settings.homeLat.value, settings.homeLon.value)) return WidgetState.NoLocation

        val allTles = createKepsRepository(context).load().tles
        if (settings.passesMode.value == PassesMode.MINE) {
            return computeMerged(allTles, settings.mySatellites.value, latitude, longitude, nowMillis)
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
     * Earliest upcoming (or in-progress) pass across the user's chosen satellites, for [PassesMode.MINE] (M5).
     * Falls back to an Always up stationary satellite when no chosen satellite has passes.
     */
    fun computeMerged(
        allTles: List<TLE>,
        chosen: Set<Int>,
        latitude: Double,
        longitude: Double,
        nowMillis: Long,
        calculator: PassCalculator = PassCalculator(),
    ): WidgetState {
        val selection = SatelliteChoice.forSearch(allTles, chosen)
        if (selection.tles.isEmpty()) return WidgetState.NoSatellite

        val now = Date(nowMillis)
        var earliest: PassSummary? = null
        var firstStationaryUp: WidgetState.Stationary? = null
        var firstStationaryDown: WidgetState.Stationary? = null

        for (tle in selection.tles) {
            when (val result = calculator.calculate(tle, latitude, longitude, now, 0)) {
                is CalcResult.Passes -> {
                    val pass = result.passes.firstOrNull()?.let { PassSummary.from(it, tle.catnum, tle.name) } ?: continue
                    if (earliest == null || pass.start.isBefore(earliest.start)) {
                        earliest = pass
                    }
                }
                is CalcResult.Stationary -> {
                    val state = WidgetState.Stationary(tle.name, result.position)
                    if (result.position.isUp && firstStationaryUp == null) firstStationaryUp = state
                    else if (!result.position.isUp && firstStationaryDown == null) firstStationaryDown = state
                }
                else -> Unit
            }
        }
        return when {
            earliest != null -> WidgetState.Ready(earliest.satName, earliest)
            firstStationaryUp != null -> firstStationaryUp
            firstStationaryDown != null -> firstStationaryDown
            else -> WidgetState.Error
        }
    }
}
