// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.data.TleTextParser
import java.time.Instant

class OrbitalDecayTest {

    // 2026-12-08T15:00:00Z
    private val nowMillis = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

    private fun parseOne(tleText: String) = TleTextParser.parse(tleText.trimIndent()).elements.single()

    @Test
    fun flagsObviouslyDeorbitedSatellitesFromOscarWatchFeed() {
        val mo122 = parseOne(
            """
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
            """
        )
        val arcticSat1 = parseOne(
            """
            ArcticSat-1
            1 61762U 24199AD  26165.34303744  .14484756  25559-5  25151-3 0  9992
            2 61762  97.2729  49.6147 0010303 244.1546 115.8695 16.47295417137679
            """
        )
        val so125 = parseOne(
            """
            SO-125
            1 63492U 25052BN  26141.26653985  .06534464  24594-5  20838-2 0  9990
            2 63492  97.3646  46.2798 0012126 212.7126 147.3417 16.26141574 66567
            """
        )

        assertTrue("MO-122 should be flagged as deorbited", OrbitalDecay.isObviouslyDeorbited(mo122, nowMillis))
        assertTrue("ArcticSat-1 should be flagged as deorbited", OrbitalDecay.isObviouslyDeorbited(arcticSat1, nowMillis))
        assertTrue("SO-125 should be flagged as deorbited", OrbitalDecay.isObviouslyDeorbited(so125, nowMillis))
    }

    @Test
    fun keepsActiveAndMerelyStaleHighAltitudeSatellites() {
        val iss = parseOne(
            """
            ISS
            1 25544U 98067A   26342.22910186  .00008710  00000-0  16156-3 0  9994
            2 25544  51.6296 158.7492 0007309 107.1355 253.0434 15.49783396598736
            """
        )
        val ao07 = parseOne(
            """
            AO-07
            1 07530U 74089B   26342.33037904 -.00000031  00000-0  93505-4 0  9990
            2 07530 101.9852 357.3590 0012341 158.1588 214.0209 12.53700974382348
            """
        )
        val qo100 = parseOne(
            """
            QO-100
            1 43700U 18090A   26340.96903829  .00000160  00000-0  00000-0 0  9990
            2 43700   0.0165  45.4473 0002139 260.4289 144.5548  1.00275961 29419
            """
        )
        val io86 = parseOne(
            """
            IO-86
            1 40931U 15052B   25151.18580782  .00001310  00000-0  87238-4 0  9990
            2 40931   6.0001  24.1284 0012872 339.0660  20.8941 14.78806187523042
            """
        )
        val io117 = parseOne(
            """
            IO-117
            1 53106U 22080B   25167.32760529 -.00000003  00000-0  00000-0 0  9996
            2 53106  70.1560  65.9804 0008358  24.6429 335.4629  6.42557409 68669
            """
        )
        val knacksat2 = parseOne(
            """
            KNACKSAT-2
            1 67683U 98067YA  26342.11216296  .00215946  00000-0  78014-3 0  9995
            2 67683  51.6200 126.2895 0003948 215.0837 144.9908 15.87475278 47605
            """
        )

        for (sat in listOf(iss, ao07, qo100, io86, io117, knacksat2)) {
            assertFalse("${sat.name} should not be flagged as deorbited", OrbitalDecay.isObviouslyDeorbited(sat, nowMillis))
        }
    }

    @Test
    fun keepsFreshLowOrbitTleAndFlagsItOnceLinearDecayCrossesKarmanLine() {
        val mo122 = parseOne(
            """
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
            """
        )
        // On its epoch day (2026-11-29T19:00Z, perigee ~174 km) it is still kept
        val onEpoch = Instant.parse("2026-11-29T19:00:00Z").toEpochMilli()
        assertFalse(OrbitalDecay.isObviouslyDeorbited(mo122, onEpoch))
        assertTrue(OrbitalDecay.estimatedPerigeeKm(mo122, onEpoch) > 150.0)

        // Five days later without updates, linear decay already puts it below 100 km
        val fiveDaysLater = onEpoch + 5L * 86_400_000L
        assertTrue(OrbitalDecay.isObviouslyDeorbited(mo122, fiveDaysLater))
    }

    @Test
    fun flagsEllipticalOrbitWithPerigeeBelowKarmanLineAtEpoch() {
        // High-eccentricity orbit whose perigee is inside the atmosphere even with zero drag
        val base = parseOne(
            """
            ISS
            1 25544U 98067A   26342.22910186  .00000000  00000-0  00000-0 0  9994
            2 25544  51.6296 158.7492 0007309 107.1355 253.0434 15.49783396598736
            """
        )
        // a ≈ 6795 km; e = 0.05 gives perigee ≈ 6455 - 6378 = 77 km (< 100 km)
        val elliptical = base.copy(eccentricity = 0.05, meanMotionDot = 0.0)
        assertTrue(OrbitalDecay.isObviouslyDeorbited(elliptical, nowMillis))
    }

    @Test
    fun futureEpochAndNegativeDragAreClampedSafely() {
        val ao07 = parseOne(
            """
            AO-07
            1 07530U 74089B   26342.33037904 -.00000031  00000-0  93505-4 0  9990
            2 07530 101.9852 357.3590 0012341 158.1588 214.0209 12.53700974382348
            """
        )
        val tenDaysEarlier = nowMillis - 10L * 86_400_000L
        assertFalse(OrbitalDecay.isObviouslyDeorbited(ao07, tenDaysEarlier))
        assertTrue(OrbitalDecay.estimatedPerigeeKm(ao07, tenDaysEarlier) > 1400.0)
    }
}
