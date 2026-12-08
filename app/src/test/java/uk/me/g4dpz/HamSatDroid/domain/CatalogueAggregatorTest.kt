// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.data.KepsAutoParser
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.satellite.OrbitalElements
import java.time.Instant

class CatalogueAggregatorTest {

    private val nowMillis = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
    private val dayMillis = 86_400_000L

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    private fun element(
        catnum: Int,
        name: String,
        epochDay: Double = 342.2,
        meanMotion: Double = 15.1,
        eccentricity: Double = 0.001,
        inclination: Double = 97.5,
        bstar: Double = 1e-4,
    ) = OrbitalElements(
        name = name,
        catnum = catnum,
        epochYear = 2026,
        epochDay = epochDay,
        meanMotion = meanMotion,
        eccentricity = eccentricity,
        inclination = inclination,
        raan = 120.0,
        argPerigee = 45.0,
        meanAnomaly = 200.0,
        bstar = bstar,
        meanMotionDot = 1e-5,
    )

    @Test
    fun aggregatesRealAmsatAndOscarWatchFixturesWithOscarWatchNamePreference() {
        val amsatValid = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        val owValid = KepsAutoParser.parse(resource("oscarwatch_tle_sample.txt")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }

        val cat = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.AMSAT_GP, amsatValid),
                ProviderSnapshot(ProviderIds.OSCARWATCH, owValid),
            ),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        // AMSAT active: 5 (AO-07, UO-11, ISS, UmKA, SO-131; IO-86 expired, SO-125 decayed)
        // OscarWatch active: 9 (AO-07, ISS, QO-100, UmKA-1, BY70-4, AO-130, AO-129, SO-131, SO-132; IO-86/IO-117 expired)
        // Common: 4 (AO-07, ISS, UmKA-1, SO-131); Union: 10
        assertEquals(10, cat.satellites.size)
        assertEquals(10, cat.satellites.map { it.elements.catnum }.toSet().size) // zero duplicates
        assertEquals(4, cat.stats.commonToAllEnabled)
        assertEquals(1, cat.stats.uniqueByProvider[ProviderIds.AMSAT_GP]) // UO-11
        assertEquals(5, cat.stats.uniqueByProvider[ProviderIds.OSCARWATCH]) // QO-100, BY70-4, AO-130, AO-129, SO-132

        // OscarWatch name preferred where both providers carry the satellite
        val umka = cat.satellites.first { it.elements.catnum == 57172 }
        assertEquals("UmKA-1", umka.elements.name)
        assertEquals("UmKA 1 (RS40S)", umka.providerNames[ProviderIds.AMSAT_GP])
        assertEquals("UmKA-1", umka.providerNames[ProviderIds.OSCARWATCH])

        // TLE vs JSON GP precision rounding on identical epochs must not falsely trigger discrepancy warnings
        assertEquals(0, cat.stats.discrepancyCount)
    }

    @Test
    fun newestEpochStrategySelectsNewerRecordAndTieBreaksByPriority() {
        val amsatNewer = element(25544, "ISS-AMSAT", epochDay = 342.5, meanMotion = 15.50)
        val owOlder = element(25544, "ISS", epochDay = 342.1, meanMotion = 15.49)

        val amsatOlder = element(7530, "AO-07-AMSAT", epochDay = 341.0, meanMotion = 12.53)
        val owNewer = element(7530, "AO-07", epochDay = 342.4, meanMotion = 12.54)

        val amsatTie = element(101101, "SO-131-AMSAT", epochDay = 342.0)
        val owTie = element(101101, "SO-131", epochDay = 342.0)

        val cat = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(amsatNewer, amsatOlder, amsatTie)),
                ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(owOlder, owNewer, owTie)),
            ),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        val iss = cat.satellites.first { it.elements.catnum == 25544 }
        assertEquals(ProviderIds.AMSAT_GP, iss.selectedProviderId)
        assertEquals(SelectionReason.NEWEST_EPOCH, iss.selectionReason)
        assertEquals(15.50, iss.elements.meanMotion, 0.0) // complete orbital set from AMSAT
        assertEquals("ISS", iss.elements.name) // OscarWatch display name still preferred

        val ao7 = cat.satellites.first { it.elements.catnum == 7530 }
        assertEquals(ProviderIds.OSCARWATCH, ao7.selectedProviderId)
        assertEquals(SelectionReason.NEWEST_EPOCH, ao7.selectionReason)
        assertEquals(12.54, ao7.elements.meanMotion, 0.0)

        val so131 = cat.satellites.first { it.elements.catnum == 101101 }
        assertEquals(ProviderIds.OSCARWATCH, so131.selectedProviderId)
        assertEquals(SelectionReason.PRIORITY_TIE_BREAK, so131.selectionReason)
    }

    @Test
    fun providerPriorityStrategyRespectsStalenessFallback() {
        // Preferred provider (OscarWatch) is 2 days older than AMSAT, but still within 7 days -> OscarWatch kept
        val owWithinLimit = element(25544, "ISS", epochDay = 340.0, meanMotion = 15.49)
        val amsatFresher = element(25544, "ISS", epochDay = 342.0, meanMotion = 15.50)

        // Preferred provider (OscarWatch) is 10 days old (> 7-day staleness threshold) -> fall back to AMSAT
        val owStale = element(7530, "AO-07", epochDay = 332.0, meanMotion = 12.53)
        val amsatFresh = element(7530, "AO-07", epochDay = 342.0, meanMotion = 12.54)

        val cat = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(owWithinLimit, owStale)),
                ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(amsatFresher, amsatFresh)),
            ),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.PROVIDER_PRIORITY,
            nowMillis = nowMillis,
            staleAfterDays = 7,
        )

        val iss = cat.satellites.first { it.elements.catnum == 25544 }
        assertEquals(ProviderIds.OSCARWATCH, iss.selectedProviderId)
        assertEquals(SelectionReason.PREFERRED_PROVIDER, iss.selectionReason)
        assertEquals(15.49, iss.elements.meanMotion, 0.0)

        val ao7 = cat.satellites.first { it.elements.catnum == 7530 }
        assertEquals(ProviderIds.AMSAT_GP, ao7.selectedProviderId)
        assertEquals(SelectionReason.STALE_FALLBACK, ao7.selectionReason)
        assertEquals(12.54, ao7.elements.meanMotion, 0.0)
    }

    @Test
    fun sameNameDifferentCatnumsStayDistinctAndDuplicateWithinProviderIsDeterministic() {
        val dupOlder = element(25544, "ISS", epochDay = 341.0, meanMotion = 15.48)
        val dupNewer = element(25544, "ISS", epochDay = 342.0, meanMotion = 15.50)
        val sameNameOtherId = element(999_999_999, "ISS", epochDay = 342.0, meanMotion = 15.20)

        val cat = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(dupOlder, dupNewer, sameNameOtherId)),
            ),
            providerPriority = listOf(ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        assertEquals(2, cat.satellites.size)
        assertEquals(listOf(25544, 999_999_999), cat.satellites.map { it.elements.catnum })
        assertEquals(15.50, cat.satellites.first { it.elements.catnum == 25544 }.elements.meanMotion, 0.0)
    }

    @Test
    fun reversedProviderOrderProducesIdenticalCatalogue() {
        val ow = ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(element(25544, "ISS", 342.0), element(101098, "AO-129", 342.0)))
        val amsat = ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(element(25544, "ISS (ZARYA)", 342.0), element(14781, "UO-11", 342.0)))
        val priority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP)

        val first = CatalogueAggregator.aggregate(listOf(ow, amsat), priority, AggregationStrategy.NEWEST_EPOCH, nowMillis)
        val reversed = CatalogueAggregator.aggregate(listOf(amsat, ow), priority, AggregationStrategy.NEWEST_EPOCH, nowMillis)

        assertEquals(first, reversed)
    }

    @Test
    fun flagsIdenticalEpochDiscrepancyWithoutAveragingParameters() {
        val a = element(25544, "ISS", epochDay = 342.0, inclination = 51.64, meanMotion = 15.50)
        val b = element(25544, "ISS", epochDay = 342.0, inclination = 52.10, meanMotion = 15.50)

        val cat = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(a)),
                ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(b)),
            ),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        val sat = cat.satellites.single()
        assertTrue(sat.hasParameterDiscrepancy)
        assertEquals(1, cat.stats.discrepancyCount)
        // Must take one complete record intact, never average 51.64 and 52.10
        assertEquals(51.64, sat.elements.inclination, 0.0)
    }

    @Test
    fun preventsSilentEpochRegressionUnlessExplicitlyAllowed() {
        val newer = element(25544, "ISS", epochDay = 342.5, meanMotion = 15.50)
        val older = element(25544, "ISS", epochDay = 341.0, meanMotion = 15.48)

        val initial = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(newer))),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        // Normal refresh returning older epoch -> retain newer epoch
        val guarded = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(older))),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
            previousCatalogue = initial,
            allowEpochRegression = false,
        )
        val retained = guarded.satellites.single()
        assertTrue(retained.epochRegressionPrevented)
        assertEquals(SelectionReason.EPOCH_REGRESSION_RETAINED, retained.selectionReason)
        assertEquals(15.50, retained.elements.meanMotion, 0.0)

        // Explicit config change -> allow regression
        val overridden = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(older))),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
            previousCatalogue = initial,
            allowEpochRegression = true,
        )
        val replaced = overridden.satellites.single()
        assertFalse(replaced.epochRegressionPrevented)
        assertEquals(15.48, replaced.elements.meanMotion, 0.0)
    }

    @Test
    fun withdrawalGracePeriodRetainsForSevenDaysThenRemoves() {
        val iss = element(25544, "ISS", epochDay = 342.0)
        val ao7 = element(7530, "AO-07", epochDay = 342.0)

        val day0 = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(iss, ao7), refreshedSuccessfully = true)),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        // AO-07 disappears from a successful refresh -> marked withdrawn, kept during 7-day grace
        val day1Millis = nowMillis + dayMillis
        val day1 = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(iss), refreshedSuccessfully = true)),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = day1Millis,
            previousCatalogue = day0,
        )
        val withdrawnAo7 = day1.satellites.firstOrNull { it.elements.catnum == 7530 }
        assertNotNull(withdrawnAo7)
        assertEquals(day1Millis, withdrawnAo7!!.withdrawnSinceMillis)
        assertEquals(SelectionReason.WITHDRAWAL_GRACE, withdrawnAo7.selectionReason)
        assertEquals(1, day1.stats.withdrawnCount)

        // 6 days after withdrawal -> still retained
        val day7 = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(iss), refreshedSuccessfully = true)),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = day1Millis + 6 * dayMillis,
            previousCatalogue = day1,
        )
        assertTrue(day7.satellites.any { it.elements.catnum == 7530 })

        // 7 days after withdrawal -> removed
        val day8 = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(iss), refreshedSuccessfully = true)),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = day1Millis + 7 * dayMillis,
            previousCatalogue = day7,
        )
        assertNull(day8.satellites.firstOrNull { it.elements.catnum == 7530 })
        assertEquals(listOf(25544), day8.satellites.map { it.elements.catnum })
    }

    @Test
    fun disablingAProviderRemovesItsExclusiveSatellitesImmediately() {
        val iss = element(25544, "ISS", epochDay = 342.0)
        val uo11 = element(14781, "UO-11", epochDay = 342.0)

        val both = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(iss)),
                ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(uo11)),
            ),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )
        assertEquals(2, both.satellites.size)

        val owOnly = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, listOf(iss))),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis + dayMillis,
            previousCatalogue = both,
            allowEpochRegression = true,
        )
        assertEquals(listOf(25544), owOnly.satellites.map { it.elements.catnum })
    }

    @Test
    fun expiredSatellitesAreNotRetainedInWithdrawalGrace() {
        val iss = element(25544, "ISS", epochDay = 342.0, meanMotion = 15.5)
        val oldLeo = element(40931, "IO-86", epochDay = 151.0, meanMotion = 14.79)
        val prev = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(iss, oldLeo))),
            providerPriority = listOf(ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )
        assertEquals(2, prev.satellites.size)

        // Next refresh omits the expired IO-86 (> 30d old): withdrawal grace must drop it immediately, not retain it.
        val next = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(iss))),
            providerPriority = listOf(ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis + 3_600_000L,
            previousCatalogue = prev,
        )
        assertEquals(listOf(25544), next.satellites.map { it.elements.catnum })
        assertEquals(0, next.stats.withdrawnCount)
    }
}
