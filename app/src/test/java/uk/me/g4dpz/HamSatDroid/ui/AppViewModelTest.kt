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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uk.me.g4dpz.HamSatDroid.data.DownloadResponse
import uk.me.g4dpz.HamSatDroid.data.FileStore
import uk.me.g4dpz.HamSatDroid.data.KepsRepository
import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.PassStore
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.data.StoredPasses
import uk.me.g4dpz.HamSatDroid.domain.CalcResult
import uk.me.g4dpz.HamSatDroid.domain.PassCalculator
import uk.me.g4dpz.HamSatDroid.domain.PassHeader
import uk.me.g4dpz.HamSatDroid.testsupport.FakeDownloader
import uk.me.g4dpz.HamSatDroid.testsupport.MemoryStore
import uk.me.g4dpz.satellite.SatPassTime
import uk.me.g4dpz.satellite.TLE
import java.io.File
import java.time.Instant
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()
    private val downloader = FakeDownloader()
    private val memory = MemoryStore()
    private val settings = SettingsRepository(memory)

    // 2010-01-29 00:00 UTC, close to the epochs of the bundled keps, so passes are found
    private val now = 1264723200000L

    // 2026-11-05 00:00 UTC, matching the epochs of celestrak_amateur_sample.json
    private val downloadNow = Instant.parse("2026-11-05T00:00:00Z").toEpochMilli()

    private val bundledTle get() = File("src/main/res/raw/nasabare.txt").readText()
    private val celestrakJson get() =
        javaClass.classLoader!!.getResourceAsStream("celestrak_amateur_sample.json")!!.bufferedReader().use { it.readText() }

    private fun activeBundledCount(atMillis: Long): Int =
        uk.me.g4dpz.HamSatDroid.data.TleTextParser.parse(bundledTle).elements.count {
            uk.me.g4dpz.HamSatDroid.domain.OrbitalElementValidator.validate(it, atMillis) is
                uk.me.g4dpz.HamSatDroid.domain.ValidationOutcome.Valid
        }

    private fun files() = FileStore(File(tmp.root, "data"))
    private fun keps(clock: () -> Long = { now }) =
        KepsRepository(files(), downloader, { bundledTle }, clock, { settings.kepsSource.value })
    private fun passStore() = PassStore(files())

    private fun viewModel(calculator: PassCalculator = PassCalculator(), clock: () -> Long = { now }) =
        AppViewModel(keps(clock), passStore(), settings, calculator, clock, dispatcher, ioDispatcher = dispatcher)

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

    // ---- loading ----

    @Test
    fun loadsTheBundledSatellitesWhenTheDownloadFails() {
        val vm = viewModel() // the downloader fails: no response scripted
        val s = vm.state.value
        assertFalse(s.loading)
        assertEquals(60, s.satellites.size)
        assertTrue(s.keps!!.isBundled)
        assertEquals(25544, s.selectedCatnum) // nothing stored: the ISS
    }

    @Test
    fun withNothingStoredAndNoIssTheFirstSatelliteIsSelected() {
        val noIss = bundledTle.lines().chunked(3).filterNot { it.getOrNull(1)?.startsWith("1 25544") == true }.flatten().joinToString("\n")
        val vm = AppViewModel(
            KepsRepository(files(), downloader, { noIss }, { now }, { settings.kepsSource.value }),
            passStore(), settings, PassCalculator(), { now }, dispatcher, ioDispatcher = dispatcher,
        )
        assertEquals(vm.state.value.satellites.first().catnum, vm.state.value.selectedCatnum)
    }
    @Test
    fun startsFromTheBundledKepsThenDownloadsOnceAndKeepsTheSelection() = runTest {
        // SO-50 is in both the bundled list and the download, but is not first in either, so keeping the selection
        // is not the same as falling back to the first satellite.
        settings.selectedCatnum.value = 27607
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow })

        val s = vm.state.value
        assertEquals(8, s.satellites.size)
        assertEquals(27607, s.selectedCatnum)
        assertEquals("SAUDISAT 1C (SO-50)", s.selectedSatellite!!.name)
        assertEquals("AMATEUR_CELESTRAK", s.keps!!.source)
        assertFalse(s.keps.isBundled)
        assertTrue(s.satellites.any { it.catnum == 101098 })
        assertEquals(1, downloader.requested.size)
        assertEquals(KepsSource.DEFAULT.url, downloader.requested.single())
        assertEquals(UiEvent.KepsUpdated(8), withTimeout(1000) { vm.events.first() })
    }

    @Test
    fun theFirstRunDownloadRespectsTheAutomaticRefreshSetting() {
        settings.autoKepsRefresh.value = false
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow })
        assertTrue(vm.state.value.keps!!.isBundled)
        assertTrue("no download may be attempted with automatic refresh off", downloader.requested.isEmpty())

        settings.autoKepsRefresh.value = true
        val vm2 = viewModel(clock = { downloadNow })
        assertFalse(vm2.state.value.keps!!.isBundled)
        assertEquals(1, downloader.requested.size)
    }

    @Test
    fun aSelectionThatIsNoLongerInTheListFallsBackToTheFirstSatellite() {
        settings.selectedCatnum.value = 999999
        val vm = viewModel()
        assertEquals(vm.state.value.satellites.first().catnum, vm.state.value.selectedCatnum)
    }

    // ---- selections ----

    @Test
    fun selectingASatelliteIsRememberedInSettings() {
        val vm = viewModel()
        vm.selectSatellite(25509)
        assertEquals(25509, vm.state.value.selectedCatnum)
        assertEquals(25509, settings.selectedCatnum.value)
        vm.selectSatellite(123456789) // not in the list: ignored
        assertEquals(25509, vm.state.value.selectedCatnum)
    }

    @Test
    fun hoursAheadAndStartTimeAreKept() {
        val vm = viewModel()
        assertEquals(0, vm.state.value.hoursAhead)
        vm.setHoursAhead(12)
        assertEquals(12, vm.state.value.hoursAhead)
        assertEquals(12, settings.calcHoursAhead.value)
        try {
            vm.setHoursAhead(7)
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // fine
        }
        val t = Instant.ofEpochMilli(now + 3600_000)
        vm.setStartTime(t)
        assertEquals(t, vm.state.value.startTime)
        vm.setStartTime(null)
        assertNull(vm.state.value.startTime)
    }

    // ---- calculating ----

    @Test
    fun calculatesPassesAndSavesThem() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()

        val s = vm.state.value
        assertFalse(s.calculating)
        assertEquals("one finished calculation is counted", 1, s.calculationsDone)
        assertTrue("expected several passes, got ${s.passes.size}", s.passes.size >= 3)
        assertEquals(s.passes.sortedBy { it.start }, s.passes)
        assertTrue(s.passes.all { it.catnum == 7530 && it.satName == "AO-07" })
        val header = s.header as PassHeader.Predictions
        assertEquals("AO-07", header.satName)
        assertEquals(51.5, header.latitude, 0.0)
        assertEquals(-0.1, header.longitude, 0.0)
        assertEquals("IO91wm", header.locator)
        assertEquals(24, header.hoursAhead)
        assertEquals(Instant.ofEpochMilli(now), header.startTime)

        val saved = passStore().load()!!
        assertEquals(7530, saved.catnum)
        assertEquals(24, saved.hoursAhead)
        assertEquals(s.passes.size, saved.passes.size)
    }

    @Test
    fun theChosenStartTimeIsUsed() {
        var usedStart: Date? = null
        val spy = object : PassCalculator() {
            override fun calculate(tle: TLE, latitude: Double, longitude: Double, start: Date, hoursAhead: Int): CalcResult {
                usedStart = start
                return CalcResult.NoPasses
            }
        }
        val vm = viewModel(spy)
        val chosen = Instant.ofEpochMilli(now + 5 * 3600_000)
        vm.setStartTime(chosen)
        vm.calculate()
        assertEquals(Date.from(chosen), usedStart)
        vm.setStartTime(null)
        vm.calculate()
        assertEquals(Date(now), usedStart) // "now" comes from the injected clock
    }

    @Test
    fun aSatelliteThatNeverRisesGivesTheUnknownSatelliteHeader() {
        val vm = viewModel()
        settings.homeLat.value = "85"
        settings.homeLon.value = "0"
        vm.selectSatellite(25509) // SO-33, inclination 31 degrees
        vm.calculate()
        assertEquals(PassHeader.UnknownSatellite, vm.state.value.header)
        assertTrue(vm.state.value.passes.isEmpty())
    }

    @Test
    fun anInvalidHomeLocationIsReportedWithoutCalculating() {
        var called = false
        val spy = object : PassCalculator() {
            override fun calculate(tle: TLE, latitude: Double, longitude: Double, start: Date, hoursAhead: Int): CalcResult {
                called = true
                return CalcResult.NoPasses
            }
        }
        val vm = viewModel(spy)
        settings.homeLat.value = "not a number"
        vm.calculate()
        assertEquals(PassHeader.InvalidLocation, vm.state.value.header)
        assertFalse(called)
        assertNull(vm.newGroundStation())
    }

    @Test
    fun anUnsetHomeLocationIsReportedWithoutCalculating() {
        var called = false
        val spy = object : PassCalculator() {
            override fun calculate(tle: TLE, latitude: Double, longitude: Double, start: Date, hoursAhead: Int): CalcResult {
                called = true
                return CalcResult.NoPasses
            }
        }
        val vm = viewModel(spy)
        settings.homeLat.value = "0"
        settings.homeLon.value = "0"
        vm.calculate()
        assertEquals(PassHeader.LocationNotSet, vm.state.value.header)
        assertFalse(called)
    }

    @Test
    fun unsettingTheLocationClearsPassesFromBefore() {
        val vm = viewModel()
        vm.calculate()
        assertTrue(vm.state.value.passes.isNotEmpty())
        settings.homeLat.value = "0"
        settings.homeLon.value = "0"
        vm.calculate()
        assertEquals(PassHeader.LocationNotSet, vm.state.value.header)
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(vm.state.value.selectedPassId)
    }

    @Test
    fun passesFromBeforeDoNotComeBackAfterARestartWhenTheLocationWasUnset() {
        val first = viewModel()
        first.calculate()
        assertTrue(first.state.value.passes.isNotEmpty())
        settings.homeLat.value = "0"
        settings.homeLon.value = "0"
        first.calculate()
        val restarted = viewModel()
        assertTrue(restarted.state.value.passes.isEmpty())
    }

    @Test
    fun unsettingTheLocationWhileACalculationIsRunningDiscardsItsResult() {
        lateinit var vm: AppViewModel
        val real = PassCalculator()
        var unsetOnce = true
        val spy = object : PassCalculator() {
            override fun calculate(tle: TLE, latitude: Double, longitude: Double, start: Date, hoursAhead: Int): CalcResult {
                if (unsetOnce) { // the user clears the location while this calculation is still running
                    unsetOnce = false
                    settings.homeLat.value = "0"
                    settings.homeLon.value = "0"
                    vm.calculate()
                }
                return real.calculate(tle, latitude, longitude, start, hoursAhead)
            }
        }
        vm = viewModel(spy)
        vm.calculate()
        assertEquals(PassHeader.LocationNotSet, vm.state.value.header)
        assertTrue(vm.state.value.passes.isEmpty())
        assertFalse(vm.state.value.calculating)
    }

    @Test
    fun aCommaDecimalLocationFromAnOldVersionStillWorks() {
        settings.homeLat.value = "51,5"
        settings.homeLon.value = "-0,1"
        val vm = viewModel()
        vm.calculate()
        assertEquals(51.5, (vm.state.value.header as PassHeader.Predictions).latitude, 0.0)
        assertEquals(51.5, vm.newGroundStation()!!.latitude, 0.0)
    }

    @Test
    fun everyCalculationOutcomeBecomesAHeader() {
        val cases = listOf(
            CalcResult.NoPasses to PassHeader.NoPasses("AO-07", 51.5, -0.1, "IO91wm", 24),
            CalcResult.BadElements to PassHeader.BadElements,
            CalcResult.UnknownSatellite to PassHeader.UnknownSatellite,
            CalcResult.Stationary(uk.me.g4dpz.HamSatDroid.domain.SatelliteMotion.FixedPosition(145.0, 22.0)) to
                PassHeader.Stationary("AO-07", uk.me.g4dpz.HamSatDroid.domain.SatelliteMotion.FixedPosition(145.0, 22.0)),
            CalcResult.Error("boom") to PassHeader.Error("boom"),
        )
        for ((result, expected) in cases) {
            val fake = object : PassCalculator() {
                override fun calculate(tle: TLE, latitude: Double, longitude: Double, start: Date, hoursAhead: Int) = result
            }
            val vm = viewModel(fake)
            vm.selectSatellite(7530)
            vm.calculate()
            assertEquals(expected, vm.state.value.header)
            assertTrue(vm.state.value.passes.isEmpty())
            assertFalse(vm.state.value.calculating)
        }
    }

    @Test
    fun selectingAPassAndClearingIt() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()
        val pass = vm.state.value.passes[1]
        vm.selectPass(pass.id)
        assertEquals(pass, vm.state.value.selectedPass)
        vm.selectPass(null)
        assertNull(vm.state.value.selectedPass)
        vm.selectPass("no such pass")
        assertNull(vm.state.value.selectedPass)
    }

    @Test
    fun choosingAnotherSatelliteClearsThePassSelectedForTheFirst() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()
        vm.selectPass(vm.state.value.passes.first().id)
        vm.selectSatellite(25509)
        assertNull(vm.state.value.selectedPassId) // the sky view would otherwise still show AO-7
        assertEquals(25509, vm.state.value.selectedCatnum)
    }

    @Test
    fun choosingTheSameSatelliteAgainKeepsTheSelectedPass() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()
        val id = vm.state.value.passes.first().id
        vm.selectPass(id)
        vm.selectSatellite(7530)
        assertEquals(id, vm.state.value.selectedPassId)
    }

    @Test
    fun aNewCalculationClearsTheSelectedPass() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()
        vm.selectPass(vm.state.value.passes.first().id)
        vm.calculate()
        assertNull(vm.state.value.selectedPassId)
    }

    // ---- the minimum elevation filter ----

    @Test
    fun theMinimumElevationIsTheOverviewsSavedValue() {
        val vm = viewModel()
        assertEquals(0, vm.minElevation.value)
        vm.setMinElevation(20)
        assertEquals(20, settings.overviewMinElevation.value) // the same setting the All satellites screen reads
        assertEquals(20, vm.minElevation.value)
        settings.overviewMinElevation.value = 10 // a change made on the overview screen
        assertEquals(10, vm.minElevation.value)
    }

    @Test
    fun aMinimumThatIsNotOneOfTheChoicesIsRejected() {
        val vm = viewModel()
        try {
            vm.setMinElevation(15)
            org.junit.Assert.fail("15 is not one of 0, 10, 20 or 30")
        } catch (e: IllegalArgumentException) {
            assertEquals(0, vm.minElevation.value)
        }
    }

    @Test
    fun changingTheMinimumForAFixedRangeDoesNotCalculateAgain() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()
        val before = vm.state.value.passes
        vm.setMinElevation(20)
        assertEquals(before, vm.state.value.passes) // all passes stay in the state; the screen filters what it shows
        assertEquals(PassHeader.Predictions::class, vm.state.value.header!!::class)
    }

    @Test
    fun nextPassOnlyWithAMinimumFindsThePassThatReachesIt() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(24)
        vm.calculate()
        val all = vm.state.value.passes
        val minimum = kotlin.math.ceil(all.first().maxElevationDeg + 0.5).toInt().let { m -> listOf(10, 20, 30).first { it >= m } }
        val reaching = all.firstOrNull { it.maxElevationDeg >= minimum } ?: return // no such pass in this window: nothing to check
        vm.setHoursAhead(0)
        vm.calculate()
        vm.setMinElevation(minimum) // recalculates, because a next-pass result is already on screen
        val shown = vm.state.value.passes
        assertEquals(1, shown.size)
        assertTrue(shown.single().maxElevationDeg >= minimum)
        assertTrue(kotlin.math.abs(shown.single().start.epochSecond - reaching.start.epochSecond) <= 30)
    }

    @Test
    fun aChangeMadeOnTheOverviewScreenRecalculatesNextPassOnly() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(0)
        vm.calculate()
        val before = vm.state.value.header
        settings.overviewMinElevation.value = 20 // as the All satellites screen would write it
        val after = vm.state.value
        val header = after.header
        assertTrue("the result must have been calculated again, got $header (was $before)", header !== before)
        if (header is PassHeader.Predictions) assertTrue(after.passes.all { it.maxElevationDeg >= 20 })
    }

    @Test
    fun nextPassOnlyWithAMinimumNoPassReachesSaysSo() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(0)
        settings.overviewMinElevation.value = 30
        vm.calculate()
        val s = vm.state.value
        // AO-7 from London has no pass of 30 degrees or more in 24 hours on this date, or it has: both are valid, but a
        // result must be one or the other and must never be a pass below the minimum
        val header = s.header
        if (header is PassHeader.NoPassReaches) {
            assertEquals(30, header.minElevationDeg)
            assertEquals(24, header.searchedHours) // AppViewModel.NO_PASS_SEARCH_HOURS
            assertTrue(s.passes.isEmpty())
        } else {
            assertTrue(s.passes.all { it.maxElevationDeg >= 30 })
        }
    }

    @Test
    fun changingTheMinimumForNextPassOnlyKeepsTheSelectedPass() {
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setHoursAhead(0)
        vm.calculate()
        val pass = vm.state.value.passes.single()
        vm.selectPass(pass.id)
        vm.setMinElevation(10)
        // the recalculation keeps a selected pass (or the calculated pass that is the same one), so the sky view has one
        assertTrue(vm.state.value.selectedPass != null)
        assertEquals(7530, vm.state.value.selectedCatnum)
    }

    // ---- restoring the previous session ----

    @Test
    fun restoresThePassesOfThePreviousSession() {
        val old = listOf(
            SatPassTime(Date(now), Date(now + 600_000), Date(now + 300_000), "north", 10, 200, 40.0),
            SatPassTime(Date(now + 6000_000), Date(now + 6600_000), Date(now + 6300_000), "none", 20, 190, 12.5),
        )
        passStore().save(StoredPasses(7530, "AO-07", now - 60_000, 12, old))
        settings.calcHoursAhead.value = 6 // the control follows the setting, not the range of the old list
        val vm = viewModel()
        val s = vm.state.value
        assertEquals(2, s.passes.size)
        assertEquals(6, s.hoursAhead)
        assertEquals(PassHeader.Restored("AO-07", Instant.ofEpochMilli(now - 60_000)), s.header)
        assertEquals(40.0, s.passes[0].maxElevationDeg, 0.0)
    }

    @Test
    fun passesStoredForTheDefaultLocationAreNotRestoredAndAreDeleted() {
        // Up to 2.0.2 Calculate pass saved passes for 0, 0; an upgrade that never set a location still has them.
        val old = listOf(SatPassTime(Date(now), Date(now + 600_000), Date(now + 300_000), "north", 10, 200, 40.0))
        passStore().save(StoredPasses(7530, "AO-07", now - 60_000, 12, old))
        settings.homeLat.value = "0"
        settings.homeLon.value = "0"
        val vm = viewModel()
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(vm.state.value.header)
        assertNull(passStore().load())
        // Setting a location afterwards does not bring them back.
        settings.homeLat.value = "51.5"
        settings.homeLon.value = "-0.1"
        assertTrue(viewModel().state.value.passes.isEmpty())
    }

    @Test
    fun passesStoredWithANonNumericLocationAreNotRestoredAndAreDeleted() {
        val old = listOf(SatPassTime(Date(now), Date(now + 600_000), Date(now + 300_000), "north", 10, 200, 40.0))
        passStore().save(StoredPasses(7530, "AO-07", now - 60_000, 12, old))
        settings.homeLat.value = "not a number"
        val vm = viewModel()
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(vm.state.value.header)
        assertNull(passStore().load())
    }

    @Test
    fun passesThatEndedWhileTheAppWasClosedAreNotRestored() {
        val old = listOf(
            SatPassTime(Date(now - 1_800_000), Date(now - 600_000), Date(now - 1_200_000), "north", 10, 200, 40.0), // over
            SatPassTime(Date(now - 300_000), Date(now + 300_000), Date(now), "none", 20, 190, 25.0), // in progress
            SatPassTime(Date(now + 6000_000), Date(now + 6600_000), Date(now + 6300_000), "none", 20, 190, 12.5),
        )
        passStore().save(StoredPasses(7530, "AO-07", now - 2_400_000, 12, old))
        val s = viewModel().state.value
        assertEquals(listOf(25.0, 12.5), s.passes.map { it.maxElevationDeg })
        assertEquals(PassHeader.Restored("AO-07", Instant.ofEpochMilli(now - 2_400_000)), s.header)
    }

    @Test
    fun aStoredListWhosePassesHaveAllEndedShowsNothing() {
        val old = listOf(SatPassTime(Date(now - 1_800_000), Date(now - 600_000), Date(now - 1_200_000), "north", 10, 200, 40.0))
        passStore().save(StoredPasses(7530, "AO-07", now - 2_400_000, 12, old))
        val s = viewModel().state.value
        assertTrue(s.passes.isEmpty())
        assertNull(s.header)
    }

    @Test
    fun anEmptyStoredListShowsNoHeader() {
        passStore().save(StoredPasses(7530, "AO-07", now, 0, emptyList()))
        val vm = viewModel()
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(vm.state.value.header)
    }

    // ---- keps ----

    @Test
    fun aManualDownloadRemembersTheSourceAndReportsFailure() = runTest {
        val vm = viewModel() // initial automatic download fails silently
        downloader.next = { DownloadResponse(403, "GP data has not updated") }
        vm.refreshKeps(KepsSource.AMATEUR_AMSAT)
        assertEquals(KepsSource.AMATEUR_AMSAT, settings.kepsSource.value)
        assertEquals(UiEvent.KepsFailed("HTTP 403"), withTimeout(1000) { vm.events.first() })
        assertFalse(vm.state.value.downloadingKeps)
        assertTrue(vm.state.value.keps!!.isBundled) // old data kept
        assertNotNull(vm.state.value.keps!!.lastFailure)
    }

    @Test
    fun aSecondManualDownloadInsideTwoHoursIsReportedAsTooSoon() = runTest {
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow })
        assertEquals(UiEvent.KepsUpdated(8), withTimeout(1000) { vm.events.first() })
        vm.refreshKeps(KepsSource.AMATEUR_CELESTRAK)
        val event = withTimeout(1000) { vm.events.first() } as UiEvent.KepsTooSoon
        assertEquals(downloadNow, event.lastSuccessMillis)
        assertEquals(downloadNow + 2 * 3600_000, event.nextAllowedAtMillis)
        assertEquals(1, downloader.requested.size)
    }

    /** Fresh 2026-11-04 TLE text (3 satellites) matching [downloadNow]. */
    private val freshAmsatTle = """
        AO-07
        1 07530U 74089B   26308.33037904 -.00000031  00000-0  93505-4 0  9990
        2 07530 101.9852 357.3590 0012341 158.1588 214.0209 12.53700974382348
        ISS
        1 25544U 98067A   26308.22910186  .00008710  00000-0  16156-3 0  9994
        2 25544  51.6296 158.7492 0007309 107.1355 253.0434 15.49783396598736
        QO-100
        1 43700U 18090A   26308.96903829  .00000160  00000-0  00000-0 0  9990
        2 43700   0.0165  45.4473 0002139 260.4289 144.5548  1.00275961 29419
    """.trimIndent()

    @Test
    fun choosingAnotherSourceAndGoingBackKeepsBothListsAndNeedsNoSecondDownload() = runTest {
        // The tester's report: amateur downloaded, then another set, then back to amateur inside the two hours. The
        // amateur list used to be gone and could not be downloaded again, so it was out of reach for two hours.
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow }) // the first automatic download: Celestrak amateur
        assertEquals(8, vm.state.value.satellites.size)
        assertEquals(UiEvent.KepsUpdated(8), withTimeout(1000) { vm.events.first() })

        downloader.next = { DownloadResponse(200, freshAmsatTle) }
        vm.refreshKeps(KepsSource.AMATEUR_AMSAT)
        assertEquals(3, vm.state.value.satellites.size)
        assertEquals("AMATEUR_AMSAT", vm.state.value.keps!!.source)
        assertEquals(UiEvent.KepsUpdated(3), withTimeout(1000) { vm.events.first() })

        vm.refreshKeps(KepsSource.AMATEUR_CELESTRAK) // inside its two hours
        assertEquals(8, vm.state.value.satellites.size)
        assertEquals("AMATEUR_CELESTRAK", vm.state.value.keps!!.source)
        assertEquals(KepsSource.AMATEUR_CELESTRAK, settings.kepsSource.value)
        val event = withTimeout(1000) { vm.events.first() } as UiEvent.KepsTooSoon
        assertEquals(KepsSource.AMATEUR_CELESTRAK, event.source)
        assertEquals(downloadNow, event.lastSuccessMillis)
        assertEquals(2, downloader.requested.size) // no third request

        vm.refreshKeps(KepsSource.AMATEUR_AMSAT) // and forward again, also with no request
        assertEquals(3, vm.state.value.satellites.size)
        assertEquals(2, downloader.requested.size)
    }

    @Test
    fun changingTheSourceInSettingsShowsItsStoredCopyWithoutAnyDownload() = runTest {
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow })
        downloader.next = { DownloadResponse(200, freshAmsatTle) }
        vm.refreshKeps(KepsSource.AMATEUR_AMSAT)
        assertEquals(3, vm.state.value.satellites.size)
        assertEquals(2, downloader.requested.size)

        // What the Settings screen does: it only stores the choice
        settings.kepsSource.value = KepsSource.AMATEUR_CELESTRAK
        assertEquals(8, vm.state.value.satellites.size)
        assertEquals("AMATEUR_CELESTRAK", vm.state.value.keps!!.source)

        settings.kepsSource.value = KepsSource.AMATEUR_AMSAT
        assertEquals(3, vm.state.value.satellites.size)
        assertEquals(2, downloader.requested.size) // no request at all
    }

    @Test
    fun theChosenSourcesStoredCopyIsShownBeforeTheDownloadFinishes() = runTest {
        var now = downloadNow
        val repo = KepsRepository(files(), downloader, { bundledTle }, { now }, { settings.kepsSource.value })
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = AppViewModel(repo, passStore(), settings, PassCalculator(), { now }, dispatcher, ioDispatcher = dispatcher)
        downloader.next = { DownloadResponse(200, freshAmsatTle) }
        vm.refreshKeps(KepsSource.AMATEUR_AMSAT)
        assertEquals("AMATEUR_AMSAT", vm.state.value.keps!!.source)

        // Three hours on, the amateur set may be downloaded again; the download is slow, or never comes
        now += 3 * 3600_000
        var shownWhileDownloading: String? = null
        downloader.next = {
            shownWhileDownloading = vm.state.value.keps!!.source // the app is waiting for the network here
            throw java.io.IOException("offline")
        }
        vm.refreshKeps(KepsSource.AMATEUR_CELESTRAK)

        assertEquals("the stored copy was not shown while waiting", "AMATEUR_CELESTRAK", shownWhileDownloading)
        assertEquals("AMATEUR_CELESTRAK", vm.state.value.keps!!.source) // and it stays after the failure
        assertEquals(8, vm.state.value.satellites.size)
    }

    @Test
    fun aFailedDownloadOfAnotherSourceLeavesTheCurrentListShowing() = runTest {
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow })
        assertEquals(8, vm.state.value.satellites.size)

        downloader.next = { DownloadResponse(403, "refused") }
        vm.refreshKeps(KepsSource.WEATHER_CELESTRAK) // never downloaded, and this time it fails
        assertEquals(8, vm.state.value.satellites.size) // still the amateur list, not the bundled one
        assertEquals("AMATEUR_CELESTRAK", vm.state.value.keps!!.source)
    }

    @Test
    fun theSelectedSatelliteSurvivesSwitchingToASourceThatHasIt() = runTest {
        settings.selectedCatnum.value = 27607 // SO-50 is in the amateur download and in the AMSAT list
        downloader.next = { DownloadResponse(200, celestrakJson) }
        val vm = viewModel(clock = { downloadNow })
        assertEquals(27607, vm.state.value.selectedCatnum)
        downloader.next = { DownloadResponse(200, bundledTle) }
        vm.refreshKeps(KepsSource.AMATEUR_AMSAT)
        assertEquals(27607, vm.state.value.selectedCatnum)
        vm.refreshKeps(KepsSource.AMATEUR_CELESTRAK)
        assertEquals(27607, vm.state.value.selectedCatnum)
    }

    @Test
    fun theAutomaticDownloadStaysQuietWhenItFails() = runTest {
        val vm = viewModel() // fails
        vm.refreshKeps(KepsSource.AMATEUR_CELESTRAK, userRequested = false)
        val event = kotlinx.coroutines.withTimeoutOrNull(200) { vm.events.first() }
        assertNull(event)
    }

    @Test
    fun onStartPicksUpElementsStoredByABackgroundUpdate() {
        settings.selectedCatnum.value = 27607 // not the first satellite in either list
        val vm = viewModel(clock = { downloadNow }) // bundled, download fails
        assertEquals(60, vm.state.value.satellites.size)
        assertEquals(27607, vm.state.value.selectedCatnum)

        // The background worker has its own repository over the same files.
        val worker = FakeDownloader().apply { next = { DownloadResponse(200, celestrakJson) } }
        val result = KepsRepository(files(), worker, { bundledTle }, { downloadNow }).refresh(KepsSource.AMATEUR_CELESTRAK)
        assertTrue(result is uk.me.g4dpz.HamSatDroid.data.RefreshResult.Updated)

        vm.onStart()
        val s = vm.state.value
        assertEquals(8, s.satellites.size)
        assertEquals(27607, s.selectedCatnum)
        assertEquals("AMATEUR_CELESTRAK", s.keps!!.source)
    }

    @Test
    fun onStartKeepsTheIssWhenNothingWasSaved() {
        val vm = viewModel(clock = { downloadNow }) // nothing saved: the ISS is selected from the bundled elements
        assertEquals(25544, vm.state.value.selectedCatnum)
        val worker = FakeDownloader().apply { next = { DownloadResponse(200, celestrakJson) } }
        KepsRepository(files(), worker, { bundledTle }, { downloadNow }).refresh(KepsSource.AMATEUR_CELESTRAK)
        vm.onStart()
        assertEquals(8, vm.state.value.satellites.size)
        assertEquals(25544, vm.state.value.selectedCatnum)
    }
    @Test
    fun onStartDoesNothingWhenTheElementsHaveNotChanged() {
        val vm = viewModel()
        val before = vm.state.value
        vm.onStart()
        assertEquals(before, vm.state.value)
    }

    // ---- for the sky and map screens ----

    @Test
    fun providesElementsAndAFreshGroundStationEachTime() {
        val vm = viewModel()
        assertEquals("AO-07", vm.tleFor(7530)!!.name)
        assertNull(vm.tleFor(1))
        val a = vm.newGroundStation()!!
        val b = vm.newGroundStation()!!
        assertEquals(51.5, a.latitude, 0.0)
        assertTrue("each caller needs its own instance", a !== b)
    }

    // ---- opening a pass from the overview ----

    @Test
    fun showPassSelectsTheSatelliteAndTheMatchingCalculatedPass() {
        val vm = viewModel()
        vm.selectSatellite(25509) // something else first
        vm.setHoursAhead(24)
        // A pass from the overview, as it calculated it (its AOS may differ from the passes screen's by seconds)
        val calculated = (PassCalculator().calculate(
            vm.tleFor(7530)!!, 51.5, -0.1, Date(now), 24,
        ) as CalcResult.Passes).passes[1]
        val fromOverview = uk.me.g4dpz.HamSatDroid.domain.PassSummary.from(calculated, 7530, "AO-07").let {
            it.copy(start = it.start.plusSeconds(5))
        }
        vm.showPass(fromOverview)

        val s = vm.state.value
        assertEquals(7530, s.selectedCatnum)
        assertNull(s.startTime)
        assertTrue("several passes calculated", s.passes.size >= 3)
        // the overlapping calculated pass is selected, not a duplicate added
        assertEquals(1, s.passes.count { it.start.isBefore(fromOverview.end) && fromOverview.start.isBefore(it.end) })
        assertNotNull(s.selectedPass)
        assertEquals(calculated.startTime.toInstant(), s.selectedPass!!.start)
        assertEquals("keeping a selected pass does not scroll the list back to the top", 0, s.calculationsDone)
    }

    @Test
    fun showPassAddsThePassWhenTheCalculationDoesNotIncludeIt() {
        val vm = viewModel()
        vm.setHoursAhead(0) // next pass only: a later pass from the overview is not in the list
        val passes = (PassCalculator().calculate(vm.tleFor(7530)!!, 51.5, -0.1, Date(now), 24) as CalcResult.Passes).passes
        val later = uk.me.g4dpz.HamSatDroid.domain.PassSummary.from(passes.last(), 7530, "AO-07")
        vm.showPass(later)

        val s = vm.state.value
        assertEquals(later, s.selectedPass)
        assertEquals(s.passes.sortedBy { it.start }, s.passes)
        assertTrue(s.passes.size >= 2)
    }

    @Test
    fun showPassForASatelliteNotInTheListDoesNothing() {
        val vm = viewModel()
        val before = vm.state.value
        val stranger = uk.me.g4dpz.HamSatDroid.domain.PassSummary(
            999999, "NOBODY", Instant.ofEpochMilli(now), Instant.ofEpochMilli(now + 600_000), Instant.ofEpochMilli(now + 300_000),
            uk.me.g4dpz.HamSatDroid.domain.PoleCrossing.NONE, 0, 0, 10.0,
        )
        vm.showPass(stranger)
        assertEquals(before, vm.state.value)
    }

    // ---- My satellites (merged) mode ----

    @Test
    fun mergedModeCalculatesAllChosenSatellitesAndSavesSchema2() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(12)
        vm.calculate()

        val s = vm.state.value
        assertEquals(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE, s.mode)
        assertTrue("expected passes from multiple satellites", s.passes.map { it.catnum }.toSet().size >= 2)
        assertEquals(s.passes.sortedWith(compareBy<uk.me.g4dpz.HamSatDroid.domain.PassSummary> { it.start }.thenBy { it.satName }), s.passes)
        assertEquals(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE, passStore().load()!!.mode)
    }

    @Test
    fun switchingModeClearsScreenAndDeletesSavedPasses() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.setHoursAhead(12)
        vm.calculate()
        assertTrue(vm.state.value.passes.isNotEmpty())
        assertNotNull(passStore().load())

        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(vm.state.value.header)
        assertNull(passStore().load())
    }

    @Test
    fun changingChosenListClearsResultsInMineModeOnly() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.setHoursAhead(12)

        // ONE mode: editing chosen list leaves single-satellite results alone
        vm.calculate()
        val onePasses = vm.state.value.passes
        assertTrue(onePasses.isNotEmpty())
        settings.mySatellites.value = setOf(7530)
        assertEquals(onePasses, vm.state.value.passes)
        assertNotNull(passStore().load())

        // MINE mode: editing chosen list clears screen and deletes saved file
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        settings.mySatellites.value = setOf(7530, 25509)
        vm.calculate()
        assertTrue(vm.state.value.passes.isNotEmpty())
        settings.mySatellites.value = setOf(7530)
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(passStore().load())
    }

    @Test
    fun selectingPassInMineModeDoesNotChangeSelectedCatnum() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.selectSatellite(7530)
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(12)
        vm.calculate()

        val otherPass = vm.state.value.passes.first { it.catnum == 25509 }
        vm.selectPass(otherPass.id)
        assertEquals(7530, vm.state.value.selectedCatnum)
        assertEquals(25509, vm.state.value.activeCatnum)
        assertEquals(otherPass.satName, vm.state.value.activeSatelliteName)
    }

    @Test
    fun showPassInMineModeStaysInMineModeAndKeepsPassSelected() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(12)
        val calculated = (PassCalculator().calculate(
            vm.tleFor(25509)!!, 51.5, -0.1, Date(now), 12,
        ) as CalcResult.Passes).passes.first()
        val fromOverview = uk.me.g4dpz.HamSatDroid.domain.PassSummary.from(calculated, 25509, "SO-33")
        vm.showPass(fromOverview)

        val s = vm.state.value
        assertEquals(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE, s.mode)
        assertEquals(25509, s.activeCatnum)
        assertNotNull(s.selectedPass)
        assertTrue("merged list includes passes from chosen satellites", s.passes.map { it.catnum }.toSet().contains(7530))
    }

    @Test
    fun restoreIgnoresSavedFileFromOtherMode() {
        settings.passesMode.value = uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE
        // Save a ONE-mode file while remembered mode is MINE
        val old = (PassCalculator().calculate(
            File("src/main/res/raw/nasabare.txt").inputStream().use { TLE.importSat(it) }.first { it.catnum == 7530 },
            51.5, -0.1, Date(now), 12,
        ) as CalcResult.Passes).passes
        passStore().save(StoredPasses(7530, "AO-07", now - 60_000, 12, old))

        val vm = viewModel()
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull(vm.state.value.header)
    }

    // ---- review fixes (3 Dec 2026) ----

    /** AMSAT elements stored by the A6 on 3 Dec 2026 (96 satellites, including the geostationary QO-100). */
    private val dec2026 = 1796306400000L // 2026-12-03T14:00:00Z
    private fun viewModelOnDec2026Keps(at: Long = dec2026): AppViewModel {
        settings.kepsSource.value = uk.me.g4dpz.HamSatDroid.data.KepsSource.AMATEUR_AMSAT
        settings.autoKepsRefresh.value = false
        val json = javaClass.classLoader!!.getResourceAsStream("keps_amateur_amsat_20261203.json")!!.bufferedReader().use { it.readText() }
        files().writeTextAtomic(uk.me.g4dpz.HamSatDroid.data.KepsRepository.fileName(uk.me.g4dpz.HamSatDroid.data.KepsSource.AMATEUR_AMSAT), json)
        return AppViewModel(keps { at }, passStore(), settings, PassCalculator(), { at }, dispatcher, ioDispatcher = dispatcher)
    }

    @Test
    fun anAlwaysUpSelectionSurvivesARecalculation() {
        settings.homeLat.value = "52.4375"
        settings.homeLon.value = "-2.04167"
        settings.mySatellites.value = setOf(43700, 25544) // QO-100 and the ISS
        val vm = viewModelOnDec2026Keps()
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(0)
        vm.calculate()
        assertTrue("QO-100 should be Always up", vm.state.value.alwaysUp.any { it.catnum == 43700 })
        vm.selectAlwaysUp(43700)
        // a new minimum recalculates Next pass only; the Always up card used to lose its selection
        vm.setMinElevation(10)
        assertEquals(43700, vm.state.value.selectedAlwaysUpCatnum)
        assertEquals(43700, vm.state.value.activeCatnum)
    }

    @Test
    fun theStaleWarningShowsInMergedModeBeforeACalculationAndAfterARestore() {
        settings.mySatellites.value = setOf(7530)
        // the bundled elements are from January 2010; forty days later they are stale
        val later = now + 40L * 86_400_000L
        val vm = AppViewModel(keps { later }, passStore(), settings, PassCalculator(), { later }, dispatcher, ioDispatcher = dispatcher)
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        assertEquals("before a calculation", listOf("AO-07"), vm.state.value.staleSatellites)
        vm.setHoursAhead(24)
        vm.calculate()
        assertTrue(vm.state.value.passes.isNotEmpty())
        val restored = AppViewModel(keps { later }, passStore(), settings, PassCalculator(), { later }, dispatcher, ioDispatcher = dispatcher)
        assertTrue(restored.state.value.header is PassHeader.RestoredMerged)
        assertEquals("after a restore", listOf("AO-07"), restored.state.value.staleSatellites)
    }

    @Test
    fun aPassFromAllSatellitesOutsideTheRangeIsSavedAndRestored() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(0) // next pass only: a later pass from the overview is not in the list
        val passes = (PassCalculator().calculate(vm.tleFor(7530)!!, 51.5, -0.1, Date(now), 24) as CalcResult.Passes).passes
        val later = uk.me.g4dpz.HamSatDroid.domain.PassSummary.from(passes.last(), 7530, "AO-07")
        vm.showPass(later)
        assertTrue(vm.state.value.passes.any { it.id == later.id })

        val restored = viewModel()
        assertTrue("the overview pass is restored", restored.state.value.passes.any { it.id == later.id })
    }

    // ---- Copilot on #106 ----

    /** A calculator that runs [during] once, in the middle of the next calculation, as a user would tap meanwhile. */
    private class Interrupting : PassCalculator() {
        var during: (() -> Unit)? = null
        override fun calculate(tle: TLE, latitude: Double, longitude: Double, start: Date, hoursAhead: Int): CalcResult {
            during?.let { during = null; it() }
            return super.calculate(tle, latitude, longitude, start, hoursAhead)
        }
    }

    private fun interruptibleViewModel(calc: Interrupting, onDataChanged: suspend () -> Unit = {}) = AppViewModel(
        keps(), passStore(), settings, calc, { now }, dispatcher, onDataChanged = onDataChanged, ioDispatcher = dispatcher,
    )

    @Test
    fun aMergedResultDoesNotComeBackAfterTheModeIsSwitchedDuringItsCalculation() {
        settings.mySatellites.value = setOf(7530, 25509)
        val calc = Interrupting()
        val vm = interruptibleViewModel(calc)
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(12)
        calc.during = { vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.ONE) }
        vm.calculate()
        assertEquals(uk.me.g4dpz.HamSatDroid.domain.PassesMode.ONE, vm.state.value.mode)
        assertTrue(vm.state.value.passes.isEmpty())
        assertNull("the cleared file must not be written again", passStore().load())
    }

    @Test
    fun aCardTappedDuringACalculationStaysSelected() {
        settings.mySatellites.value = setOf(7530, 25509)
        val calc = Interrupting()
        val vm = interruptibleViewModel(calc)
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(12)
        vm.calculate()
        val tapped = vm.state.value.passes[1]
        calc.during = { vm.selectPass(tapped.id) }
        vm.calculate()
        assertEquals(tapped.catnum, vm.state.value.selectedPass?.catnum)
        assertEquals(tapped.start.epochSecond.toDouble(), vm.state.value.selectedPass!!.start.epochSecond.toDouble(), 30.0)
    }

    @Test
    fun aNewMinimumRefreshesTheWidgetInMergedMode() {
        settings.mySatellites.value = setOf(7530, 25509)
        var refreshes = 0
        val vm = interruptibleViewModel(Interrupting(), onDataChanged = { refreshes++ })
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        val before = refreshes
        vm.setMinElevation(10)
        assertTrue("the widget is refreshed", refreshes > before)
    }

    @Test
    fun aFreshCalculateDoesNotAddTheOldSelectionOutsideTheNewRange() {
        settings.mySatellites.value = setOf(7530, 25509)
        val vm = viewModel()
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(24)
        vm.calculate()
        val far = vm.state.value.passes.last { it.start.isAfter(Instant.ofEpochMilli(now + 12 * 3_600_000L)) }
        vm.selectPass(far.id)
        vm.setHoursAhead(0) // Next pass only: one pass per satellite
        vm.calculate()
        val s = vm.state.value
        assertTrue("the far pass is not added", s.passes.none { it.id == far.id })
        assertEquals("one pass per satellite", s.passes.map { it.catnum }.distinct().size, s.passes.size)
        assertNull(s.selectedPassId)
    }

    @Test
    fun theStaleWarningFollowsANewStartTimeInMergedMode() {
        settings.mySatellites.value = setOf(7530)
        val vm = viewModel() // the bundled elements are fresh at `now`
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        assertTrue(vm.state.value.staleSatellites.isEmpty())
        vm.setStartTime(Instant.ofEpochMilli(now + 40L * 86_400_000L)) // forty days on
        assertEquals(listOf("AO-07"), vm.state.value.staleSatellites)
        vm.setStartTime(null)
        assertTrue(vm.state.value.staleSatellites.isEmpty())
    }

    @Test
    fun aStartTimeChangedDuringACalculationKeepsItsStaleWarning() {
        settings.mySatellites.value = setOf(7530, 25509)
        val calc = Interrupting()
        val vm = interruptibleViewModel(calc)
        vm.setPassesMode(uk.me.g4dpz.HamSatDroid.domain.PassesMode.MINE)
        vm.setHoursAhead(12)
        calc.during = { vm.setStartTime(Instant.ofEpochMilli(now + 40L * 86_400_000L)) }
        vm.calculate() // calculated from now, finishing after the start was moved forty days on
        assertTrue("the warning for the new start time stays", vm.state.value.staleSatellites.isNotEmpty())
    }

    // ---- multi-source config fetch & backoff ----

    @Test
    fun strategyPriorityAndManualProviderEnableNeverTriggerDownloads() {
        val downloadCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val owTle = javaClass.classLoader!!.getResourceAsStream("oscarwatch_tle_sample.txt")!!.bufferedReader().use { it.readText() }
        val amsatJson = javaClass.classLoader!!.getResourceAsStream("amsat_gp_sample.json")!!.bufferedReader().use { it.readText() }
        val testNow = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
        val multiDownloader = object : uk.me.g4dpz.HamSatDroid.data.KepsDownloader {
            override fun download(url: String) = downloadConditional(url, null, null)
            override fun downloadConditional(url: String, ifNoneMatch: String?, ifModifiedSince: String?): DownloadResponse {
                downloadCalls.incrementAndGet()
                return when (url) {
                    uk.me.g4dpz.HamSatDroid.data.DefaultProviders.DEFAULT_OSCARWATCH_URL -> DownloadResponse(200, owTle)
                    uk.me.g4dpz.HamSatDroid.data.DefaultProviders.DEFAULT_AMSAT_GP_URL -> DownloadResponse(200, amsatJson)
                    else -> DownloadResponse(404, "Not found")
                }
            }
        }
        settings.kepsUpdateInterval.value = uk.me.g4dpz.HamSatDroid.data.KepsUpdateInterval.MANUAL
        settings.enabledProviders.value = listOf(uk.me.g4dpz.HamSatDroid.data.ProviderIds.OSCARWATCH)
        val aggRepo = uk.me.g4dpz.HamSatDroid.data.AggregatedKepsRepository(
            files = FileStore(File(tmp.root, "agg-manual")),
            providers = {
                uk.me.g4dpz.HamSatDroid.data.DefaultProviders.defaults().map {
                    uk.me.g4dpz.HamSatDroid.data.HttpOrbitalDataProvider(it, multiDownloader)
                }
            },
            config = { settings.aggregationConfig() },
            clock = { testNow },
        )
        // Seed only OscarWatch cache, leaving AMSAT uncached.
        assertTrue(aggRepo.refresh() is uk.me.g4dpz.HamSatDroid.data.MultiProviderRefreshResult.Completed)
        downloadCalls.set(0)

        val vm = AppViewModel(
            keps(), passStore(), settings, PassCalculator(), { testNow }, dispatcher,
            ioDispatcher = dispatcher, aggregatedKeps = aggRepo,
        )
        assertEquals(0, downloadCalls.get())

        // Changing strategy or priority must only reaggregate, never download.
        settings.aggregationStrategy.value = uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy.PROVIDER_PRIORITY
        settings.providerPriority.value = listOf(
            uk.me.g4dpz.HamSatDroid.data.ProviderIds.AMSAT_GP,
            uk.me.g4dpz.HamSatDroid.data.ProviderIds.OSCARWATCH,
        )
        assertEquals(0, downloadCalls.get())

        // Enabling an uncached provider in MANUAL mode must also NOT trigger a network download.
        settings.enabledProviders.value = listOf(
            uk.me.g4dpz.HamSatDroid.data.ProviderIds.OSCARWATCH,
            uk.me.g4dpz.HamSatDroid.data.ProviderIds.AMSAT_GP,
        )
        assertEquals(0, downloadCalls.get())
        assertTrue(vm.state.value.satellites.isNotEmpty())
    }

    @Test
    fun automaticStartupRefreshRespectsPermanentFailureBackoff() {
        val downloadCalls = java.util.concurrent.atomic.AtomicInteger(0)
        var testNow = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
        val refusingDownloader = object : uk.me.g4dpz.HamSatDroid.data.KepsDownloader {
            override fun download(url: String) = downloadConditional(url, null, null)
            override fun downloadConditional(url: String, ifNoneMatch: String?, ifModifiedSince: String?): DownloadResponse {
                downloadCalls.incrementAndGet()
                return DownloadResponse(403, "Forbidden")
            }
        }
        settings.kepsUpdateInterval.value = uk.me.g4dpz.HamSatDroid.data.KepsUpdateInterval.EVERY_12_HOURS
        val aggRepo = uk.me.g4dpz.HamSatDroid.data.AggregatedKepsRepository(
            files = FileStore(File(tmp.root, "agg-backoff")),
            providers = {
                uk.me.g4dpz.HamSatDroid.data.DefaultProviders.defaults().map {
                    uk.me.g4dpz.HamSatDroid.data.HttpOrbitalDataProvider(it, refusingDownloader)
                }
            },
            config = { settings.aggregationConfig() },
            clock = { testNow },
        )

        // First launch: both providers return 403 (permanent) and no aggregate exists.
        AppViewModel(
            keps(), passStore(), settings, PassCalculator(), { testNow }, dispatcher,
            ioDispatcher = dispatcher, aggregatedKeps = aggRepo,
        )
        assertEquals(2, downloadCalls.get())

        // Second launch 10 minutes later: automatic startup refresh must respect permanent backoff (0 network calls).
        testNow += 10 * 60_000L
        AppViewModel(
            keps(), passStore(), settings, PassCalculator(), { testNow }, dispatcher,
            ioDispatcher = dispatcher, aggregatedKeps = aggRepo,
        )
        assertEquals("Automatic startup refresh must not hammer permanently refused providers", 2, downloadCalls.get())
    }
}
