// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.satellite.OrbitalElements
import uk.me.g4dpz.satellite.TLE
import java.io.File
import java.time.Instant
import java.util.Date

class MergedPassCalculatorTest {

    private val tles = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }
    private val start = Instant.ofEpochMilli(1264723200000L) // 2010-01-29 00:00 UTC, near the bundled keps' epoch
    private val lat = 51.5
    private val lon = -0.1

    /** QO-100 (Es'hail 2), geostationary at 25.9 E. */
    private val qo100 = TLE.fromElements(
        OrbitalElements(
            name = "ES'HAIL 2", catnum = 43700, epochYear = 2026, epochDay = 308.11433122,
            meanMotion = 1.00272722, eccentricity = 0.00016, inclination = 0.0116, raan = 244.1212,
            argPerigee = 23.3346, meanAnomaly = 202.8356, elementSetNo = 999, revAtEpoch = 2908,
        )
    )
    private val qo100Start = Instant.parse("2026-11-04T12:00:00Z")

    @Test
    fun `timed range matches PassCalculator clipped to window and sorted by AOS`() = runBlocking {
        val chosenSats = listOf("AO-07", "ISS", "SO-50").mapNotNull { name -> tles.firstOrNull { it.name == name } }
        assertTrue("need at least 2 test satellites", chosenSats.size >= 2)
        val chosen = chosenSats.map { it.catnum }.toSet()
        val hours = 12
        val windowEnd = start.plusSeconds(hours * 3600L)

        val singleCalc = PassCalculator()
        val expected = chosenSats.flatMap { tle ->
            val r = singleCalc.calculate(tle, lat, lon, Date.from(start), hours) as CalcResult.Passes
            r.passes
                .filter { it.startTime.toInstant().isBefore(windowEnd) && it.endTime.toInstant().isAfter(start) }
                .map { PassSummary.from(it, tle.catnum, tle.name) }
        }.sortedWith(compareBy<PassSummary> { it.start }.thenBy { it.satName })

        val progress = mutableListOf<Pair<Int, Int>>()
        val merged = MergedPassCalculator(singleCalc, Dispatchers.Default).calculate(
            allTles = tles,
            chosen = chosen,
            latitude = lat,
            longitude = lon,
            start = start,
            hoursAhead = hours,
            minElevationDeg = 0,
            onProgress = { done, total -> progress.add(done to total) },
        )

        assertEquals(expected, merged.passes.map { it.summary })
        assertEquals(0, merged.leftOutCount)
        assertTrue(merged.alwaysUp.isEmpty())
        assertTrue("expected at least the final progress update", progress.isNotEmpty())
        assertEquals(chosenSats.size to chosenSats.size, progress.last())
    }

    @Test
    fun `progress callbacks are coalesced on fast runs while always reporting completion`() = runBlocking {
        val chosen = tles.take(15).map { it.catnum }.toSet()
        val progress = mutableListOf<Pair<Int, Int>>()
        MergedPassCalculator(PassCalculator(), Dispatchers.Default).calculate(
            allTles = tles,
            chosen = chosen,
            latitude = lat,
            longitude = lon,
            start = start,
            hoursAhead = 6,
            minElevationDeg = 0,
            progressIntervalMillis = 10_000L,
            onProgress = { done, total -> progress.add(done to total) },
        )
        assertEquals(listOf(chosen.size to chosen.size), progress)
    }

    @Test
    fun `next pass only returns the next pass of each chosen satellite`() = runBlocking {
        val ao07 = tles.first { it.name == "AO-07" }
        val rs22 = tles.first { it.name == "RS-22" }
        val chosen = setOf(ao07.catnum, rs22.catnum)

        val merged = MergedPassCalculator(PassCalculator(), Dispatchers.Default).calculate(
            allTles = tles,
            chosen = chosen,
            latitude = lat,
            longitude = lon,
            start = start,
            hoursAhead = 0,
            minElevationDeg = 0,
        )

        assertEquals(2, merged.passes.size)
        assertEquals(chosen, merged.passes.map { it.summary.catnum }.toSet())
        assertEquals(merged.passes.sortedBy { it.summary.start }, merged.passes)
    }

    @Test
    fun `next pass only with minElevation excludes NoPassReaches from leftOutCount`() = runBlocking {
        val ao07 = tles.first { it.name == "AO-07" }
        val rs22 = tles.first { it.name == "RS-22" }
        val fakeCalc = object : PassCalculator() {
            override fun nextPassReaching(
                tle: TLE,
                latitude: Double,
                longitude: Double,
                start: Date,
                minElevationDeg: Int,
                limitHours: Int,
                keepGoing: () -> Boolean,
            ): CalcResult = if (tle.catnum == ao07.catnum) {
                CalcResult.NoPassReaches(minElevationDeg, limitHours)
            } else {
                super.nextPassReaching(tle, latitude, longitude, start, minElevationDeg, limitHours, keepGoing)
            }
        }

        val merged = MergedPassCalculator(fakeCalc, Dispatchers.Default).calculate(
            allTles = listOf(ao07, rs22),
            chosen = setOf(ao07.catnum, rs22.catnum),
            latitude = lat,
            longitude = lon,
            start = start,
            hoursAhead = 0,
            minElevationDeg = 20,
        )

        assertEquals("NoPassReaches is not counted as left out", 0, merged.leftOutCount)
        assertTrue(merged.anyBelowMinimum)
        assertEquals(1, merged.passes.size)
        assertEquals(rs22.catnum, merged.passes.first().summary.catnum)
    }

    @Test
    fun `missing and never-rises satellites are counted in leftOutCount`() = runBlocking {
        // SO-33 never rises from 85 degrees north; 999999 is not in the elements at all.
        val so33 = tles.first { it.name == "SO-33" }
        val ao07 = tles.first { it.name == "AO-07" }

        val merged = MergedPassCalculator(PassCalculator(), Dispatchers.Default).calculate(
            allTles = listOf(so33, ao07),
            chosen = setOf(so33.catnum, ao07.catnum, 999999),
            latitude = 85.0,
            longitude = 0.0,
            start = start,
            hoursAhead = 12,
            minElevationDeg = 0,
        )

        assertEquals(2, merged.leftOutCount)
        assertTrue(merged.passes.isNotEmpty())
        assertTrue(merged.passes.all { it.summary.catnum == ao07.catnum })
    }

    @Test
    fun `stationary satellite goes into alwaysUp when visible and leftOut when below horizon`() = runBlocking {
        // From London (51.5 N, -0.1 E), QO-100 at 25.9 E is up.
        val visible = MergedPassCalculator(PassCalculator(), Dispatchers.Default).calculate(
            allTles = listOf(qo100),
            chosen = setOf(qo100.catnum),
            latitude = lat,
            longitude = lon,
            start = qo100Start,
            hoursAhead = 12,
            minElevationDeg = 0,
        )
        assertEquals(1, visible.alwaysUp.size)
        assertEquals(qo100.catnum, visible.alwaysUp.first().catnum)
        assertTrue(visible.alwaysUp.first().position.isUp)
        assertEquals(0, visible.leftOutCount)
        assertTrue(visible.passes.isEmpty())

        // From Tokyo (35.7 N, 139.7 E), QO-100 at 25.9 E is below the horizon -> left out.
        val hidden = MergedPassCalculator(PassCalculator(), Dispatchers.Default).calculate(
            allTles = listOf(qo100),
            chosen = setOf(qo100.catnum),
            latitude = 35.7,
            longitude = 139.7,
            start = qo100Start,
            hoursAhead = 12,
            minElevationDeg = 0,
        )
        assertTrue(hidden.alwaysUp.isEmpty())
        assertEquals(1, hidden.leftOutCount)
    }

    @Test
    fun `stale elements are reported sorted by name`() = runBlocking {
        val ao07 = tles.first { it.name == "AO-07" }
        val rs22 = tles.first { it.name == "RS-22" }
        // 60 days after the bundled keps epoch -> stale (> 30 days)
        val future = start.plusSeconds(60L * 86_400L)

        val merged = MergedPassCalculator(PassCalculator(), Dispatchers.Default).calculate(
            allTles = listOf(rs22, ao07),
            chosen = setOf(rs22.catnum, ao07.catnum),
            latitude = lat,
            longitude = lon,
            start = future,
            hoursAhead = 6,
            minElevationDeg = 0,
        )

        assertEquals(listOf("AO-07", "RS-22"), merged.staleSatellites)
        assertFalse(merged.staleSatellites.isEmpty())
    }
}
