// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uk.me.g4dpz.HamSatDroid.data.AggregatedKepsRepository
import uk.me.g4dpz.HamSatDroid.data.DefaultProviders
import uk.me.g4dpz.HamSatDroid.data.DownloadResponse
import uk.me.g4dpz.HamSatDroid.data.FileStore
import uk.me.g4dpz.HamSatDroid.data.HttpOrbitalDataProvider
import uk.me.g4dpz.HamSatDroid.data.KepsDownloader
import uk.me.g4dpz.HamSatDroid.data.KepsRepository
import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.KepsUpdateInterval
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
    private val now = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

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

        assertEquals(12, state.satellites.size)
        assertEquals(101101, state.selectedCatnum)
        assertEquals("SO-131", state.selectedSatellite!!.name)
        assertEquals(ProviderIds.OSCARWATCH, state.selectedSatellite!!.providerId)
        assertEquals("AGGREGATED", state.keps!!.source)
        assertFalse(state.keps.isBundled)
        assertEquals(listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP), state.keps.enabledProviders)

        val event = withTimeout(1000) { vm.events.first() } as UiEvent.AggregatedKepsUpdated
        assertEquals(12, event.totalCount)
        assertEquals(5, event.commonCount)
        assertFalse(event.anyProviderFailed)
    }

    @Test
    fun disablingProviderInSettingsImmediatelyReaggregatesFromCache() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }

        val vm = viewModel()
        assertEquals(12, vm.state.value.satellites.size)

        // Remove network handlers so any accidental network call would fail
        handlers.clear()
        settings.enabledProviders.value = listOf(ProviderIds.OSCARWATCH)
        assertEquals(11, vm.state.value.satellites.size)
        assertEquals(listOf(ProviderIds.OSCARWATCH), vm.state.value.keps!!.enabledProviders)

        // Re-enable AMSAT -> cached AMSAT satellites reappear immediately without network
        settings.enabledProviders.value = listOf(ProviderIds.OSCARWATCH, ProviderIds.AMSAT_GP)
        assertEquals(12, vm.state.value.satellites.size)
    }

    @Test
    fun partialFailureReportsPartialSuccessAndTotalFailureRetainsCatalogue() = runTest {
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(500, "Server error") }

        val vm = viewModel()
        val partial = withTimeout(1000) { vm.events.first() } as UiEvent.AggregatedKepsUpdated
        assertTrue(partial.anyProviderFailed)
        assertEquals(11, partial.totalCount)

        // Now both fail on a manual refresh -> KepsFailed emitted, 11 satellites preserved
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(503, "Unavailable") }
        vm.refreshAllKeps(userRequested = true)
        val failed = withTimeout(1000) { vm.events.first() } as UiEvent.KepsFailed
        assertTrue(failed.reason.isNotBlank())
        assertEquals(11, vm.state.value.satellites.size)
    }

    @Test
    fun offlineStartupLoadsPersistedAggregateAndManualModePreservesLegacyCacheOnUpgrade() = runTest {
        // Pre-populate legacy single-source file as on an upgraded v2.5.0 install
        val legacyDownloader = FakeDownloader().apply { next = { DownloadResponse(200, amsatJson) } }
        KepsRepository(files(), legacyDownloader, { bundledTle }, { now })
            .refresh(KepsSource.AMATEUR_CELESTRAK)
        settings.kepsUpdateInterval.value = KepsUpdateInterval.MANUAL

        // No keps_aggregate.json yet and MANUAL mode -> keeps legacy 6 active satellites without downloading
        val upgraded = viewModel(legacyDownloader)
        assertEquals(6, upgraded.state.value.satellites.size)
        assertFalse(upgraded.state.value.keps!!.isBundled)

        // Manual refresh populates aggregate catalogue
        handlers[DefaultProviders.DEFAULT_OSCARWATCH_URL] = { DownloadResponse(200, owTle) }
        handlers[DefaultProviders.DEFAULT_AMSAT_GP_URL] = { DownloadResponse(200, amsatJson) }
        upgraded.refreshAllKeps(userRequested = true)
        assertEquals(12, upgraded.state.value.satellites.size)

        // Subsequent completely offline launch loads directly from keps_aggregate.json
        handlers.clear()
        val offline = viewModel()
        assertEquals(12, offline.state.value.satellites.size)
        assertEquals("AGGREGATED", offline.state.value.keps!!.source)
    }
}
