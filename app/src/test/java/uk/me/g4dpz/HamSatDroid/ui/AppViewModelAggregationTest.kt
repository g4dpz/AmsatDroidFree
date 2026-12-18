// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uk.me.g4dpz.HamSatDroid.data.AggregatedKepsRepository
import uk.me.g4dpz.HamSatDroid.data.AggregatedKepsStore
import uk.me.g4dpz.HamSatDroid.data.DefaultProviders
import uk.me.g4dpz.HamSatDroid.data.DownloadResponse
import uk.me.g4dpz.HamSatDroid.data.FileStore
import uk.me.g4dpz.HamSatDroid.data.HttpOrbitalDataProvider
import uk.me.g4dpz.HamSatDroid.data.KepsDownloader
import uk.me.g4dpz.HamSatDroid.data.KepsRepository
import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.KepsUpdateInterval
import uk.me.g4dpz.HamSatDroid.data.MultiProviderRefreshResult
import uk.me.g4dpz.HamSatDroid.data.PassStore
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.domain.PassCalculator
import uk.me.g4dpz.HamSatDroid.testsupport.FakeDownloader
import uk.me.g4dpz.HamSatDroid.testsupport.MemoryStore
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelAggregationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()
    private val memory = MemoryStore()
    private val settings = SettingsRepository(memory)
    private var now = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

    private val handlers = ConcurrentHashMap<String, () -> DownloadResponse>()
    private val routingDownloader = KepsDownloader { url ->
        handlers[url]?.invoke() ?: throw IOException("No scripted response for $url")
    }

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    private val amsatJson get() = resource("amsat_gp_sample.json")
    private val owTle get() = resource("oscarwatch_tle_sample.txt")
    private val bundledTle get() = File("src/main/res/raw/nasabare.txt").readText()

    private fun files() = FileStore(File(tmp.root, "data"))

    private fun aggregatedRepo(): AggregatedKepsRepository = AggregatedKepsRepository(
        files = files(),
        providers = {
            DefaultProviders.defaults(amsatEndpoint = settings.amsatGpEndpoint.value)
                .map { HttpOrbitalDataProvider(it, routingDownloader) }
        },
        config = { settings.aggregationConfig() },
        clock = { now },
    )

    private fun viewModel(legacyDownloader: FakeDownloader = FakeDownloader()): AppViewModel = AppViewModel(
        keps = KepsRepository(files(), legacyDownloader, { bundledTle }, { now }, { settings.kepsSource.value }),
        passStore = PassStore(files()),
        settings = settings,
        calculator = PassCalculator(),
        clock = { now },
        workDispatcher = dispatcher,
        ioDispatcher = dispatcher,
        aggregatedKeps = aggregatedRepo(),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        settings.homeLat.value = "51.5"
        settings.homeLon.value = "-0.1"
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun firstLaunchBootstrapsMultiSourceCatalogueAndPreservesSelection() = runTest {
        settings.selectedCatnum.value = 101101 // SO-131 (6-digit NORAD ID)
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }

        val vm = viewModel()
        val state = vm.state.value

        assertEquals(10, state.satellites.size)
        assertEquals(101101, state.selectedCatnum)
        assertEquals("SO-131", state.selectedSatellite!!.name)
        assertEquals(ProviderIds.OSCARWATCH, state.selectedSatellite!!.providerId)
        assertEquals("AGGREGATED", state.keps!!.source)
        assertFalse(state.keps.isBundled)
        assertEquals(listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP), state.keps.enabledProviders)

        val event = withTimeout(1000) { vm.events.first() } as UiEvent.AggregatedKepsUpdated
        assertEquals(10, event.totalCount)
        assertEquals(4, event.commonCount)
        assertFalse(event.anyProviderFailed)
    }

    @Test
    fun disablingProviderInSettingsImmediatelyReaggregatesFromCache() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }

        val vm = viewModel()
        assertEquals(10, vm.state.value.satellites.size)

        // Remove network handlers so any accidental network call would fail
        handlers.clear()
        settings.enabledProviders.value = listOf(ProviderIds.OSCARWATCH)
        assertEquals(9, vm.state.value.satellites.size)
        assertEquals(listOf(ProviderIds.OSCARWATCH), vm.state.value.keps!!.enabledProviders)

        // Re-enable AMSAT -> cached AMSAT satellites reappear immediately without network
        settings.enabledProviders.value = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP)
        assertEquals(10, vm.state.value.satellites.size)
    }

    @Test
    fun partialFailureReportsPartialSuccessAndTotalFailureRetainsCatalogue() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(500, "Server error") }

        val vm = viewModel()
        val partial = withTimeout(1000) { vm.events.first() } as UiEvent.AggregatedKepsUpdated
        assertTrue(partial.anyProviderFailed)
        assertEquals(9, partial.totalCount)

        // Now both fail on a manual refresh -> KepsFailed emitted, 9 satellites preserved
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(503, "Unavailable") }
        vm.refreshAllKeps(userRequested = true)
        val failed = withTimeout(1000) { vm.events.first() } as UiEvent.KepsFailed
        assertTrue(failed.reason.isNotBlank())
        assertEquals(9, vm.state.value.satellites.size)
    }

    @Test
    fun offlineStartupLoadsPersistedAggregateAndManualModePreservesLegacyCacheOnUpgrade() = runTest {
        // Pre-populate legacy single-source file as on an upgraded v2.5.0 install
        val legacyDownloader = FakeDownloader().apply { next = { DownloadResponse(200, amsatJson) } }
        KepsRepository(files(), legacyDownloader, { bundledTle }, { now })
            .refresh(KepsSource.AMATEUR_CELESTRAK)
        settings.kepsUpdateInterval.value = KepsUpdateInterval.MANUAL

        // No keps_aggregate.json yet and MANUAL mode -> keeps legacy 5 active satellites without downloading
        val upgraded = viewModel(legacyDownloader)
        assertEquals(5, upgraded.state.value.satellites.size)
        assertFalse(upgraded.state.value.keps!!.isBundled)

        // Manual refresh populates aggregate catalogue
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        upgraded.refreshAllKeps(userRequested = true)
        assertEquals(10, upgraded.state.value.satellites.size)

        // Subsequent completely offline launch loads directly from keps_aggregate.json
        handlers.clear()
        val offline = viewModel()
        assertEquals(10, offline.state.value.satellites.size)
        assertEquals("AGGREGATED", offline.state.value.keps!!.source)
    }

    @Test
    fun http304AfterAllElementsExpireClearsActiveSatellitesWithoutRestoringBundled() = runTest {
        settings.enabledProviders.value = listOf(ProviderIds.AMSAT_GP)
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson, etag = "\"v1\"") }

        val vm = viewModel()
        assertEquals(5, vm.state.value.satellites.size)
        vm.selectSatellite(25544)
        vm.setHoursAhead(24)
        vm.calculate()
        assertTrue("Expected calculated ISS passes before expiry", vm.state.value.passes.isNotEmpty())
        assertNotNull("Expected saved passes in passStore", PassStore(files()).load())

        // Advance 40 days so all 5 LEO satellites expire, and server answers HTTP 304 Not Modified.
        now += 40L * 86_400_000L
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(304, "") }
        vm.refreshAllKeps(userRequested = true)

        assertTrue("Expired satellites must be cleared rather than retained or replaced by bundled", vm.state.value.satellites.isEmpty())
        assertTrue("Displayed passes for expired satellites must be cleared", vm.state.value.passes.isEmpty())
        assertNull("Saved passes in passStore must be cleared so they cannot reappear on restart", PassStore(files()).load())
        assertEquals("AGGREGATED", vm.state.value.keps!!.source)
        assertFalse(vm.state.value.keps!!.isBundled)

        // Changing aggregation strategy in MANUAL mode preserves the empty exhausted catalogue rather than loading bundled.
        settings.kepsUpdateInterval.value = KepsUpdateInterval.MANUAL
        settings.aggregationStrategy.value = uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy.PROVIDER_PRIORITY
        assertTrue(vm.state.value.satellites.isEmpty())
        assertEquals("AGGREGATED", vm.state.value.keps!!.source)

        // Subsequent offline launch in MANUAL mode also preserves empty exhausted state instead of loading bundled 2010 TLEs.
        handlers.clear()
        val offline = viewModel()
        assertTrue(offline.state.value.satellites.isEmpty())
        assertTrue(offline.state.value.passes.isEmpty())
        assertEquals("AGGREGATED", offline.state.value.keps!!.source)
    }

    @Test
    fun staleVersionApplyLoadedCatalogueFallsBackToLatestPersistedStateAndTracksLastFailure() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        val vm = viewModel()
        assertEquals(10, vm.state.value.satellites.size)
        val staleCatalogue = aggregatedRepo().loadCatalogue()!!
        val staleVersion = aggregatedRepo().aggregateVersion()

        // Disable OscarWatch -> reaggregates to AMSAT-only (5 satellites) and advances aggregateVersion.
        settings.enabledProviders.value = listOf(ProviderIds.AMSAT_GP)
        assertEquals(5, vm.state.value.satellites.size)

        // Simulate an older concurrent refresh finishing late and attempting to apply staleCatalogue with staleVersion:
        // version mismatch must reload latest disk state (5 satellites) rather than resurrecting the 10-sat catalogue.
        vm.applyLoadedCatalogue(staleCatalogue, staleVersion, aggregatedRepo().lastModifiedMillis(), vm.state.value.selectedCatnum)
        assertEquals(5, vm.state.value.satellites.size)

        // Partial failure on Completed records lastFailure via applyAggregated without needing finally re-read.
        settings.enabledProviders.value = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP)
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(503, "Unavailable") }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        now += 60_000L
        vm.refreshAllKeps(userRequested = true)
        assertNotNull("Partial failure Completed must still surface provider lastFailure", vm.state.value.keps?.lastFailure)
        assertEquals(ProviderIds.OSCARWATCH, vm.state.value.keps?.lastFailure?.source)

        // AllFailed also updates lastFailure in finally.
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(503, "Busy") }
        now += 60_000L
        vm.refreshAllKeps(userRequested = true)
        assertNotNull("AllFailed must surface latest provider failure", vm.state.value.keps?.lastFailure)
    }

    @Test
    fun theProviderFailureStillShowsWhenTheAggregateWasRemovedBeforeItWasPublished() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(503, "Unavailable") }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        val vm = viewModel()
        val repo = aggregatedRepo()
        now += 60_000L
        val result = repo.refresh(respectPermanentBackoff = false) as MultiProviderRefreshResult.Completed
        assertTrue(result.anyProviderFailed)
        // the aggregate is deleted and the version moves on before the result is published
        files().delete(AggregatedKepsStore.AGGREGATE_FILE)
        vm.applyLoadedCatalogue(result.catalogue, result.aggregateVersion - 1, result.aggregateModifiedMillis, vm.state.value.selectedCatnum)
        assertNotEquals("the single-source copy is showing", "AGGREGATED", vm.state.value.keps?.source)
        assertEquals(ProviderIds.OSCARWATCH, vm.state.value.keps?.lastFailure?.source)
    }

    @Test
    fun aFileWrittenAfterARefreshWasPublishedIsNoticedAtTheNextStart() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        val vm = viewModel()
        val repo = aggregatedRepo()
        now += 60_000L
        val result = repo.refresh(respectPermanentBackoff = false) as MultiProviderRefreshResult.Completed
        assertEquals("the stamp belongs to the file just written", File(tmp.root, "data/${AggregatedKepsStore.AGGREGATE_FILE}").lastModified(), result.aggregateModifiedMillis)
        // another writer (the background worker) replaces the file, with a later time, before this result is shown
        val smaller = result.catalogue.copy(satellites = result.catalogue.satellites.take(2))
        files().writeTextAtomic(AggregatedKepsStore.AGGREGATE_FILE, AggregatedKepsStore.encodeAggregate(smaller))
        val file = File(tmp.root, "data/${AggregatedKepsStore.AGGREGATE_FILE}")
        file.setLastModified(result.aggregateModifiedMillis!! + 5_000L)
        assertEquals("no version bump: the raw write is invisible to the version check", result.aggregateVersion, repo.aggregateVersion())
        vm.applyLoadedCatalogue(result.catalogue, result.aggregateVersion, result.aggregateModifiedMillis, vm.state.value.selectedCatnum)
        assertEquals(result.catalogue.satellites.size, vm.state.value.satellites.size)
        // the time recorded is the stamp of the catalogue shown, not the newer file's, so the next start reloads
        vm.onStart()
        assertEquals(2, vm.state.value.satellites.size)
    }

    @Test
    fun aRefreshThatCrossesTheExpiryLineShowsWhatAReloadWouldShow() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        val vm = viewModel()
        val before = vm.state.value.satellites.size
        assertEquals(10, before)
        now += 60_000L
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { now += 40L * 86_400_000L; DownloadResponse(200, owTle) }
        vm.refreshAllKeps(userRequested = true) // the clock moves 40 days while the fetch is in flight
        val reloaded = viewModel().state.value.satellites.map { it.catnum }.toSet()
        assertTrue("some elements have expired by now ($before before)", reloaded.size < before)
        assertEquals(reloaded, vm.state.value.satellites.map { it.catnum }.toSet())
        // the first event is the start-up update; the second is this refresh
        val event = withTimeout(1000) { vm.events.take(2).toList().last() } as UiEvent.AggregatedKepsUpdated
        assertEquals("the message counts what is on screen", reloaded.size, event.totalCount)
    }

    @Test
    fun aWriteInProgressHoldsBackThePublicationOfAnOlderCatalogue() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        val vm = viewModel()
        val older = aggregatedRepo().loadCatalogue()!!
        val olderVersion = aggregatedRepo().aggregateVersion()
        val olderCount = older.satellites.size
        // A background write has replaced the file but not yet bumped the version; it writes a smaller catalogue
        val inWrite = java.util.concurrent.CountDownLatch(1)
        val letWriteGo = java.util.concurrent.CountDownLatch(1)
        val writer = AggregatedKepsRepository(
            files = files(),
            providers = { emptyList() },
            config = { settings.aggregationConfig().copy(enabledProviderIds = listOf(ProviderIds.AMSAT_GP)) },
            clock = { now },
        ).apply {
            beforeVersionBump = {
                inWrite.countDown()
                assertTrue(letWriteGo.await(10, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
        val writing = kotlin.concurrent.thread { writer.reaggregateWithVersion() }
        assertTrue(inWrite.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val publishing = kotlin.concurrent.thread {
            vm.applyLoadedCatalogue(older, olderVersion, null, vm.state.value.selectedCatnum)
        }
        publishing.join(300) // it must wait for the write rather than publish the older catalogue
        assertTrue("publication waited for the write", publishing.isAlive)
        assertEquals(olderCount, vm.state.value.satellites.size)
        letWriteGo.countDown()
        writing.join(10_000)
        publishing.join(10_000)
        val onDisk = aggregatedRepo().loadCatalogue()!!.satellites.map { it.elements.catnum }.toSet()
        assertTrue("the write changed the catalogue", onDisk.size < olderCount)
        assertEquals("the screen converged on the written catalogue", onDisk, vm.state.value.satellites.map { it.catnum }.toSet())
    }

    @Test
    fun aDownloadInFlightDoesNotHoldUpPublication() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        val vm = viewModel()
        val catalogue = aggregatedRepo().loadCatalogue()!!
        val version = aggregatedRepo().aggregateVersion()
        val downloading = java.util.concurrent.CountDownLatch(1)
        val letDownloadGo = java.util.concurrent.CountDownLatch(1)
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = {
            downloading.countDown()
            assertTrue(letDownloadGo.await(20, java.util.concurrent.TimeUnit.SECONDS))
            DownloadResponse(200, owTle)
        }
        now += 60_000L
        val refreshing = kotlin.concurrent.thread { aggregatedRepo().refresh(respectPermanentBackoff = false) }
        assertTrue(downloading.await(10, java.util.concurrent.TimeUnit.SECONDS))
        // the refresh holds its lock across the download; showing a catalogue already built must not wait for it
        val publishing = kotlin.concurrent.thread {
            vm.applyLoadedCatalogue(catalogue, version, null, vm.state.value.selectedCatnum)
        }
        publishing.join(5_000)
        val waited = publishing.isAlive
        letDownloadGo.countDown()
        refreshing.join(20_000)
        publishing.join(10_000)
        assertTrue("publication did not wait for the download", !waited)
    }
}
