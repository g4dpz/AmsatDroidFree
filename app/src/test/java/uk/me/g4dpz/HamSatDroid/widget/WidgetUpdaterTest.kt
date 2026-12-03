// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun `merged widget picks the earliest upcoming pass across chosen satellites`() {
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
    fun `merged widget reports NoSatellite when chosen list has none in elements`() {
        val all = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }
        assertEquals(WidgetState.NoSatellite, WidgetUpdater.computeMerged(all, setOf(999999), 51.5, -0.1, 1264723200000L))
    }
}
