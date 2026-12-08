// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uk.me.g4dpz.HamSatDroid.domain.OrbitalDecay
import uk.me.g4dpz.satellite.OrbitalElements
import java.io.File
import java.io.IOException

class KepsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeDownloader : KepsDownloader {
        val requested = ArrayList<String>()
        var next: () -> DownloadResponse = { throw IOException("no response scripted") }
        override fun download(url: String): DownloadResponse {
            requested.add(url)
            return next()
        }
    }

    private fun resource(name: String) =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }

    private val celestrakJson get() = resource("celestrak_amateur_sample.json")
    private val bundledTle get() = File("src/main/res/raw/nasabare.txt").readText()
    /** Fresh 2026-11-04 TLE text (3 satellites, distinct from the 8 in celestrak_amateur_sample.json). */
    private val amsatTle = """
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
    private val hour = 60L * 60 * 1000

    // 2026-11-05 00:00 UTC, matching the 2026-11-04 epochs in celestrak_amateur_sample.json and amsatTle
    private var now = java.time.Instant.parse("2026-11-05T00:00:00Z").toEpochMilli()
    private val downloader = FakeDownloader()
    private fun files() = FileStore(File(tmp.root, "data"))
    private fun repo(active: KepsSource = KepsSource.DEFAULT) =
        KepsRepository(files(), downloader, { bundledTle }, { now }, { active })
    private fun file(source: KepsSource) = KepsRepository.fileName(source)

    private fun ok(body: String) = { DownloadResponse(200, body) }

    // ---- loading ----

    @Test
    fun firstRunUsesTheBundledKepsAndWritesNothing() {
        val loaded = repo().load()
        assertTrue(loaded.isBundled)
        assertNull(loaded.fetchedAtMillis)
        assertEquals(60, loaded.tles.size)
        assertNull(repo().lastModifiedMillis())
        assertTrue(downloader.requested.isEmpty())
    }

    @Test
    fun aCorruptFileFallsBackToBundled() {
        files().writeTextAtomic(file(KepsSource.DEFAULT), "{ this is not valid json")
        val loaded = repo().load()
        assertTrue(loaded.isBundled)
        assertEquals(60, loaded.tles.size)
    }

    @Test
    fun aFileWithNoSatellitesFallsBackToBundled() {
        files().writeTextAtomic(file(KepsSource.AMATEUR_CELESTRAK), KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 5, emptyList())))
        assertTrue(repo().load().isBundled)
    }

    @Test
    fun aWrongSchemaFallsBackToBundled() {
        files().writeTextAtomic(file(KepsSource.DEFAULT), """{"schema":99,"source":"X","fetchedAtMillis":1,"elements":[]}""")
        assertTrue(repo().load().isBundled)
    }

    // ---- each source keeps its own copy ----

    /** Downloads the amateur set, then a different set an hour later (the situation a tester found). */
    private fun downloadAmateurThenAmsat(): Long {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        val amateurFetchedAt = now
        now += hour
        downloader.next = ok(amsatTle) // 3 satellites, a different list from the 8 amateur ones
        assertTrue(repo(KepsSource.AMATEUR_AMSAT).refresh(KepsSource.AMATEUR_AMSAT) is RefreshResult.Updated)
        return amateurFetchedAt
    }

    @Test
    fun downloadingASecondSourceDoesNotDiscardTheFirst() {
        downloadAmateurThenAmsat()
        assertEquals(8, repo(KepsSource.AMATEUR_CELESTRAK).load().tles.size)
        assertEquals(3, repo(KepsSource.AMATEUR_AMSAT).load().tles.size)
    }

    @Test
    fun theChosenSourceDecidesWhichListIsLoaded() {
        downloadAmateurThenAmsat()
        assertEquals("AMATEUR_CELESTRAK", repo(KepsSource.AMATEUR_CELESTRAK).load().source)
        assertEquals("AMATEUR_AMSAT", repo(KepsSource.AMATEUR_AMSAT).load().source)
    }

    @Test
    fun goingBackToASourceInsideTheWindowNeedsNoDownload() {
        // The report: amateur downloaded, then another source, then back to amateur inside the two hours.
        val amateurFetchedAt = downloadAmateurThenAmsat()
        now += 30 * 60 * 1000
        downloader.requested.clear()

        val result = repo(KepsSource.AMATEUR_CELESTRAK).refresh(KepsSource.AMATEUR_CELESTRAK)
        assertEquals(RefreshResult.TooSoon(amateurFetchedAt + 2 * hour, amateurFetchedAt), result)
        assertTrue(downloader.requested.isEmpty())
        // and the amateur list is there to show
        val shown = repo(KepsSource.AMATEUR_CELESTRAK).load()
        assertEquals(8, shown.tles.size)
        assertEquals(amateurFetchedAt, shown.fetchedAtMillis)
    }

    @Test
    fun theTooSoonAnswerGivesTheTimeThatSourceWasFetchedNotTheLastDownloadOfAnySource() {
        val amateurFetchedAt = downloadAmateurThenAmsat()
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK) as RefreshResult.TooSoon
        assertEquals(amateurFetchedAt, result.lastSuccessMillis)
    }

    @Test
    fun aSourceNeverDownloadedShowsTheMostRecentlyFetchedOtherSourceNotTheBundledSet() {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        val shown = repo(KepsSource.WEATHER_CELESTRAK).load()
        assertFalse(shown.isBundled)
        assertEquals("AMATEUR_CELESTRAK", shown.source)
        assertEquals(8, shown.tles.size)
    }

    @Test
    fun ofSeveralOtherSourcesTheMostRecentlyWrittenIsShown() {
        files().writeTextAtomic(file(KepsSource.AMATEUR_CELESTRAK), KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 1, elementsOf(2))))
        files().writeTextAtomic(file(KepsSource.AMATEUR_AMSAT), KepsJson.encode(StoredKeps("AMATEUR_AMSAT", 2, elementsOf(3))))
        java.io.File(tmp.root, "data/${file(KepsSource.AMATEUR_CELESTRAK)}").setLastModified(1_000)
        java.io.File(tmp.root, "data/${file(KepsSource.AMATEUR_AMSAT)}").setLastModified(2_000)
        assertEquals("AMATEUR_AMSAT", repo(KepsSource.WEATHER_CELESTRAK).load().source)
    }

    @Test
    fun lastModifiedFollowsTheChosenSource() {
        downloadAmateurThenAmsat()
        val amateurFile = java.io.File(tmp.root, "data/${file(KepsSource.AMATEUR_CELESTRAK)}")
        val newFile = java.io.File(tmp.root, "data/${file(KepsSource.AMATEUR_AMSAT)}")
        amateurFile.setLastModified(1_000)
        newFile.setLastModified(2_000)
        assertEquals(1_000L, repo(KepsSource.AMATEUR_CELESTRAK).lastModifiedMillis())
        assertEquals(2_000L, repo(KepsSource.AMATEUR_AMSAT).lastModifiedMillis())
    }

    // ---- the single file earlier versions used ----

    private fun elementsOf(count: Int): List<OrbitalElements> =
        OmmJsonParser.parse(celestrakJson).elements.take(count)

    @Test
    fun anOldKepsFileIsMovedToItsSourcesOwnFile() {
        files().writeTextAtomic("keps.json", KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 5, elementsOf(4))))

        val loaded = repo().load()
        assertEquals("AMATEUR_CELESTRAK", loaded.source)
        assertEquals(4, loaded.tles.size)
        assertEquals(5L, loaded.fetchedAtMillis)
        assertFalse(files().exists("keps.json"))
        assertTrue(files().exists(file(KepsSource.AMATEUR_CELESTRAK)))
    }

    @Test
    fun anOldFileForAnotherSourceStillShowsWhenItIsNotTheChosenOne() {
        files().writeTextAtomic("keps.json", KepsJson.encode(StoredKeps("AMATEUR_AMSAT", 5, elementsOf(4))))
        val loaded = repo(KepsSource.AMATEUR_CELESTRAK).load()
        assertEquals("AMATEUR_AMSAT", loaded.source)
        assertEquals(4, loaded.tles.size)
    }

    @Test
    fun anOldFileDoesNotOverwriteACopyThatSourceAlreadyHas() {
        files().writeTextAtomic(file(KepsSource.AMATEUR_CELESTRAK), KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 9, elementsOf(2))))
        files().writeTextAtomic("keps.json", KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 5, elementsOf(4))))
        val loaded = repo().load()
        assertEquals(2, loaded.tles.size)
        assertEquals(9L, loaded.fetchedAtMillis)
        assertFalse(files().exists("keps.json"))
    }

    @Test
    fun anOldFileThatIsBundledOrUnreadableIsJustRemoved() {
        files().writeTextAtomic("keps.json", KepsJson.encode(StoredKeps(StoredKeps.BUNDLED, 0, elementsOf(4))))
        assertTrue(repo().load().isBundled)
        assertFalse(files().exists("keps.json"))

        files().writeTextAtomic("keps.json", "{ not json")
        assertTrue(repo().load().isBundled)
        assertFalse(files().exists("keps.json"))
    }

    @Test
    fun refreshingAfterUpgradingKeepsTheMigratedCopyOfAnotherSource() {
        files().writeTextAtomic("keps.json", KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 5, elementsOf(4))))
        downloader.next = ok(amsatTle)
        assertTrue(repo(KepsSource.AMATEUR_AMSAT).refresh(KepsSource.AMATEUR_AMSAT) is RefreshResult.Updated)
        assertEquals(4, repo(KepsSource.AMATEUR_CELESTRAK).load().tles.size) // not thrown away by the new download
        assertEquals(3, repo(KepsSource.AMATEUR_AMSAT).load().tles.size)
    }

    @Test
    fun anOldFileThatCannotBeMovedIsStillShownNotTheBundledSet() {
        files().writeTextAtomic("keps.json", KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 5, elementsOf(4))))
        // A directory where the move's temporary file must go makes the write fail, as a full disk would.
        File(tmp.root, "data/${file(KepsSource.AMATEUR_CELESTRAK)}.tmp").mkdirs()

        val loaded = repo().load()
        assertFalse(loaded.isBundled)
        assertEquals("AMATEUR_CELESTRAK", loaded.source)
        assertEquals(4, loaded.tles.size)
        assertTrue("the old file is kept until it can be moved", files().exists("keps.json"))
        assertNotNull(repo().lastModifiedMillis())
    }

    @Test
    fun loadingDoesNotWaitForADownloadInProgress() {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK) // something is stored, and there is no old file

        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val slow = KepsRepository(
            files(),
            KepsDownloader {
                started.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                DownloadResponse(200, celestrakJson)
            },
            { bundledTle }, { now + 3 * hour }, { KepsSource.AMATEUR_CELESTRAK },
        )
        val downloading = Thread { slow.refresh(KepsSource.AMATEUR_CELESTRAK) }
        downloading.start()
        try {
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // the refresh holds its lock while it waits for the network; an ordinary load must still answer
            val result = java.util.concurrent.atomic.AtomicReference<LoadedKeps?>()
            val reader = Thread { result.set(repo().load()) }
            reader.start()
            reader.join(2000)
            assertNotNull("load waited for the download", result.get())
            assertEquals(8, result.get()!!.tles.size)
        } finally {
            release.countDown()
            downloading.join()
        }
    }

    // ---- successful refresh ----

    @Test
    fun refreshFromCelestrakJsonStoresTheSatellitesIncludingSixDigitOnes() {
        downloader.next = ok(celestrakJson)
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertEquals(RefreshResult.Updated(count = 8, skipped = 0, fetchedAtMillis = now), result)
        assertEquals(listOf(KepsSource.AMATEUR_CELESTRAK.url), downloader.requested)

        val loaded = repo().load()
        assertFalse(loaded.isBundled)
        assertEquals("AMATEUR_CELESTRAK", loaded.source)
        assertEquals(now, loaded.fetchedAtMillis)
        assertEquals(8, loaded.tles.size)
        assertTrue(loaded.tles.any { it.catnum == 101098 })
        assertEquals(KepsStatus.Success("AMATEUR_CELESTRAK", now, 8), repo().status().lastSuccess)
    }

    @Test
    fun refreshFromAmsatTleText() {
        downloader.next = ok(amsatTle)
        val result = repo().refresh(KepsSource.AMATEUR_AMSAT)
        assertEquals(RefreshResult.Updated(count = 3, skipped = 0, fetchedAtMillis = now), result)
        assertEquals("AMATEUR_AMSAT", repo().load().source)
    }

    @Test
    fun storedElementsSurviveTheJsonRoundTripExactly() {
        val original = OmmJsonParser.parse(celestrakJson).elements
        val decoded = KepsJson.decode(KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 42, original)))!!
        assertEquals(original, decoded.elements)
        assertEquals(42L, decoded.fetchedAtMillis)
    }

    @Test
    fun theBundledSetSurvivesTheJsonRoundTripExactly() {
        val original = TleTextParser.parse(bundledTle).elements
        val decoded = KepsJson.decode(KepsJson.encode(StoredKeps(StoredKeps.BUNDLED, 0, original)))!!
        assertEquals(original, decoded.elements)
    }

    // ---- the two hour rule ----

    @Test
    fun aSecondRefreshInsideTwoHoursDoesNotTouchTheNetwork() {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        val fetchedAt = now

        now += hour
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertEquals(1, downloader.requested.size)
        assertEquals(RefreshResult.TooSoon(fetchedAt + 2 * hour, fetchedAt), result)
    }

    @Test
    fun afterTwoHoursItDownloadsAgain() {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        now += 2 * hour
        assertTrue(repo().refresh(KepsSource.AMATEUR_CELESTRAK) is RefreshResult.Updated)
        assertEquals(2, downloader.requested.size)
    }

    @Test
    fun differentSourcesHaveSeparateWindows() {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        downloader.next = ok(amsatTle)
        assertTrue(repo().refresh(KepsSource.AMATEUR_AMSAT) is RefreshResult.Updated)
        assertEquals(2, downloader.requested.size)
    }

    @Test
    fun theWindowSurvivesARestartBecauseItIsStoredOnDisk() {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        val freshRepository = repo() // new object, same files
        assertTrue(freshRepository.refresh(KepsSource.AMATEUR_CELESTRAK) is RefreshResult.TooSoon)
        assertEquals(1, downloader.requested.size)
    }

    // ---- failures keep the old data ----

    private fun seedWithGoodData(): List<Int> {
        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        now += 3 * hour // out of the window so the next refresh really tries
        downloader.requested.clear()
        return repo().load().tles.map { it.catnum }
    }

    @Test
    fun permanentHttpErrorsKeepTheOldDataAndAreNotRepeatedInsideTheWindow() {
        for (status in listOf(301, 403, 404, 429)) {
            tmp.delete(); tmp.create()
            val oldCats = seedWithGoodData()
            downloader.next = { DownloadResponse(status, "GP data has not updated since your last successful download") }

            val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
            assertTrue("HTTP $status", result is RefreshResult.Failed && result.outcome is DownloadOutcome.Permanent)
            assertEquals("HTTP $status kept data", oldCats, repo().load().tles.map { it.catnum })
            assertNotNull(repo().status().lastFailure)

            // trying again straight away must not reach the server
            now += 10 * 60 * 1000
            val again = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
            assertTrue("HTTP $status second try", again is RefreshResult.TooSoon)
            assertEquals("HTTP $status requests", 1, downloader.requested.size)
        }
    }

    @Test
    fun anErrorMessageDeliveredWithHttp200IsRejectedAndNotRetried() {
        val oldCats = seedWithGoodData()
        downloader.next = ok("Invalid query: \"GROUP=noaa&FORMAT=tle\" (GROUP=noaa not found)")
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertTrue(result is RefreshResult.Failed && result.outcome is DownloadOutcome.Permanent)
        assertEquals(oldCats, repo().load().tles.map { it.catnum })
        assertTrue((repo().status().lastFailure!!.reason).contains("Invalid query"))
        assertTrue(repo().refresh(KepsSource.AMATEUR_CELESTRAK) is RefreshResult.TooSoon)
    }

    @Test
    fun anEmptyListKeepsTheOldData() {
        val oldCats = seedWithGoodData()
        downloader.next = ok("[]")
        val result = repo().refresh(KepsSource.NEW_CELESTRAK)
        assertTrue(result is RefreshResult.Failed && result.outcome is DownloadOutcome.Permanent)
        assertEquals(oldCats, repo().load().tles.map { it.catnum })
    }

    @Test
    fun serverErrorsAreTemporaryAndMayBeRetriedImmediately() {
        val oldCats = seedWithGoodData()
        downloader.next = { DownloadResponse(503, "busy") }
        val first = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertTrue(first is RefreshResult.Failed && first.outcome is DownloadOutcome.Transient)
        assertEquals(oldCats, repo().load().tles.map { it.catnum })

        // a 5xx does not start the two hour window, so a retry goes to the network
        downloader.next = ok(celestrakJson)
        assertTrue(repo().refresh(KepsSource.AMATEUR_CELESTRAK) is RefreshResult.Updated)
        assertEquals(2, downloader.requested.size)
    }

    @Test
    fun networkFailuresAreTemporaryAndDoNotStartTheWindow() {
        val oldCats = seedWithGoodData()
        downloader.next = { throw IOException("Unable to resolve host") }
        val first = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertTrue(first is RefreshResult.Failed && first.outcome is DownloadOutcome.Transient)
        assertEquals(oldCats, repo().load().tles.map { it.catnum })
        assertEquals("Unable to resolve host", repo().status().lastFailure!!.reason)

        downloader.next = ok(celestrakJson)
        assertTrue(repo().refresh(KepsSource.AMATEUR_CELESTRAK) is RefreshResult.Updated)
    }

    @Test
    fun anOversizedResponseIsPermanent() {
        val oldCats = seedWithGoodData()
        downloader.next = { throw ResponseTooLargeException(1024) }
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertTrue(result is RefreshResult.Failed && result.outcome is DownloadOutcome.Permanent)
        assertEquals(oldCats, repo().load().tles.map { it.catnum })
    }

    @Test
    fun aFailureToSaveKeepsTheOldFileAndReportsATemporaryProblem() {
        val oldCats = seedWithGoodData()
        // A directory in the way of the temporary file makes the write fail.
        File(tmp.root, "data/${file(KepsSource.AMATEUR_CELESTRAK)}.tmp").mkdirs()
        downloader.next = ok(celestrakJson.replace("OSCAR 7 (AO-7)", "CHANGED"))
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertTrue(result is RefreshResult.Failed && result.outcome is DownloadOutcome.Transient)
        val after = repo().load()
        assertEquals(oldCats, after.tles.map { it.catnum })
        assertTrue(after.tles.none { it.name == "CHANGED" })
    }

    @Test
    fun aPartlyBadDownloadStillStoresTheGoodSatellitesAndCountsTheRest() {
        val json = """[
          {"OBJECT_NAME":"GOOD","NORAD_CAT_ID":1,"EPOCH":"2026-11-04T00:00:00","MEAN_MOTION":14.0,"ECCENTRICITY":0.001,
           "INCLINATION":98.0,"RA_OF_ASC_NODE":10.0,"ARG_OF_PERICENTER":20.0,"MEAN_ANOMALY":30.0},
          {"OBJECT_NAME":"BAD","NORAD_CAT_ID":2}
        ]"""
        downloader.next = ok(json)
        val result = repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertEquals(RefreshResult.Updated(1, 1, now), result)
        assertEquals(listOf("GOOD"), repo().load().tles.map { it.name })
    }

    // ---- concurrency ----

    @Test
    fun twoRepositoriesRefreshingAtOnceMakeOnlyOneRequest() {
        // The activity and the background worker each have their own repository object over the same files.
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val slow = KepsDownloader {
            calls.incrementAndGet()
            Thread.sleep(300) // long enough for the other caller to arrive while this one is still downloading
            DownloadResponse(200, celestrakJson)
        }
        val a = KepsRepository(files(), slow, { bundledTle }, { now })
        val b = KepsRepository(files(), slow, { bundledTle }, { now })
        val start = java.util.concurrent.CountDownLatch(1)
        val results = java.util.Collections.synchronizedList(ArrayList<RefreshResult>())
        val threads = listOf(a, b).map { repo ->
            Thread {
                start.await()
                results.add(repo.refresh(KepsSource.AMATEUR_CELESTRAK))
            }.also { it.start() }
        }
        start.countDown()
        threads.forEach { it.join(10_000) }

        assertEquals("only one download", 1, calls.get())
        assertEquals(1, results.count { it is RefreshResult.Updated })
        assertEquals(1, results.count { it is RefreshResult.TooSoon })
    }

    // ---- OscarWatch & deorbited satellites ----

    @Test
    fun refreshDropsObviouslyDeorbitedSatellitesAndCountsThemAsSkipped() {
        now = java.time.Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
        val oscarwatchSample = """
            AO-129
            1 A1098U 26227CL  26342.14287589  .00012156  00000-0  59950-3 0  9994
            2 A1098  97.4405  50.4921 0003670 232.9529 127.1370 15.18060126 10224
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
            ArcticSat-1
            1 61762U 24199AD  26165.34303744  .14484756  25559-5  25151-3 0  9992
            2 61762  97.2729  49.6147 0010303 244.1546 115.8695 16.47295417137679
        """.trimIndent()
        downloader.next = ok(oscarwatchSample)
        val result = repo(KepsSource.AMATEUR_OSCARWATCH).refresh(KepsSource.AMATEUR_OSCARWATCH)
        assertEquals(RefreshResult.Updated(count = 1, skipped = 2, fetchedAtMillis = now), result)
        val loaded = repo(KepsSource.AMATEUR_OSCARWATCH).load()
        assertEquals(listOf("AO-129"), loaded.tles.map { it.name })
        assertEquals(listOf(101098), loaded.tles.map { it.catnum })
    }

    @Test
    fun refreshFailsWhenEverySatelliteInDownloadHasDeorbited() {
        now = java.time.Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
        val onlyDeorbited = """
            SO-125
            1 63492U 25052BN  26141.26653985  .06534464  24594-5  20838-2 0  9990
            2 63492  97.3646  46.2798 0012126 212.7126 147.3417 16.26141574 66567
        """.trimIndent()
        downloader.next = ok(onlyDeorbited)
        val result = repo(KepsSource.AMATEUR_OSCARWATCH).refresh(KepsSource.AMATEUR_OSCARWATCH)
        assertTrue(result is RefreshResult.Failed)
        assertTrue((result as RefreshResult.Failed).outcome is DownloadOutcome.Permanent)
    }

    @Test
    fun loadDropsSatellitesThatDecayedSinceDownloadWithoutTouchingBundledFallback() {
        // Download on MO-122's epoch day when both satellites are still above 100 km
        now = java.time.Instant.parse("2026-11-29T19:00:00Z").toEpochMilli()
        val sample = """
            ISS
            1 25544U 98067A   26333.79069534  .00008710  00000-0  16156-3 0  9994
            2 25544  51.6296 158.7492 0007309 107.1355 253.0434 15.49783396598736
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
        """.trimIndent()
        downloader.next = ok(sample)
        assertEquals(
            RefreshResult.Updated(count = 2, skipped = 0, fetchedAtMillis = now),
            repo(KepsSource.AMATEUR_OSCARWATCH).refresh(KepsSource.AMATEUR_OSCARWATCH),
        )
        assertEquals(2, repo(KepsSource.AMATEUR_OSCARWATCH).load().tles.size)

        // Ten days later without a refresh, MO-122 is dropped on load while ISS stays
        now += 10L * 24 * hour
        val loaded = repo(KepsSource.AMATEUR_OSCARWATCH).load()
        assertEquals(listOf("ISS"), loaded.tles.map { it.name })
    }

    @Test
    fun loadFallsBackToBundledWhenEveryCachedSatelliteHasDecayed() {
        // Store a single satellite (MO-122) on its epoch day while still above 100 km
        now = java.time.Instant.parse("2026-11-29T19:00:00Z").toEpochMilli()
        val onlyMo122 = """
            MO-122
            1 60209U 24125G   26333.79069534  .06420761  23963-5  82675-3 0  9996
            2 60209  97.1701 198.4556 0003805 258.7257 101.3614 16.35897791135689
        """.trimIndent()
        downloader.next = ok(onlyMo122)
        assertEquals(
            RefreshResult.Updated(count = 1, skipped = 0, fetchedAtMillis = now),
            repo(KepsSource.AMATEUR_OSCARWATCH).refresh(KepsSource.AMATEUR_OSCARWATCH),
        )
        assertEquals(listOf("MO-122"), repo(KepsSource.AMATEUR_OSCARWATCH).load().tles.map { it.name })

        // Ten days later MO-122 has decayed: load must NOT return the known-deorbited satellite; it falls back to bundled.
        now += 10L * 24 * hour
        val loaded = repo(KepsSource.AMATEUR_OSCARWATCH).load()
        assertTrue("Expected bundled fallback when all cached satellites decayed", loaded.isBundled)
        assertTrue(loaded.tles.none { it.catnum == 60209 })
    }

    @Test
    fun loadSkipsExpiredLegacyCacheAndFallsBackToBundled() {
        downloader.next = ok(amsatTle)
        assertEquals(
            RefreshResult.Updated(count = 3, skipped = 0, fetchedAtMillis = now),
            repo(KepsSource.AMATEUR_AMSAT).refresh(KepsSource.AMATEUR_AMSAT),
        )
        assertEquals(3, repo(KepsSource.AMATEUR_AMSAT).load().tles.size)

        // 40 days later: LEO entries (AO-07, ISS) expired (>30d), GEO QO-100 (<90d) still active.
        now += 40L * 24 * hour
        assertEquals(listOf("QO-100"), repo(KepsSource.AMATEUR_AMSAT).load().tles.map { it.name })

        // 100 days later: GEO QO-100 also expired (>90d) -> legacy cache skipped rather than returning expired elements.
        now += 60L * 24 * hour
        val loaded = repo(KepsSource.AMATEUR_AMSAT).load()
        assertTrue("Expected bundled fallback when every legacy cached element expired", loaded.isBundled)
    }

    // ---- misc ----

    @Test
    fun lastModifiedIsNullUntilSomethingIsStoredAndThenFollowsIt() {
        assertNull(repo().lastModifiedMillis())
        repo().load() // the bundled set is not written, so there is still nothing stored
        assertNull(repo().lastModifiedMillis())

        downloader.next = ok(celestrakJson)
        repo().refresh(KepsSource.AMATEUR_CELESTRAK)
        assertNotNull(repo().lastModifiedMillis())
    }

    @Test
    fun aMissingOrCorruptStatusFileIsTreatedAsNoHistory() {
        assertEquals(KepsStatus(), repo().status())
        files().writeTextAtomic(KepsRepository.STATUS_FILE, "garbage")
        assertEquals(KepsStatus(), repo().status())
    }

    // ---- the real downloader ----

    @Test
    fun theRealDownloaderRefusesPlainHttp() {
        try {
            HttpsKepsDownloader("test").download("http://celestrak.org/NORAD/elements/gp.php?GROUP=amateur&FORMAT=JSON")
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // fine
        }
    }

    @Test
    fun theUserAgentNamesTheAppAndItsVersion() {
        val ua = HttpsKepsDownloader.userAgent("1.0.14", "15")
        assertTrue(ua, ua.startsWith("AmsatDroid/1.0.14 "))
        assertTrue(ua.contains("Android 15"))
    }

    @Test
    fun elementsStillValidateAfterDecoding() {
        val decoded = KepsJson.decode(KepsJson.encode(StoredKeps("X", 1, OmmJsonParser.parse(celestrakJson).elements)))!!
        decoded.elements.forEach(OrbitalElements::validate)
    }

    @Test
    fun decodeFetchedAtMillisReadsHeaderWithoutDecodingElements() {
        val encoded = KepsJson.encode(StoredKeps("AMATEUR_CELESTRAK", 1_750_000_000_000L, OmmJsonParser.parse(celestrakJson).elements))
        assertEquals(1_750_000_000_000L, KepsJson.decodeFetchedAtMillis(encoded))

        // Works regardless of key order, including nested arrays and escaped quotes in names
        val reversedOrder = """{"elements":[{"name":"SAT \"A\" [1]","catnum":1}],"source":"X","fetchedAtMillis":987654321,"schema":1}"""
        assertEquals(987654321L, KepsJson.decodeFetchedAtMillis(reversedOrder))

        // Rejects wrong schema, non-positive timestamps, truncated JSON, missing required fields, and corrupt JSON
        assertNull(KepsJson.decodeFetchedAtMillis("""{"schema":2,"source":"X","fetchedAtMillis":999,"elements":[]}"""))
        assertNull(KepsJson.decodeFetchedAtMillis("""{"schema":1,"source":"X","fetchedAtMillis":0,"elements":[]}"""))
        assertNull(KepsJson.decodeFetchedAtMillis("""{"schema":1,"fetchedAtMillis":987654321"""))
        assertNull(KepsJson.decodeFetchedAtMillis("""{"schema":1,"source":"X","fetchedAtMillis":987654321,"elements":[{"""))
        assertNull(KepsJson.decodeFetchedAtMillis("""{"schema":1,"source":"X","fetchedAtMillis":987654321}"""))
        assertNull(KepsJson.decodeFetchedAtMillis("""{"schema":1,"source":"X","fetchedAtMillis":987654321,"elements":[]} trailing"""))
        assertNull(KepsJson.decodeFetchedAtMillis("{ not valid json"))
        assertNull(KepsJson.decodeFetchedAtMillis(""))
    }

    @Test
    fun legacySchema1JsonWithoutOptionalGpMetadataStillDecodes() {
        val legacyJson = """{"schema":1,"source":"AMATEUR_CELESTRAK","fetchedAtMillis":123,"elements":[
            {"name":"AO-07","catnum":7530,"epochYear":2026,"epochDay":342.33,"meanMotion":12.537,"eccentricity":0.0012,
             "inclination":101.98,"raan":357.35,"argPerigee":158.15,"meanAnomaly":214.02,
             "bstar":9.35e-5,"meanMotionDot":-3.1e-7,"meanMotionDdot":0.0,"elementSetNo":999,"revAtEpoch":38234}
        ]}"""
        val decoded = KepsJson.decode(legacyJson)!!
        val e = decoded.elements.single()
        assertEquals(7530, e.catnum)
        assertEquals("", e.objectId)
        assertEquals(0, e.ephemerisType)
        assertEquals("U", e.classificationType)
    }
}
