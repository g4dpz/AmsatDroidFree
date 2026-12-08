// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.satellite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Date

/**
 * Verifies that the allocation-free fast paths in the orbit engine ([AbstractSatellite.getObservation],
 * [AbstractSatellite.calculateLookAnglesForTwo], [AbstractSatellite.calculateGroundTrackAt],
 * [PassPredictor.fromSatellite], and [OrbitalElements.validate]) agree with the full paths.
 */
class FastPathEquivalenceTest {

    private val leoTles = File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }.take(5)
    private val deepSpaceTles = File("src/test/resources/deepspace.txt").inputStream().use { TLE.importSat(it) }
    private val baseMillis = 1264723200000L // 2010-01-29 00:00:00 UTC

    @Test
    fun getObservationMatchesGetPositionForLeoAndDeepSpace() {
        val stationA = GroundStationPosition(52.0, -1.0, 120.0).apply {
            setHorizonElevations(IntArray(36) { (it % 4) * 5 })
        }
        val stationB = GroundStationPosition(52.0, -1.0, 120.0).apply {
            setHorizonElevations(IntArray(36) { (it % 4) * 5 })
        }
        val scratch = SatPos()
        for (tle in leoTles + deepSpaceTles) {
            val fullSat = SatelliteFactory.createSatellite(tle)
            val fastSat = SatelliteFactory.createSatellite(tle) as AbstractSatellite
            for (offsetMin in listOf(0L, 17L, 95L, 420L)) {
                val t = baseMillis + offsetMin * 60_000L
                val expected = fullSat.getPosition(stationA, Date(t))
                val actual = fastSat.getObservation(stationB, t, scratch)
                assertEquals("${tle.catnum} az", expected.azimuth, actual.azimuth, 1e-12)
                assertEquals("${tle.catnum} el", expected.elevation, actual.elevation, 1e-12)
                assertEquals("${tle.catnum} range", expected.range, actual.range, 1e-9)
                assertEquals("${tle.catnum} rangeRate", expected.rangeRate, actual.rangeRate, 1e-12)
                assertEquals("${tle.catnum} above", expected.isAboveHorizon, actual.isAboveHorizon)
                assertEquals("${tle.catnum} time", expected.time.time, actual.time.time)
            }
        }
    }

    @Test
    fun calculateLookAnglesForTwoMatchesIndependentGetPositionCalls() {
        val uk1 = GroundStationPosition(52.4375, -2.0417, 0.0)
        val kc1 = GroundStationPosition(39.5, -95.0, 0.0)
        val uk2 = GroundStationPosition(52.4375, -2.0417, 0.0)
        val kc2 = GroundStationPosition(39.5, -95.0, 0.0)
        val outFirst = SatPos()
        val outSecond = SatPos()
        for (tle in leoTles + deepSpaceTles) {
            val satFirst = SatelliteFactory.createSatellite(tle)
            val satSecond = SatelliteFactory.createSatellite(tle)
            val satBoth = SatelliteFactory.createSatellite(tle) as AbstractSatellite
            val t = baseMillis + 45 * 60_000L
            val expFirst = satFirst.getPosition(uk1, Date(t))
            val expSecond = satSecond.getPosition(kc1, Date(t))
            satBoth.calculateLookAnglesForTwo(uk2, kc2, t, outFirst, outSecond)

            assertEquals("${tle.catnum} first az", expFirst.azimuth, outFirst.azimuth, 1e-12)
            assertEquals("${tle.catnum} first el", expFirst.elevation, outFirst.elevation, 1e-12)
            assertEquals("${tle.catnum} first range", expFirst.range, outFirst.range, 1e-9)
            assertEquals("${tle.catnum} first rr", expFirst.rangeRate, outFirst.rangeRate, 1e-12)
            assertEquals("${tle.catnum} second az", expSecond.azimuth, outSecond.azimuth, 1e-12)
            assertEquals("${tle.catnum} second el", expSecond.elevation, outSecond.elevation, 1e-12)
            assertEquals("${tle.catnum} second range", expSecond.range, outSecond.range, 1e-9)
            assertEquals("${tle.catnum} second rr", expSecond.rangeRate, outSecond.rangeRate, 1e-12)
        }
    }

    @Test
    fun calculateGroundTrackAtMatchesGetPosition() {
        val station = GroundStationPosition(52.0, -1.0, 0.0)
        val scratch = SatPos()
        for (tle in leoTles + deepSpaceTles) {
            val fullSat = SatelliteFactory.createSatellite(tle)
            val fastSat = SatelliteFactory.createSatellite(tle) as AbstractSatellite
            for (offsetMin in listOf(0L, 33L, 120L)) {
                val t = baseMillis + offsetMin * 60_000L
                val expected = fullSat.getPosition(station, Date(t))
                val actual = fastSat.calculateGroundTrackAt(t, scratch)
                assertEquals("${tle.catnum} lat", expected.latitude, actual.latitude, 1e-12)
                assertEquals("${tle.catnum} lon", expected.longitude, actual.longitude, 1e-12)
                assertEquals("${tle.catnum} alt", expected.altitude, actual.altitude, 1e-9)
            }
        }
    }

    @Test
    fun passPredictorFromSatelliteMatchesFreshConstructor() {
        val tle = leoTles.first { !it.isDeepspace }
        val expected = PassPredictor(tle, GroundStationPosition(52.0, -1.0, 0.0))
            .getPasses(Date(baseMillis), 24, true)
        val sat = SatelliteFactory.createSatellite(tle)
        val actual = PassPredictor.fromSatellite(tle, GroundStationPosition(52.0, -1.0, 0.0), sat)
            .getPasses(Date(baseMillis), 24, true)

        assertEquals(expected.size, actual.size)
        for ((e, a) in expected.zip(actual)) {
            assertEquals(e.startTime, a.startTime)
            assertEquals(e.endTime, a.endTime)
            assertEquals(e.tca, a.tca)
            assertEquals(e.aosAzimuth, a.aosAzimuth)
            assertEquals(e.losAzimuth, a.losAzimuth)
            assertEquals(e.maxEl, a.maxEl, 1e-12)
        }
    }

    @Test
    fun orbitalElementsValidateRejectsEveryNonFiniteField() {
        val valid = OrbitalElements(
            name = "TEST", catnum = 1, epochYear = 2026, epochDay = 10.5, meanMotion = 15.0,
            eccentricity = 0.001, inclination = 51.6, raan = 10.0, argPerigee = 20.0, meanAnomaly = 30.0,
        )
        valid.validate()
        val broken = listOf(
            valid.copy(inclination = Double.NaN),
            valid.copy(raan = Double.POSITIVE_INFINITY),
            valid.copy(argPerigee = Double.NEGATIVE_INFINITY),
            valid.copy(meanAnomaly = Double.NaN),
            valid.copy(bstar = Double.NaN),
            valid.copy(meanMotionDot = Double.POSITIVE_INFINITY),
            valid.copy(meanMotionDdot = Double.NEGATIVE_INFINITY),
        )
        for (bad in broken) {
            assertThrows(IllegalArgumentException::class.java) { bad.validate() }
        }
        assertTrue(TLE.fromValidatedElements(valid).catnum == 1)
    }
}
