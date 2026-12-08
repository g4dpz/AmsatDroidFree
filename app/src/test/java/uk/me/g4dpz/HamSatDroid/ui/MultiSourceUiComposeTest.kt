// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.me.g4dpz.HamSatDroid.data.AggregatedKepsStore
import uk.me.g4dpz.HamSatDroid.data.DefaultProviders
import uk.me.g4dpz.HamSatDroid.data.FileStore
import uk.me.g4dpz.HamSatDroid.data.KepsAutoParser
import uk.me.g4dpz.HamSatDroid.data.KepsFormat
import uk.me.g4dpz.HamSatDroid.data.ProviderCache
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.CatalogueAggregator
import uk.me.g4dpz.HamSatDroid.domain.OrbitalElementValidator
import uk.me.g4dpz.HamSatDroid.domain.ProviderSnapshot
import uk.me.g4dpz.HamSatDroid.domain.ValidationOutcome
import uk.me.g4dpz.HamSatDroid.location.LocationFetcher
import uk.me.g4dpz.HamSatDroid.testsupport.MemoryStore
import uk.me.g4dpz.HamSatDroid.testsupport.TestHamSatDroidApp
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestHamSatDroidApp::class)
class MultiSourceUiComposeTest {

    @get:Rule
    val compose = createComposeRule()

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    @Test
    fun settingsScreenAllowsMultiSourceConfigPriorityAndOpeningDiagnostics() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsRepository(MemoryStore())
        var openedDiagnostics = false

        compose.setContent {
            SettingsScreen(
                settings = settings,
                locationFetcher = LocationFetcher(context),
                hasLightSensor = false,
                onLeadTimeChanged = {},
                onChooseSatellites = {},
                onOpenDiagnostics = { openedDiagnostics = true },
                onBack = {},
            )
        }
        compose.waitForIdle()

        // Both OscarWatch and AMSAT.org JSON GP are shown
        compose.onNodeWithText("OscarWatch (tle.oscarwatch.org)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("AMSAT.org JSON GP").performScrollTo().assertIsDisplayed()

        // First two toggleables in the Orbital Elements section are the two provider checkboxes
        val checkboxes = compose.onAllNodes(isToggleable())
        checkboxes[0].assertIsOn() // OscarWatch
        checkboxes[1].assertIsOn() // AMSAT.org JSON GP

        // Unchecking AMSAT succeeds
        checkboxes[1].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(ProviderIds.OSCARWATCH), settings.enabledProviders.value)
        checkboxes[1].assertIsOff()

        // Switching strategy to PROVIDER_PRIORITY reveals priority controls
        settings.aggregationStrategy.value = AggregationStrategy.PROVIDER_PRIORITY
        compose.waitForIdle()
        compose.onNodeWithText("Provider priority order").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1. OscarWatch (tle.oscarwatch.org)").performScrollTo().assertIsDisplayed()

        // Diagnostics button triggers navigation callback (click before snackbar overlays bottom)
        compose.onNodeWithText("Orbital data diagnostics").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(openedDiagnostics)

        // Attempting to uncheck the last remaining provider (OscarWatch) is refused
        checkboxes[0].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(ProviderIds.OSCARWATCH), settings.enabledProviders.value)
        checkboxes[0].assertIsOn()
    }

    @Test
    fun diagnosticsScreenShowsProviderStatsCatalogueSummaryAndSatelliteSearch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsRepository(MemoryStore())
        val nowMillis = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

        val owElements = KepsAutoParser.parse(resource("oscarwatch_tle_sample.txt")).elements
            .filter { OrbitalElementValidator.validate(it, nowMillis) is ValidationOutcome.Valid }
        val amsatElements = KepsAutoParser.parse(resource("amsat_gp_sample.json")).elements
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

        val files = FileStore(context.filesDir)
        files.writeTextAtomic(
            AggregatedKepsStore.providerFileName(ProviderIds.OSCARWATCH),
            AggregatedKepsStore.encodeProviderCache(
                ProviderCache(
                    providerId = ProviderIds.OSCARWATCH,
                    endpoint = DefaultProviders.DEFAULT_OSCARWATCH_URL,
                    detectedFormat = KepsFormat.TLE_TEXT,
                    elements = owElements,
                    rejectedCount = 3,
                    fetchedAtMillis = nowMillis,
                    lastAttemptMillis = nowMillis,
                    lastStatus = ProviderStatus.OK,
                )
            ),
        )
        files.writeTextAtomic(
            AggregatedKepsStore.providerFileName(ProviderIds.AMSAT_GP),
            AggregatedKepsStore.encodeProviderCache(
                ProviderCache(
                    providerId = ProviderIds.AMSAT_GP,
                    endpoint = DefaultProviders.DEFAULT_AMSAT_GP_URL,
                    detectedFormat = KepsFormat.OMM_JSON,
                    elements = amsatElements,
                    rejectedCount = 2,
                    fetchedAtMillis = nowMillis,
                    lastAttemptMillis = nowMillis,
                    lastStatus = ProviderStatus.OK,
                )
            ),
        )
        files.writeTextAtomic(
            AggregatedKepsStore.AGGREGATE_FILE,
            AggregatedKepsStore.encodeAggregate(catalogue),
        )

        compose.setContent {
            DiagnosticsScreen(
                settings = settings,
                onBack = {},
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            )
        }
        compose.waitForIdle()

        val list = compose.onNode(hasScrollToNodeAction())
        compose.onNodeWithText("OscarWatch (tle.oscarwatch.org)").assertIsDisplayed()
        list.performScrollToNode(hasText("AMSAT.org JSON GP"))
        compose.onNodeWithText("AMSAT.org JSON GP").assertIsDisplayed()

        list.performScrollToNode(hasText("Total unique: 12 · Common to all enabled: 5"))
        compose.onNodeWithText("Total unique: 12 · Common to all enabled: 5").assertIsDisplayed()

        // Search by 6-digit NORAD ID (SO-131 = 101101)
        list.performScrollToNode(hasText("Search by name or NORAD ID"))
        compose.onNodeWithText("Search by name or NORAD ID").performTextInput("101101")
        compose.waitForIdle()
        list.performScrollToNode(hasText("NORAD 101101"))
        compose.onNodeWithText("NORAD 101101").assertIsDisplayed()
    }
}
