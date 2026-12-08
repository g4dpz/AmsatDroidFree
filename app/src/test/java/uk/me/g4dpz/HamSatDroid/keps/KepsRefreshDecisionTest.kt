// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.keps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.me.g4dpz.HamSatDroid.data.DownloadOutcome
import uk.me.g4dpz.HamSatDroid.data.MultiProviderRefreshResult
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.HamSatDroid.data.ProviderRefreshSummary
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import uk.me.g4dpz.HamSatDroid.data.RefreshResult

class KepsRefreshDecisionTest {

    private val updated = RefreshResult.Updated(count = 98, skipped = 0, fetchedAtMillis = 1L)
    private val tooSoon = RefreshResult.TooSoon(nextAllowedAtMillis = 2L, lastSuccessMillis = 1L)
    private fun transient() = RefreshResult.Failed(DownloadOutcome.Transient("HTTP 503"))
    private fun permanent() = RefreshResult.Failed(DownloadOutcome.Permanent("HTTP 403"))

    @Test
    fun updatedIsSuccessAtEveryAttempt() {
        for (run in 0..5) assertEquals(WorkerDecision.SUCCESS, KepsRefreshDecision.decide(updated, run))
    }

    @Test
    fun alreadyCurrentIsSuccessNotAnError() {
        for (run in 0..5) assertEquals(WorkerDecision.SUCCESS, KepsRefreshDecision.decide(tooSoon, run))
    }

    @Test
    fun temporaryFailuresRetryTwiceThenGiveUp() {
        assertEquals(WorkerDecision.RETRY, KepsRefreshDecision.decide(transient(), 0))
        assertEquals(WorkerDecision.RETRY, KepsRefreshDecision.decide(transient(), 1))
        assertEquals(WorkerDecision.FAILURE, KepsRefreshDecision.decide(transient(), 2))
        assertEquals(WorkerDecision.FAILURE, KepsRefreshDecision.decide(transient(), 9))
    }

    @Test
    fun refusalsAreNeverRetried() {
        for (run in 0..5) assertEquals(WorkerDecision.FAILURE, KepsRefreshDecision.decide(permanent(), run))
    }

    @Test
    fun multiProviderWorkerNeverRetriesAllPermanentFailures() {
        val allPermanent = MultiProviderRefreshResult.AllFailed(
            providerResults = listOf(
                ProviderRefreshSummary(ProviderIds.OSCARWATCH, ProviderStatus.FAILED, 0, 0, "HTTP 403", isPermanentFailure = true),
                ProviderRefreshSummary(ProviderIds.AMSAT_GP, ProviderStatus.FAILED, 0, 0, "HTTP 404", isPermanentFailure = true),
            ),
            retainedCatalogue = null,
        )
        for (run in 0..3) assertFalse(KepsRefreshWorker.shouldRetry(allPermanent, run))
    }

    @Test
    fun multiProviderWorkerRetriesTransientOrPersistenceFailuresUpToLimit() {
        val mixed = MultiProviderRefreshResult.AllFailed(
            providerResults = listOf(
                ProviderRefreshSummary(ProviderIds.OSCARWATCH, ProviderStatus.FAILED, 0, 0, "HTTP 403", isPermanentFailure = true),
                ProviderRefreshSummary(ProviderIds.AMSAT_GP, ProviderStatus.FAILED, 0, 0, "HTTP 503", isPermanentFailure = false),
            ),
            retainedCatalogue = null,
        )
        assertTrue(KepsRefreshWorker.shouldRetry(mixed, 0))
        assertTrue(KepsRefreshWorker.shouldRetry(mixed, 1))
        assertFalse(KepsRefreshWorker.shouldRetry(mixed, 2))

        val diskFull = MultiProviderRefreshResult.AllFailed(
            providerResults = listOf(
                ProviderRefreshSummary(ProviderIds.OSCARWATCH, ProviderStatus.OK, 11, 0),
            ),
            retainedCatalogue = null,
            persistenceError = "No space left on device",
        )
        assertTrue(KepsRefreshWorker.shouldRetry(diskFull, 0))
        assertFalse(KepsRefreshWorker.shouldRetry(diskFull, 2))
    }
}
