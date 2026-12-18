// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class AggregatedKepsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class RoutingDownloader : KepsDownloader {
        val handlers = ConcurrentHashMap<String, (String?, String?) -> DownloadResponse>()
        val seenEtags = ConcurrentHashMap<String, String?>()
        val seenLastModified = ConcurrentHashMap<String, String?>()
        val calls = ConcurrentHashMap<String, AtomicInteger>()

        override fun download(url: String): DownloadResponse = downloadConditional(url, null, null)

        override fun downloadConditional(
            url: String,
            ifNoneMatch: String?,
            ifModifiedSince: String?,
        ): DownloadResponse {
            calls.computeIfAbsent(url) { AtomicInteger(0) }.incrementAndGet()
            if (ifNoneMatch != null) seenEtags[url] = ifNoneMatch else seenEtags.remove(url)
            if (ifModifiedSince != null) seenLastModified[url] = ifModifiedSince else seenLastModified.remove(url)
            val handler = handlers[url] ?: throw IOException("No scripted response for $url")
            return handler(ifNoneMatch, ifModifiedSince)
        }
    }

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    private val amsatJson get() = resource("amsat_gp_sample.json")
    private val owTle get() = resource("oscarwatch_tle_sample.txt")

    private var now = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
    private val downloader = RoutingDownloader()
    private var config = AggregationConfig(
        enabledProviderIds = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
        providerPriority = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP),
        strategy = AggregationStrategy.NEWEST_EPOCH,
    )

    private var amsatEndpoint = DefaultProviders.DEFAULT_AMSAT_GP_URL

    private fun files() = FileStore(File(tmp.root, "agg"))

    private fun repo(): AggregatedKepsRepository {
        val providers = listOf(
            HttpOrbitalDataProvider(DefaultProviders.oscarWatch(), downloader),
            HttpOrbitalDataProvider(DefaultProviders.amsatGp(amsatEndpoint), downloader),
        )
        return AggregatedKepsRepository(
            files = files(),
            providers = { providers },
            config = { config },
            clock = { now },
        )
    }

    @Test
    fun bothProvidersAvailableProducesPersistedUnionAndWorksOffline() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ ->
            DownloadResponse(200, owTle, etag = "\"ow-1\"", lastModified = "Tue, 08 Dec 2026 12:14:03 GMT")
        }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ ->
            DownloadResponse(200, amsatJson, etag = "\"amsat-1\"", lastModified = "Tue, 08 Dec 2026 13:15:03 GMT")
        }

        val result = repo().refresh()
        assertTrue(result is MultiProviderRefreshResult.Completed)
        val completed = result as MultiProviderRefreshResult.Completed
        assertFalse(completed.anyProviderFailed)
        assertEquals(10, completed.catalogue.satellites.size)
        assertEquals(4, completed.catalogue.stats.commonToAllEnabled)

        // Independent provider caches stored with ETag / Last-Modified and rejected counts
        val owCache = repo().loadProviderCache(ProviderIds.OSCARWATCH)!!
        assertEquals("\"ow-1\"", owCache.etag)
        assertEquals(KepsFormat.TLE_TEXT, owCache.detectedFormat)
        assertEquals(9, owCache.elements.size)
        assertEquals(5, owCache.rejectedCount) // MO-122, ArcticSat-1, SO-125 decayed + IO-86, IO-117 expired

        val amsatCache = repo().loadProviderCache(ProviderIds.AMSAT_GP)!!
        assertEquals("\"amsat-1\"", amsatCache.etag)
        assertEquals(KepsFormat.OMM_JSON, amsatCache.detectedFormat)
        assertEquals(5, amsatCache.elements.size)
        assertEquals(3, amsatCache.rejectedCount) // HYDRA-W null + SO-125 decayed + IO-86 expired

        // Offline startup loads directly from keps_aggregate.json with zero network calls
        val offlineRepo = AggregatedKepsRepository(
            files = files(),
            providers = { emptyList() },
            config = { config },
            clock = { now },
        )
        val loaded = offlineRepo.loadCatalogue()!!
        assertEquals(10, loaded.satellites.size)
        assertEquals(10, offlineRepo.loadTles()!!.size)
    }

    @Test
    fun http304SendsValidatorsAndRetainsCachedProviderElements() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ ->
            DownloadResponse(200, owTle, etag = "\"ow-etag\"", lastModified = "Tue, 08 Dec 2026 12:00:00 GMT")
        }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ ->
            DownloadResponse(200, amsatJson, etag = "\"amsat-etag\"", lastModified = "Tue, 08 Dec 2026 13:00:00 GMT")
        }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)

        // Second refresh: both servers answer HTTP 304 Not Modified
        now += 3_600_000L
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(304, "") }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(304, "") }

        val second = repo().refresh() as MultiProviderRefreshResult.Completed
        assertFalse(second.anyProviderFailed)
        assertEquals("\"ow-etag\"", downloader.seenEtags[DefaultProviders.DEFAULT_OSCARWATCH_URL])
        assertEquals("\"amsat-etag\"", downloader.seenEtags[DefaultProviders.DEFAULT_AMSAT_GP_URL])
        assertEquals(10, second.catalogue.satellites.size)
        assertEquals(ProviderStatus.NOT_MODIFIED, repo().loadProviderCache(ProviderIds.OSCARWATCH)!!.lastStatus)
        assertEquals(ProviderStatus.NOT_MODIFIED, repo().loadProviderCache(ProviderIds.AMSAT_GP)!!.lastStatus)
    }

    @Test
    fun partialFailureUpdatesHealthyProviderAndRetainsFailedProviderCache() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, owTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, amsatJson) }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)

        // AMSAT fails with HTTP 500; OscarWatch still succeeds
        now += 3_600_000L
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(500, "Server error") }

        val partial = repo().refresh() as MultiProviderRefreshResult.Completed
        assertTrue(partial.anyProviderFailed)
        assertEquals(10, partial.catalogue.satellites.size) // AMSAT's cached UO-11 still present!
        val amsatCache = repo().loadProviderCache(ProviderIds.AMSAT_GP)!!
        assertEquals(ProviderStatus.FAILED, amsatCache.lastStatus)
        assertEquals(5, amsatCache.elements.size) // last-known-good preserved
        assertNotNull(amsatCache.lastError)
    }

    @Test
    fun malformedEmptyHtmlAndOversizedResponsesNeverDestroyGoodCaches() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, owTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, amsatJson) }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)

        val badHandlers: List<(String?, String?) -> DownloadResponse> = listOf(
            { _, _ -> DownloadResponse(200, "{broken json") },
            { _, _ -> DownloadResponse(200, "[]") },
            { _, _ -> DownloadResponse(200, "<html><body>502 Bad Gateway</body></html>") },
            { _, _ -> DownloadResponse(404, "Not Found") },
            { _, _ -> throw ResponseTooLargeException(1024) },
            { _, _ -> throw IOException("Read timed out") },
        )

        for (bad in badHandlers) {
            now += 60_000L
            downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = bad
            downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = bad

            val failed = repo().refresh()
            assertTrue(failed is MultiProviderRefreshResult.AllFailed)
            assertEquals(10, (failed as MultiProviderRefreshResult.AllFailed).retainedCatalogue!!.satellites.size)
            assertEquals(10, repo().loadCatalogue()!!.satellites.size)
            assertEquals(9, repo().loadProviderCache(ProviderIds.OSCARWATCH)!!.elements.size)
            assertEquals(5, repo().loadProviderCache(ProviderIds.AMSAT_GP)!!.elements.size)
        }
    }

    @Test
    fun disablingAndReenablingProviderReaggregatesWithoutNetwork() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, owTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, amsatJson) }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)
        downloader.calls.clear()

        // Disable AMSAT -> only OscarWatch's 9 satellites remain, zero HTTP calls
        config = config.copy(enabledProviderIds = listOf(ProviderIds.OSCARWATCH))
        val owOnly = repo().reaggregate()!!
        assertEquals(9, owOnly.satellites.size)
        assertTrue(downloader.calls.isEmpty())

        // Re-enable AMSAT -> all 10 satellites return from persisted cache, zero HTTP calls
        config = config.copy(enabledProviderIds = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP))
        val restored = repo().reaggregate()!!
        assertEquals(10, restored.satellites.size)
        assertTrue(downloader.calls.isEmpty())
    }

    @Test
    fun concurrentRefreshesSerializeCleanlyUnderLock() {
        val activeRefreshes = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val gate = CountDownLatch(1)

        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ ->
            val cur = activeRefreshes.incrementAndGet()
            maxConcurrent.accumulateAndGet(cur, ::maxOf)
            Thread.sleep(50)
            activeRefreshes.decrementAndGet()
            DownloadResponse(200, owTle)
        }
        config = config.copy(enabledProviderIds = listOf(ProviderIds.OSCARWATCH))

        val r1 = repo()
        val r2 = repo()
        val results = java.util.Collections.synchronizedList(ArrayList<MultiProviderRefreshResult>())
        val threads = listOf(r1, r2).map { r ->
            Thread {
                gate.await()
                results.add(r.refresh())
            }.also { it.start() }
        }
        gate.countDown()
        threads.forEach { it.join(10_000) }

        assertEquals(2, results.size)
        assertTrue(results.all { it is MultiProviderRefreshResult.Completed })
        assertEquals("Refreshes must not overlap", 1, maxConcurrent.get())
    }

    @Test
    fun loadCatalogueRecomputesAllMembershipStatsAfterDecayFiltering() {
        // Download on MO-122's epoch day when both ISS and MO-122 are above 100 km and common to both providers.
        now = Instant.parse("2026-11-29T19:00:00Z").toEpochMilli()
        val bothActiveTle = """
            ISS
            1 25544U 98067A   26333.79069534  .00008710  00000-0  16156-3 0  9994
            2 25544  51.6296 158.7492 0007309 107.1355 253.0434 15.49783396598736
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
        """.trimIndent()
        val bothActiveJson = """[
            {"OBJECT_NAME":"ISS","NORAD_CAT_ID":25544,"EPOCH":"2026-11-29T18:58:36.077376","MEAN_MOTION":15.49783396,
             "ECCENTRICITY":0.0007309,"INCLINATION":51.6296,"RA_OF_ASC_NODE":158.7492,"ARG_OF_PERICENTER":107.1355,
             "MEAN_ANOMALY":253.0434,"BSTAR":0.00016156,"MEAN_MOTION_DOT":0.0000871,"MEAN_MOTION_DDOT":0.0},
            {"OBJECT_NAME":"MO-122","NORAD_CAT_ID":60209,"EPOCH":"2026-11-29T18:58:36.077376","MEAN_MOTION":16.35897791,
             "ECCENTRICITY":0.0003805,"INCLINATION":97.1701,"RA_OF_ASC_NODE":198.4556,"ARG_OF_PERICENTER":258.7257,
             "MEAN_ANOMALY":101.3614,"BSTAR":0.0082675,"MEAN_MOTION_DOT":0.06420761,"MEAN_MOTION_DDOT":0.0000023963}
        ]"""
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, bothActiveTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, bothActiveJson) }
        val completed = repo().refresh() as MultiProviderRefreshResult.Completed
        assertEquals(2, completed.catalogue.stats.totalUnique)
        assertEquals(2, completed.catalogue.stats.commonToAllEnabled)

        // Ten days later offline, MO-122 is filtered out on load; every stat must reflect only ISS (count = 1).
        now += 10L * 86_400_000L
        val loaded = repo().loadCatalogue()!!
        assertEquals(1, loaded.satellites.size)
        assertEquals(1, loaded.stats.totalUnique)
        assertEquals(1, loaded.stats.commonToAllEnabled)
        assertEquals(1, loaded.stats.selectedByProvider.values.sum())
        assertEquals(1, loaded.stats.staleCount)
    }

    @Test
    fun loadCatalogueReturnsEmptyCatalogueWhenEveryCachedSatelliteHasDecayed() {
        now = Instant.parse("2026-11-29T19:00:00Z").toEpochMilli()
        val onlyMo122 = """
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
        """.trimIndent()
        config = config.copy(enabledProviderIds = listOf(ProviderIds.OSCARWATCH))
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, onlyMo122) }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)
        assertEquals(1, repo().loadCatalogue()!!.satellites.size)

        now += 10L * 86_400_000L
        val exhausted = repo().loadCatalogue()!!
        assertTrue("All-decayed aggregate must return empty catalogue rather than null or decayed entries", exhausted.satellites.isEmpty())
        assertEquals(0, exhausted.stats.totalUnique)
        assertTrue(repo().loadTles()!!.isEmpty())
    }

    @Test
    fun http304AfterAllCachedElementsExpirePublishesEmptyCatalogue() {
        config = config.copy(enabledProviderIds = listOf(ProviderIds.AMSAT_GP))
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ ->
            DownloadResponse(200, amsatJson, etag = "\"amsat-1\"")
        }
        val initial = repo().refresh() as MultiProviderRefreshResult.Completed
        assertEquals(5, initial.catalogue.satellites.size)

        // Advance 40 days so all 5 LEO satellites expire (>30d), and server answers HTTP 304 Not Modified.
        now += 40L * 86_400_000L
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(304, "") }
        val refreshed = repo().refresh()
        assertTrue("Expected Completed with empty pruned catalogue on 304, got $refreshed", refreshed is MultiProviderRefreshResult.Completed)
        val completed = refreshed as MultiProviderRefreshResult.Completed
        assertTrue(completed.catalogue.satellites.isEmpty())
        assertEquals(0, completed.catalogue.stats.totalUnique)
        assertTrue(repo().loadCatalogue()!!.satellites.isEmpty())

        // Changing strategy/priority via reaggregate() must persist the empty aggregate rather than returning null.
        config = config.copy(strategy = AggregationStrategy.PROVIDER_PRIORITY)
        val reagg = repo().reaggregate()
        assertNotNull("Exhausted cached provider must persist empty aggregate, not null", reagg)
        assertTrue(reagg!!.satellites.isEmpty())
        assertNotNull(repo().loadCatalogue())
        assertTrue(repo().loadCatalogue()!!.satellites.isEmpty())
    }

    @Test
    fun reaggregateDeletesObsoleteAggregateWhenRemainingEnabledProviderHasNoCache() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, owTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(503, "Unavailable") }
        val first = repo().refresh() as MultiProviderRefreshResult.Completed
        assertEquals(9, first.catalogue.satellites.size)

        // Disable OscarWatch while AMSAT has never succeeded -> obsolete aggregate must be cleared, not retained.
        config = config.copy(enabledProviderIds = listOf(ProviderIds.AMSAT_GP))
        assertNull(repo().reaggregate())
        assertNull(repo().loadCatalogue())
    }

    @Test
    fun malformedReplacementPreservesLastKnownGoodWhileDeorbitAndAbsenceDoNot() {
        now = Instant.parse("2026-11-29T19:00:00Z").toEpochMilli()
        val initialJson = """[
            {"OBJECT_NAME":"ISS","NORAD_CAT_ID":25544,"EPOCH":"2026-11-29T18:58:36","MEAN_MOTION":15.49783396,
             "ECCENTRICITY":0.0007309,"INCLINATION":51.6296,"RA_OF_ASC_NODE":158.7492,"ARG_OF_PERICENTER":107.1355,
             "MEAN_ANOMALY":253.0434,"BSTAR":0.00016156,"MEAN_MOTION_DOT":0.0000871,"MEAN_MOTION_DDOT":0.0},
            {"OBJECT_NAME":"AO-07","NORAD_CAT_ID":7530,"EPOCH":"2026-11-29T18:00:00","MEAN_MOTION":12.5368,
             "ECCENTRICITY":0.0012,"INCLINATION":101.98,"RA_OF_ASC_NODE":357.35,"ARG_OF_PERICENTER":158.15,
             "MEAN_ANOMALY":214.02,"BSTAR":9.35e-5,"MEAN_MOTION_DOT":0.0,"MEAN_MOTION_DDOT":0.0},
            {"OBJECT_NAME":"MO-122","NORAD_CAT_ID":60209,"EPOCH":"2026-11-29T18:58:36","MEAN_MOTION":16.35897791,
             "ECCENTRICITY":0.0003805,"INCLINATION":97.1701,"RA_OF_ASC_NODE":198.4556,"ARG_OF_PERICENTER":258.7257,
             "MEAN_ANOMALY":101.3614,"BSTAR":0.0082675,"MEAN_MOTION_DOT":0.06420761,"MEAN_MOTION_DDOT":0.0000023963}
        ]"""
        config = config.copy(enabledProviderIds = listOf(ProviderIds.AMSAT_GP))
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, initialJson) }
        val first = repo().refresh() as MultiProviderRefreshResult.Completed
        assertEquals(3, first.catalogue.satellites.size)

        // Ten days later: ISS is updated, AO-07 has a malformed replacement (eccentricity >= 1), MO-122 is explicitly deorbited.
        now += 10L * 86_400_000L
        val nextJson = """[
            {"OBJECT_NAME":"ISS","NORAD_CAT_ID":25544,"EPOCH":"2026-12-09T18:00:00","MEAN_MOTION":15.498,
             "ECCENTRICITY":0.00073,"INCLINATION":51.63,"RA_OF_ASC_NODE":150.0,"ARG_OF_PERICENTER":100.0,
             "MEAN_ANOMALY":250.0,"BSTAR":0.00016,"MEAN_MOTION_DOT":0.00008,"MEAN_MOTION_DDOT":0.0},
            {"OBJECT_NAME":"AO-07","NORAD_CAT_ID":7530,"EPOCH":"2026-12-09T18:00:00","MEAN_MOTION":12.5368,
             "ECCENTRICITY":1.5,"INCLINATION":101.98,"RA_OF_ASC_NODE":357.35,"ARG_OF_PERICENTER":158.15,
             "MEAN_ANOMALY":214.02},
            {"OBJECT_NAME":"MO-122","NORAD_CAT_ID":60209,"EPOCH":"2026-11-29T18:58:36","MEAN_MOTION":16.35897791,
             "ECCENTRICITY":0.0003805,"INCLINATION":97.1701,"RA_OF_ASC_NODE":198.4556,"ARG_OF_PERICENTER":258.7257,
             "MEAN_ANOMALY":101.3614,"BSTAR":0.0082675,"MEAN_MOTION_DOT":0.06420761,"MEAN_MOTION_DDOT":0.0000023963}
        ]"""
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, nextJson) }
        val second = repo().refresh() as MultiProviderRefreshResult.Completed

        val catnums = second.catalogue.satellites.map { it.elements.catnum }.toSet()
        assertEquals(setOf(25544, 7530), catnums) // ISS fresh, AO-07 retained from cache, MO-122 dropped as deorbited
        val ao7 = second.catalogue.satellites.first { it.elements.catnum == 7530 }
        assertNull("Malformed replacement must retain last-known-good without entering withdrawal grace", ao7.withdrawnSinceMillis)
    }

    @Test
    fun endpointChangeFailureDoesNotRelabelCachedValidatorsToNewUrl() {
        config = config.copy(enabledProviderIds = listOf(ProviderIds.AMSAT_GP))
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ ->
            DownloadResponse(200, amsatJson, etag = "\"old-etag\"", lastModified = "Tue, 08 Dec 2026 00:00:00 GMT")
        }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)

        // Change endpoint to a new URL that fails on first attempt.
        val newUrl = "https://mirror.amsat.org/gpdata/daily-bulletin.json"
        amsatEndpoint = newUrl
        downloader.handlers[newUrl] = { _, _ -> DownloadResponse(503, "Busy") }
        now += 60_000L
        assertTrue(repo().refresh() is MultiProviderRefreshResult.AllFailed)

        // Cached endpoint must remain the old URL whose elements/etag are stored.
        assertEquals(DefaultProviders.DEFAULT_AMSAT_GP_URL, repo().loadProviderCache(ProviderIds.AMSAT_GP)!!.endpoint)

        // Next refresh against the new URL must NOT send the old URL's ETag or Last-Modified.
        now += 60_000L
        downloader.handlers[newUrl] = { _, _ -> DownloadResponse(200, amsatJson, etag = "\"new-etag\"") }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)
        assertNull(downloader.seenEtags[newUrl])
        assertNull(downloader.seenLastModified[newUrl])
        assertEquals(newUrl, repo().loadProviderCache(ProviderIds.AMSAT_GP)!!.endpoint)
    }

    @Test
    fun aggregateWriteFailureReturnsAllFailedWithPersistenceErrorInsteadOfFalseSuccess() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, owTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, amsatJson) }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)

        // Block atomic temp file creation for keps_aggregate.json (simulating a full/unwritable disk).
        File(tmp.root, "agg/${AggregatedKepsStore.AGGREGATE_FILE}.tmp").mkdirs()
        now += 60_000L
        val result = repo().refresh()
        assertTrue("Expected AllFailed on persistence error, got $result", result is MultiProviderRefreshResult.AllFailed)
        val failed = result as MultiProviderRefreshResult.AllFailed
        assertNotNull(failed.persistenceError)
        assertEquals(10, failed.retainedCatalogue!!.satellites.size)
    }

    @Test
    fun respectPermanentBackoffSkipsPermanentlyRefusedProviderWhileRetryingTransientProvider() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(403, "Forbidden") }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(503, "Busy") }
        val first = repo().refresh(respectPermanentBackoff = true) as MultiProviderRefreshResult.AllFailed
        assertEquals(true, first.providerResults.first { it.providerId == ProviderIds.OSCARWATCH }.isPermanentFailure)
        assertEquals(false, first.providerResults.first { it.providerId == ProviderIds.AMSAT_GP }.isPermanentFailure)
        assertEquals(1, downloader.calls[DefaultProviders.DEFAULT_OSCARWATCH_URL]!!.get())
        assertEquals(1, downloader.calls[DefaultProviders.DEFAULT_AMSAT_GP_URL]!!.get())

        // Retry 5 minutes later: permanently refused OscarWatch must NOT be hit again, while transient AMSAT is retried.
        now += 5 * 60_000L
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, amsatJson) }
        val retry = repo().refresh(respectPermanentBackoff = true) as MultiProviderRefreshResult.Completed
        assertTrue(retry.anyProviderFailed)
        assertEquals(1, downloader.calls[DefaultProviders.DEFAULT_OSCARWATCH_URL]!!.get())
        assertEquals(2, downloader.calls[DefaultProviders.DEFAULT_AMSAT_GP_URL]!!.get())
    }

    @Test
    fun storeRoundTripsSpecialCharactersAndMetadataOnlyDecode() {
        val weirdName = "SAT \"Alpha\" \\ Line1\nLine2\t\u0007"
        val elem = OmmJsonParser.parse(amsatJson).elements.first().copy(name = weirdName, objectId = "2026-001\"A")
        val cache = ProviderCache(
            providerId = ProviderIds.AMSAT_GP,
            endpoint = DefaultProviders.DEFAULT_AMSAT_GP_URL,
            detectedFormat = KepsFormat.OMM_JSON,
            elements = listOf(elem),
            rejectedCount = 2,
            fetchedAtMillis = now,
            validatedAtMillis = now,
            lastAttemptMillis = now,
            etag = "W/\"etag\\quote\"",
            lastModified = "Tue, 08 Dec 2026 00:00:00 GMT",
            lastStatus = ProviderStatus.FAILED,
            lastError = "HTTP 503:\n\"Service\\Unavailable\"\t\u0001",
            permanentFailureAtMillis = null,
            permanentFailureEndpoint = null,
        )
        val encodedCache = AggregatedKepsStore.encodeProviderCache(cache)
        val decodedCache = AggregatedKepsStore.decodeProviderCache(encodedCache)!!
        assertEquals(cache, decodedCache)

        val metaOnly = AggregatedKepsStore.decodeProviderCacheMetadata(encodedCache)!!
        assertEquals(cache.providerId, metaOnly.providerId)
        assertEquals(cache.endpoint, metaOnly.endpoint)
        assertEquals(cache.lastStatus, metaOnly.lastStatus)
        assertEquals(cache.lastError, metaOnly.lastError)
        assertEquals(cache.lastAttemptMillis, metaOnly.lastAttemptMillis)
        assertEquals(cache.etag, metaOnly.etag)

        val catalogue = uk.me.g4dpz.HamSatDroid.domain.CatalogueAggregator.aggregate(
            snapshots = listOf(uk.me.g4dpz.HamSatDroid.domain.ProviderSnapshot(ProviderIds.AMSAT_GP, listOf(elem))),
            providerPriority = listOf(ProviderIds.AMSAT_GP),
            strategy = AggregationStrategy.NEWEST_EPOCH,
            nowMillis = now,
        )
        val decodedCatalogue = AggregatedKepsStore.decodeAggregate(AggregatedKepsStore.encodeAggregate(catalogue))!!
        assertEquals(catalogue, decodedCatalogue)

        // KepsJson.encode/decode round-trips \b, \f, \r, quotes, backslashes, control chars and UTF-16 surrogates.
        val allEscapes = elem.copy(name = "A\bB\u000CC\rD\"E\\F\u0001\uD83D\uDEF0")
        val stored = StoredKeps("TEST\"\\SRC", now, listOf(allEscapes))
        assertEquals(stored, KepsJson.decode(KepsJson.encode(stored)))

        // Non-finite doubles are rejected with JSONException just like org.json.JSONObject.put.
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            try {
                KepsJson.encode(StoredKeps("TEST", now, listOf(elem.copy(bstar = bad))))
                org.junit.Assert.fail("Expected JSONException for non-finite double $bad")
            } catch (expected: org.json.JSONException) {
                // expected
            }
        }

        // Malformed nullable fields in provider cache JSON: non-numeric long returns null, empty string returns null.
        val badLongJson = encodedCache.replace("\"fetchedAtMillis\":$now", "\"fetchedAtMillis\":\"not-a-number\"")
        assertNull(AggregatedKepsStore.decodeProviderCache(badLongJson))
        val badBoolLongJson = encodedCache.replace("\"fetchedAtMillis\":$now", "\"fetchedAtMillis\":true")
        assertNull(AggregatedKepsStore.decodeProviderCache(badBoolLongJson))
        val emptyErrJson = encodedCache.replace(
            "\"lastError\":\"HTTP 503:\\n\\\"Service\\\\Unavailable\\\"\\t\\u0001\"",
            "\"lastError\":\"\"",
        )
        assertNull(AggregatedKepsStore.decodeProviderCache(emptyErrJson)!!.lastError)
    }
}
