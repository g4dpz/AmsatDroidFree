// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.data.AggregationConfig
import uk.me.g4dpz.HamSatDroid.data.DefaultProviders
import uk.me.g4dpz.HamSatDroid.data.KepsAutoParser
import uk.me.g4dpz.HamSatDroid.data.KepsFormat
import uk.me.g4dpz.HamSatDroid.data.ProviderCache
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import java.time.Instant

class OrbitalDiagnosticsReportTest {

    private val nowMillis = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    @Test
    fun buildsProviderCatalogueAndSatelliteComparisonSnapshot() {
        val amsatElements = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        val owElements = KepsAutoParser.parse(resource("oscarwatch_tle_sample.txt")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }

        val catalogue = CatalogueAggregator.aggregate(
            snapshots = listOf(
                ProviderSnapshot(ProviderIds.OSCARWATCH, owElements),
                ProviderSnapshot(ProviderIds.AMSAT_GP, amsatElements),
            ),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )

        val caches = mapOf(
            ProviderIds.OSCARWATCH to ProviderCache(
                providerId = ProviderIds.OSCARWATCH,
                endpoint = DefaultProviders.DEFAULT_OSCARWATCH_URL,
                detectedFormat = KepsFormat.TLE_TEXT,
                elements = owElements,
                rejectedCount = 3,
                fetchedAtMillis = nowMillis - 3_600_000L,
                lastAttemptMillis = nowMillis - 1_800_000L,
                lastStatus = ProviderStatus.NOT_MODIFIED,
            ),
            ProviderIds.AMSAT_GP to ProviderCache(
                providerId = ProviderIds.AMSAT_GP,
                endpoint = DefaultProviders.DEFAULT_AMSAT_GP_URL,
                detectedFormat = KepsFormat.OMM_JSON,
                elements = amsatElements,
                rejectedCount = 2,
                fetchedAtMillis = nowMillis - 7_200_000L,
                lastAttemptMillis = nowMillis - 600_000L,
                lastStatus = ProviderStatus.FAILED,
                lastError = "HTTP 503",
            ),
        )

        val config = AggregationConfig(
            enabledProviderIds = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
        )

        val snapshot = OrbitalDiagnosticsReport.build(
            catalogue = catalogue,
            providerCaches = caches,
            providerConfigs = DefaultProviders.defaults(),
            config = config,
            nowMillis = nowMillis,
        )

        assertEquals(2, snapshot.providers.size)
        val owDiag = snapshot.providers.first { it.providerId == ProviderIds.OSCARWATCH }
        assertEquals(9, owDiag.validCount)
        assertEquals(3, owDiag.rejectedCount)
        assertEquals(ProviderStatus.NOT_MODIFIED, owDiag.status)

        val amsatDiag = snapshot.providers.first { it.providerId == ProviderIds.AMSAT_GP }
        assertEquals(5, amsatDiag.validCount)
        assertEquals(2, amsatDiag.rejectedCount)
        assertEquals("HTTP 503", amsatDiag.lastError)

        val stats = snapshot.catalogueStats!!
        assertEquals(10, stats.totalUnique)
        assertEquals(4, stats.commonToAllEnabled)
        assertEquals(10, snapshot.satellites.size)

        val umka = snapshot.satellites.first { it.catnum == 57172 }
        assertEquals("UmKA-1", umka.displayName)
        assertEquals(2, umka.providerNames.size)
        assertEquals("UmKA 1 (RS40S)", umka.providerNames[ProviderIds.AMSAT_GP])
        assertEquals("UmKA-1", umka.providerNames[ProviderIds.OSCARWATCH])
        assertFalse(umka.hasParameterDiscrepancy)

        // All 10 remaining active satellites are fresh (<= 7 days old); expired IO-86/IO-117 were filtered out.
        assertTrue(snapshot.satellites.none { it.catnum in setOf(40931, 53106) })
        assertEquals(0, stats.staleCount)
    }

    @Test
    fun formatsEpochDeltasClearly() {
        assertEquals("0s", OrbitalDiagnosticsReport.formatEpochDelta(0L))
        assertEquals("45s", OrbitalDiagnosticsReport.formatEpochDelta(45_000L))
        assertEquals("5m", OrbitalDiagnosticsReport.formatEpochDelta(5 * 60_000L))
        assertEquals("5m 30s", OrbitalDiagnosticsReport.formatEpochDelta(330_000L))
        assertEquals("3h", OrbitalDiagnosticsReport.formatEpochDelta(3 * 3_600_000L))
        assertEquals("3h 15m", OrbitalDiagnosticsReport.formatEpochDelta((3 * 60 + 15) * 60_000L))
        assertEquals("2d 4h", OrbitalDiagnosticsReport.formatEpochDelta((2 * 24 + 4) * 3_600_000L))
    }

