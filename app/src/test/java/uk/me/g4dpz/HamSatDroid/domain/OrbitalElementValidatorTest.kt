// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.data.KepsAutoParser
import uk.me.g4dpz.satellite.OrbitalElements
import java.time.Instant

class OrbitalElementValidatorTest {

    private val nowMillis = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    @Test
    fun validatesAmsatAndOscarWatchFixturesAndRejectsDecayedRecords() {
        val amsat = KepsAutoParser.parse(resource("amsat_gp_sample.json"))
        val validAmsat = amsat.elements.filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        // 7 parsed from amsat_gp_sample.json; SO-125 is rejected as decayed -> 6 active
        assertEquals(6, validAmsat.size)
        assertTrue(validAmsat.none { it.catnum == 63492 })

        val ow = KepsAutoParser.parse(resource("oscarwatch_tle_sample.txt"))
        val validOw = ow.elements.filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        // 14 parsed from oscarwatch_tle_sample.txt; MO-122, ArcticSat-1, SO-125 rejected as decayed -> 11 active
        assertEquals(11, validOw.size)
        assertTrue(validOw.none { it.catnum in setOf(60209, 61762, 63492) })
    }

    @Test
    fun rejectsImplausibleFutureEpochButAllowsReasonableNearFutureEpoch() {
        val iss = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements.first { it.catnum == 25544 }

        // 2 days ahead of clock -> allowed
        val twoDaysEarlier = iss.epochMillis() - 2L * 86_400_000L
        assertEquals(ValidationOutcome.Valid, OrbitalElementValidator.validate(iss, twoDaysEarlier))

        // 45 days ahead of clock (> 30 day limit) -> rejected
        val fortyFiveDaysEarlier = iss.epochMillis() - 45L * 86_400_000L
        val outcome = OrbitalElementValidator.validate(iss, fortyFiveDaysEarlier)
        assertTrue("Expected Rejected for 45d future epoch, got $outcome", outcome is ValidationOutcome.Rejected)
    }

    @Test
    fun rejectsOutOfRangeAnglesEphemerisTypeAndTenDigitCatnum() {
        val iss = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements.first { it.catnum == 25544 }

        val invalidVariants = listOf(
            iss.copy(catnum = 0),
            iss.copy(catnum = 1_000_000_000),
            iss.copy(inclination = -1.0),
            iss.copy(inclination = 180.1),
            iss.copy(raan = -0.1),
            iss.copy(argPerigee = 360.1),
            iss.copy(meanAnomaly = Double.NaN),
            iss.copy(ephemerisType = 1),
        )
        for (bad in invalidVariants) {
            val outcome = OrbitalElementValidator.validate(bad, nowMillis)
            assertTrue("Expected Rejected for $bad, got $outcome", outcome is ValidationOutcome.Rejected)
            assertEquals(false, (outcome as ValidationOutcome.Rejected).isDeorbited)
        }
    }

    @Test
    fun rejectsCircularZeroEccentricityLeoThatProducesNonFinitePropagation() {
        val iss = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements.first { it.catnum == 25544 }
        val circularLeo = iss.copy(eccentricity = 0.0, bstar = 1e-4)
        val outcome = OrbitalElementValidator.validate(circularLeo, nowMillis)
        assertTrue("Expected Rejected for circular zero-eccentricity LEO, got $outcome", outcome is ValidationOutcome.Rejected)
        val rejected = outcome as ValidationOutcome.Rejected
        assertEquals(false, rejected.isDeorbited)
        assertTrue(rejected.reason.contains("non-finite", ignoreCase = true))
    }

    @Test
    fun marksDeorbitedRejectionWithIsDeorbitedFlag() {
        val decayed = OrbitalElements(
            name = "MO-122",
            catnum = 60209,
            epochYear = 2026,
            epochDay = 333.79069534,
            meanMotion = 16.35897791,
            eccentricity = 0.0003805,
            inclination = 97.1701,
            raan = 198.4556,
            argPerigee = 258.7257,
            meanAnomaly = 101.3614,
            bstar = 0.0082675,
            meanMotionDot = 0.06420761,
            meanMotionDdot = 0.0000023963,
        )
        val outcome = OrbitalElementValidator.validate(decayed, nowMillis)
        assertTrue(outcome is ValidationOutcome.Rejected)
        assertEquals(true, (outcome as ValidationOutcome.Rejected).isDeorbited)
    }
}
