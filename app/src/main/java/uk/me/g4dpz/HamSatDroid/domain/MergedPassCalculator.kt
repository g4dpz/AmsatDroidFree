// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uk.me.g4dpz.satellite.SatPassTime
import uk.me.g4dpz.satellite.TLE
import java.time.Instant
import java.util.Date

/** A stationary (geostationary) satellite that is always above the horizon from the home location. */
data class AlwaysUpSatellite(
    val catnum: Int,
    val name: String,
    val position: SatelliteMotion.FixedPosition,
)

/** One calculated pass paired with its raw library record (needed for saving in PassStore). */
data class CalculatedPass(
    val summary: PassSummary,
    val raw: SatPassTime,
)

/** Result of calculating passes for all chosen satellites together. */
data class MergedPassResult(
    val passes: List<CalculatedPass>,
    val alwaysUp: List<AlwaysUpSatellite>,
    /** Chosen satellites missing from the current elements, with bad elements, or that never rise from here. */
    val leftOutCount: Int,
    /** Names of chosen satellites in the current elements older than [ElementAge.STALE_AFTER_DAYS], sorted by name. */
    val staleSatellites: List<String>,
    /** True when at least one satellite had passes in Next-pass-only mode, but none reached the minimum elevation. */
    val anyBelowMinimum: Boolean,
)

/**
 * Calculates passes for every chosen satellite in parallel and merges them into one AOS-ordered list.
 *
 * Each satellite runs with its own [uk.me.g4dpz.satellite.PassPredictor] and
 * [uk.me.g4dpz.satellite.GroundStationPosition] (via [PassCalculator]), matching [OverviewCalculator]'s concurrency
 * model.
 */