    @Test
    fun plainTextAndJsonExportsAreWellFormedAndExcludePersonalInformation() {
        val owElements = KepsAutoParser.parse(resource("oscarwatch_tle_sample.txt")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        val catalogue = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.OSCARWATCH, owElements)),
            providerPriority = listOf(ProviderIds.OSCARWATCH),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )
        val snapshot = OrbitalDiagnosticsReport.build(
            catalogue = catalogue,
            providerCaches = emptyMap(),
            providerConfigs = DefaultProviders.defaults(),
            config = AggregationConfig(listOf(ProviderIds.OSCARWATCH), listOf(ProviderIds.OSCARWATCH)),
            nowMillis = nowMillis,
        )

        val text = OrbitalDiagnosticsReport.formatPlainText(snapshot, "2.5.0")
        assertTrue(text.contains("AmsatDroid Orbital Data Diagnostics"))
        assertTrue(text.contains("2.5.0"))
        assertTrue(text.contains("Total unique satellites: 9"))

        val jsonText = OrbitalDiagnosticsReport.formatJson(snapshot, "2.5.0")
        val json = JSONObject(jsonText)
        assertEquals("2.5.0", json.getString("appVersion"))
        assertEquals(9, json.getJSONArray("satellites").length())
        assertEquals(2, json.getJSONArray("providers").length())

        // Section 13.4 privacy check: report schema must never contain location, locator, callsign, or device keys
        for (forbidden in listOf("homeLat", "homeLon", "locator", "callsign", "deviceId", "androidId", "password", "token")) {
            assertFalse("Plain text must not contain '$forbidden'", text.contains(forbidden, ignoreCase = true))
            assertFalse("JSON must not contain '$forbidden'", jsonText.contains(forbidden, ignoreCase = true))
        }
    }

    @Test
    fun redactsCredentialsAndQueryTokensFromEndpointsAndErrorsInBothExports() {
        val secretEndpoint = "https://alice:supersecret@mirror.example.org:8443/gp/daily.json?api_key=tok12345#frag"
        val errorWithUrl = "HTTP 403 for $secretEndpoint (Authorization: Bearer eyJhbGciOiJIUzI1NiJ9)"
        val caches = mapOf(
            ProviderIds.AMSAT_GP to ProviderCache(
                providerId = ProviderIds.AMSAT_GP,
                endpoint = secretEndpoint,
                lastAttemptMillis = nowMillis,
                lastStatus = ProviderStatus.FAILED,
                lastError = errorWithUrl,
            ),
        )
        val snapshot = OrbitalDiagnosticsReport.build(
            catalogue = null,
            providerCaches = caches,
            providerConfigs = DefaultProviders.defaults(amsatEndpoint = secretEndpoint),
            config = AggregationConfig(listOf(ProviderIds.AMSAT_GP), listOf(ProviderIds.AMSAT_GP)),
            nowMillis = nowMillis,
        )

        val amsat = snapshot.providers.first { it.providerId == ProviderIds.AMSAT_GP }
        assertEquals("https://mirror.example.org:8443/gp/daily.json", amsat.endpoint)
        val sanitizedError = amsat.lastError!!
        assertTrue(sanitizedError.contains("https://mirror.example.org:8443/gp/daily.json"))
        assertTrue(sanitizedError.contains("Authorization: Bearer <redacted>"))

        val text = OrbitalDiagnosticsReport.formatPlainText(snapshot, "2.5.0")
        val jsonText = OrbitalDiagnosticsReport.formatJson(snapshot, "2.5.0")
        for (secret in listOf("alice", "supersecret", "api_key", "tok12345", "frag", "eyJhbGciOiJIUzI1NiJ9")) {
            assertFalse("Plain text leaked '$secret'", text.contains(secret))
            assertFalse("JSON leaked '$secret'", jsonText.contains(secret))
        }
    }

    @Test
    fun recomputesCatalogueStaleCountAtCurrentTimeWhenOffline() {
        val amsatElements = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        val catalogue = CatalogueAggregator.aggregate(
            snapshots = listOf(ProviderSnapshot(ProviderIds.AMSAT_GP, amsatElements)),
            providerPriority = listOf(ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = nowMillis,
        )
        val staleAtAggregation = catalogue.stats.staleCount

        // Eight days later offline without re-aggregating: every satellite in the sample is now > 7 days old.
        val eightDaysLater = nowMillis + 8L * 86_400_000L
        val snapshot = OrbitalDiagnosticsReport.build(
            catalogue = catalogue,
            providerCaches = emptyMap(),
            providerConfigs = DefaultProviders.defaults(),
            config = AggregationConfig(listOf(ProviderIds.AMSAT_GP), listOf(ProviderIds.AMSAT_GP)),
            nowMillis = eightDaysLater,
        )

        val rowStaleCount = snapshot.satellites.count { it.isStale }
        assertEquals(snapshot.satellites.size, rowStaleCount)
        assertTrue(rowStaleCount > staleAtAggregation)
        assertEquals(rowStaleCount, snapshot.catalogueStats!!.staleCount)
    }
}
