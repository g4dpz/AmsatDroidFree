// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.domain.CalcResult
import uk.me.g4dpz.HamSatDroid.domain.PassCalculator
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PoleCrossing
import uk.me.g4dpz.satellite.TLE
import java.io.File
import java.time.Instant
import java.util.Date

class WidgetUpdaterTest {

    private val tle = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }
        .first { it.name == "AO-07" }

    private val pass = PassSummary(
        catnum = 7530, satName = "AO-07",
        start = Instant.parse("2026-11-04T18:00:00Z"), end = Instant.parse("2026-11-04T18:12:00Z"),
        tca = Instant.parse("2026-11-04T18:06:00Z"), pole = PoleCrossing.NONE,
        aosAzimuthDeg = 114, losAzimuthDeg = 339, maxElevationDeg = 33.1,
    )

    @Test
    fun `no location wins over everything`() {
        assertEquals(WidgetState.NoLocation, WidgetUpdater.decide(null, null, tle, pass, false))
        assertEquals(WidgetState.NoLocation, WidgetUpdater.decide(null, -0.1, tle, pass, false))
    }

    @Test
    fun `no satellite when the tle is missing`() {
        assertEquals(WidgetState.NoSatellite, WidgetUpdater.decide(51.5, -0.1, null, null, false))
    }

    @Test
    fun `error when the prediction failed`() {
        assertEquals(WidgetState.Error, WidgetUpdater.decide(51.5, -0.1, tle, null, predictionFailed = true))
    }

    @Test
    fun `error when no pass was found`() {
        assertEquals(WidgetState.Error, WidgetUpdater.decide(51.5, -0.1, tle, null, predictionFailed = false))
    }

    @Test
    fun `ready with the pass and the keps name`() {
        val state = WidgetUpdater.decide(51.5, -0.1, tle, pass, false)
        assertEquals(WidgetState.Ready("AO-07", pass), state)
    }

    @Test
    fun `merged widget picks the earliest upcoming pass across chosen satellites`() = runBlocking {
        val all = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }
        val ao07 = all.first { it.name == "AO-07" }
        val rs22 = all.first { it.name == "RS-22" }
        val nowMillis = 1264723200000L
        val calc = PassCalculator()
        val aoPass = (calc.calculate(ao07, 51.5, -0.1, Date(nowMillis), 0) as CalcResult.Passes).passes.first()
        val rsPass = (calc.calculate(rs22, 51.5, -0.1, Date(nowMillis), 0) as CalcResult.Passes).passes.first()
        val expectedName = if (aoPass.startTime.before(rsPass.startTime)) ao07.name else rs22.name

        val state = WidgetUpdater.computeMerged(all, setOf(ao07.catnum, rs22.catnum), 51.5, -0.1, nowMillis)
        assertTrue(state is WidgetState.Ready)
        assertEquals(expectedName, (state as WidgetState.Ready).satName)
    }

    @Test
    fun `merged widget reports NoSatellite when chosen list has none in elements`() = runBlocking {
        val all = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }
        assertEquals(WidgetState.NoSatellite, WidgetUpdater.computeMerged(all, setOf(999999), 51.5, -0.1, 1264723200000L))
    }

    /** QO-100 (Es'hail 2), geostationary at 25.9 E, from the Celestrak amateur list of November 2026. */
    private val qo100 = TLE.fromElements(
        uk.me.g4dpz.satellite.OrbitalElements(
            name = "ES'HAIL 2", catnum = 43700, epochYear = 2026, epochDay = 308.11433122,
            meanMotion = 1.00272722, eccentricity = 0.00016, inclination = 0.0116, raan = 244.1212,
            argPerigee = 23.3346, meanAnomaly = 202.8356, elementSetNo = 999, revAtEpoch = 2908,
        )
    )
    private val nov2026 = 1793880000000L // 2026-11-04T12:00:00Z

    @Test
    fun `merged widget shows an Always up satellite when no chosen satellite has a pass`() = runBlocking {
        val state = WidgetUpdater.computeMerged(listOf(qo100), setOf(43700), 51.5, -0.1, nov2026)
        assertTrue("got $state", state is WidgetState.Stationary)
        assertTrue((state as WidgetState.Stationary).position.isUp)
    }

    @Test
    fun `merged widget never shows a stationary satellite below the horizon`() = runBlocking {
        // From Hawaii QO-100 is below the horizon; it used to be shown as the fallback
        val state = WidgetUpdater.computeMerged(listOf(qo100), setOf(43700), 21.3, -157.8, nov2026)
        assertEquals(WidgetState.Error, state)
    }

    @Test
    fun `merged widget applies the minimum elevation as the merged list does`() = runBlocking {
        val all = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }
        val chosen = all.filter { it.name in setOf("AO-07", "FO-29", "SO-50", "AO-27") }.map { it.catnum }.toSet()
        val nowMillis = 1264723200000L
        val any = WidgetUpdater.computeMerged(all, chosen, 51.5, -0.1, nowMillis, minElevationDeg = 0) as WidgetState.Ready
        val minimum = kotlin.math.ceil(any.pass.maxElevationDeg + 0.5).toInt().coerceAtMost(80)
        val high = WidgetUpdater.computeMerged(all, chosen, 51.5, -0.1, nowMillis, minElevationDeg = minimum)
        // the earliest pass overall is below the minimum, so it must not be the one shown
        assertTrue("the low pass was shown", high != any)
        if (high is WidgetState.Ready) {
            assertTrue("${high.pass.maxElevationDeg} below $minimum", high.pass.maxElevationDeg >= minimum)
        }
    }
}