class MergedPassCalculator(
    private val passCalculator: PassCalculator = PassCalculator(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(
        Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    ),
) {
    private sealed interface OneOutcome {
        data class Passes(val passes: List<CalculatedPass>) : OneOutcome
        data class AlwaysUp(val satellite: AlwaysUpSatellite) : OneOutcome
        data object BelowMinimum : OneOutcome
        data object LeftOut : OneOutcome
    }

    suspend fun calculate(
        allTles: List<TLE>,
        chosen: Set<Int>,
        latitude: Double,
        longitude: Double,
        start: Instant,
        hoursAhead: Int,
        minElevationDeg: Int,
        noPassSearchHours: Int = 24,
        progressIntervalMillis: Long = PROGRESS_INTERVAL_MILLIS,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): MergedPassResult {
        val selection = SatelliteChoice.forSearch(allTles, chosen)
        val stale = staleNames(selection.tles, start.toEpochMilli())
        val total = selection.tles.size
        if (total == 0) {
            return MergedPassResult(
                passes = emptyList(),
                alwaysUp = emptyList(),
                leftOutCount = selection.missing,
                staleSatellites = emptyList(),
                anyBelowMinimum = false,
            )
        }

        val allPasses = ArrayList<CalculatedPass>()
        val alwaysUp = ArrayList<AlwaysUpSatellite>()
        var rejected = 0
        var anyBelowMinimum = false
        var done = 0
        val intervalNanos = progressIntervalMillis.coerceAtLeast(0L) * 1_000_000L
        var lastReportNanos = System.nanoTime()

        channelFlow {
            for (tle in selection.tles) {
                launch(dispatcher) {
                    ensureActive()
                    val outcome = calculateOne(
                        tle = tle,
                        latitude = latitude,
                        longitude = longitude,
                        start = start,
                        hoursAhead = hoursAhead,
                        minElevationDeg = minElevationDeg,
                        noPassSearchHours = noPassSearchHours,
                        keepGoing = { isActive },
                    )
                    send(outcome)
                }
            }
        }.collect { outcome ->
            done++
            when (outcome) {
                is OneOutcome.Passes -> allPasses.addAll(outcome.passes)
                is OneOutcome.AlwaysUp -> alwaysUp.add(outcome.satellite)
                OneOutcome.BelowMinimum -> anyBelowMinimum = true
                OneOutcome.LeftOut -> rejected++
            }
            val nowNanos = System.nanoTime()
            if (done == total || intervalNanos == 0L || nowNanos - lastReportNanos >= intervalNanos) {
                lastReportNanos = nowNanos
                onProgress(done, total)
            }
        }

        allPasses.sortWith(compareBy<CalculatedPass> { it.summary.start }.thenBy { it.summary.satName })
        alwaysUp.sortWith(SatelliteOrder.byName { it.name })
        return MergedPassResult(
            passes = allPasses,
            alwaysUp = alwaysUp,
            leftOutCount = selection.missing + rejected,
            staleSatellites = stale,
            anyBelowMinimum = anyBelowMinimum,
        )
    }

    private fun calculateOne(
        tle: TLE,
        latitude: Double,
        longitude: Double,
        start: Instant,
        hoursAhead: Int,
        minElevationDeg: Int,
        noPassSearchHours: Int,
        keepGoing: () -> Boolean,
    ): OneOutcome {
        val startDate = Date.from(start)
        val result = if (hoursAhead == 0 && minElevationDeg > 0) {
            passCalculator.nextPassReaching(
                tle, latitude, longitude, startDate, minElevationDeg, noPassSearchHours, keepGoing,
            )
        } else {
            passCalculator.calculate(tle, latitude, longitude, startDate, hoursAhead)
        }
        return when (result) {
            is CalcResult.Passes -> {
                val filtered = if (hoursAhead > 0) {
                    val windowEnd = start.plusSeconds(hoursAhead * 3600L)
                    // Match OverviewCalculator: drop the extra pass the library returns after the window ends.
                    result.passes.filter {
                        it.startTime.toInstant().isBefore(windowEnd) && it.endTime.toInstant().isAfter(start)
                    }
                } else {
                    result.passes.take(1)
                }
                OneOutcome.Passes(filtered.map { CalculatedPass(PassSummary.from(it, tle.catnum, tle.name), it) })
            }
            is CalcResult.Stationary -> {
                if (result.position.isUp) OneOutcome.AlwaysUp(AlwaysUpSatellite(tle.catnum, tle.name, result.position))
                else OneOutcome.LeftOut
            }
            is CalcResult.NoPassReaches -> OneOutcome.BelowMinimum
            CalcResult.NoPasses,
            CalcResult.BadElements,
            CalcResult.UnknownSatellite,
            is CalcResult.Error -> OneOutcome.LeftOut
        }
    }

    companion object {
        /** Coalesces rapid per-satellite completions so large runs do not flood Compose with state updates. */
        const val PROGRESS_INTERVAL_MILLIS = 50L

        /** Chosen satellites in [allTles] that are stationary and currently above the horizon from [latitude]/[longitude]. */
        fun alwaysUp(
            allTles: List<TLE>,
            chosen: Set<Int>,
            latitude: Double,
            longitude: Double,
            at: Instant,
        ): List<AlwaysUpSatellite> {
            val selection = SatelliteChoice.forSearch(allTles, chosen)
            val date = Date.from(at)
            return selection.tles
                .filter { SatelliteMotion.isStationary(it) }
                .mapNotNull { tle ->
                    try {
                        val pos = SatelliteMotion.fixedPosition(tle, latitude, longitude, date)
                        if (pos.isUp) AlwaysUpSatellite(tle.catnum, tle.name, pos) else null
                    } catch (_: RuntimeException) {
                        null
                    }
                }
                .sortedWith(SatelliteOrder.byName { it.name })
        }

        /** Names of satellites in [tles] whose elements are older than [ElementAge.STALE_AFTER_DAYS], sorted by name. */
        fun staleNames(tles: List<TLE>, referenceMillis: Long): List<String> =
            tles.filter { ElementAge.staleDays(ElementAge.epochMillis(it), referenceMillis) != null }
                .map { it.name }
                .sortedWith(SatelliteOrder.byName { it })
    }
}
