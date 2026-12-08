// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    private fun files() = FileStore(File(tmp.root, "agg"))

    private fun repo(): AggregatedKepsRepository {
        val providers = listOf(
            HttpOrbitalDataProvider(DefaultProviders.oscarWatch(), downloader),
            HttpOrbitalDataProvider(DefaultProviders.amsatGp(), downloader),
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
        assertEquals(12, completed.catalogue.satellites.size)
        assertEquals(5, completed.catalogue.stats.commonToAllEnabled)

        // Independent provider caches stored with ETag / Last-Modified and rejected counts
        val owCache = repo().loadProviderCache(ProviderIds.OSCARWATCH)!!
        assertEquals("\"ow-1\"", owCache.etag)
        assertEquals(KepsFormat.TLE_TEXT, owCache.detectedFormat)
        assertEquals(11, owCache.elements.size)
        assertEquals(3, owCache.rejectedCount) // MO-122, ArcticSat-1, SO-125 decayed

        val amsatCache = repo().loadProviderCache(ProviderIds.AMSAT_GP)!!
        assertEquals("\"amsat-1\"", amsatCache.etag)
        assertEquals(KepsFormat.OMM_JSON, amsatCache.detectedFormat)
        assertEquals(6, amsatCache.elements.size)
        assertEquals(2, amsatCache.rejectedCount) // HYDRA-W null + SO-125 decayed

        // Offline startup loads directly from keps_aggregate.json with zero network calls
        val offlineRepo = AggregatedKepsRepository(
            files = files(),
            providers = { emptyList() },
            config = { config },
            clock = { now },
        )
        val loaded = offlineRepo.loadCatalogue()!!
        assertEquals(12, loaded.satellites.size)
        assertEquals(12, offlineRepo.loadTles()!!.size)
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
        assertEquals(12, second.catalogue.satellites.size)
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
        assertEquals(12, partial.catalogue.satellites.size) // AMSAT's cached UO-11 still present!
        val amsatCache = repo().loadProviderCache(ProviderIds.AMSAT_GP)!!
        assertEquals(ProviderStatus.FAILED, amsatCache.lastStatus)
        assertEquals(6, amsatCache.elements.size) // last-known-good preserved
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
            assertEquals(12, (failed as MultiProviderRefreshResult.AllFailed).retainedCatalogue!!.satellites.size)
            assertEquals(12, repo().loadCatalogue()!!.satellites.size)
            assertEquals(11, repo().loadProviderCache(ProviderIds.OSCARWATCH)!!.elements.size)
            assertEquals(6, repo().loadProviderCache(ProviderIds.AMSAT_GP)!!.elements.size)
        }
    }

    @Test
    fun disablingAndReenablingProviderReaggregatesWithoutNetwork() {
        downloader.handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { _, _ -> DownloadResponse(200, owTle) }
        downloader.handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { _, _ -> DownloadResponse(200, amsatJson) }
        assertTrue(repo().refresh() is MultiProviderRefreshResult.Completed)
        downloader.calls.clear()

        // Disable AMSAT -> only OscarWatch's 11 satellites remain, zero HTTP calls
        config = config.copy(enabledProviderIds = listOf(ProviderIds.OSCARWATCH))
        val owOnly = repo().reaggregate()!!
        assertEquals(11, owOnly.satellites.size)
        assertTrue(downloader.calls.isEmpty())

        // Re-enable AMSAT -> all 12 satellites return from persisted cache, zero HTTP calls
        config = config.copy(enabledProviderIds = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP))
        val restored = repo().reaggregate()!!
        assertEquals(12, restored.satellites.size)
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
}
