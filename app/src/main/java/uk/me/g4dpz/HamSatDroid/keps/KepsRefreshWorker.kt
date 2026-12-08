// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.keps

import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import uk.me.g4dpz.HamSatDroid.HamSatDroidApp
import uk.me.g4dpz.HamSatDroid.data.KepsDownloadPolicy
import uk.me.g4dpz.HamSatDroid.data.MultiProviderRefreshResult
import uk.me.g4dpz.HamSatDroid.data.SettingsRepository
import uk.me.g4dpz.HamSatDroid.data.SharedPreferencesStore
import uk.me.g4dpz.HamSatDroid.data.TransponderSyncResult
import uk.me.g4dpz.HamSatDroid.data.createAggregatedKepsRepository
import uk.me.g4dpz.HamSatDroid.data.createTransponderDatabaseRepository

/**
 * Downloads all enabled orbital element providers in the background on the configured schedule (see [KepsScheduler]).
 */
class KepsRefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val settings = (applicationContext as? HamSatDroidApp)?.settings
            ?: SettingsRepository(SharedPreferencesStore(applicationContext))
        if (!settings.kepsUpdateInterval.value.isAutomatic) return Result.success()

        val result = createAggregatedKepsRepository(applicationContext).refresh(respectPermanentBackoff = true)
        val workerResult = when (result) {
            is MultiProviderRefreshResult.Completed -> {
                Log.i(
                    TAG,
                    "Multi-provider refresh completed: ${result.catalogue.satellites.size} satellites " +
                        "(partialFailure=${result.anyProviderFailed}, run $runAttemptCount)",
                )
                Result.success()
            }
            is MultiProviderRefreshResult.AllFailed -> {
                val shouldRetry = shouldRetry(result, runAttemptCount)
                Log.w(TAG, "All providers failed (run $runAttemptCount, retry=$shouldRetry): ${result.providerResults}")
                if (shouldRetry) Result.retry() else Result.failure()
            }
        }

        // The transponder database rides along on the same schedule. Its own minimum-interval rule applies, so this is
        // cheap when it ran recently. A sync failure never affects the keps result; the old database is kept.
        val syncResult = createTransponderDatabaseRepository(applicationContext).sync()
        Log.i(TAG, "Transponder database sync: ${describe(syncResult)}")
        if (syncResult is TransponderSyncResult.Updated) {
            (applicationContext as? HamSatDroidApp)?.reloadTransponderDatabase()
        }

        return workerResult
    }

    private fun describe(result: TransponderSyncResult): String = when (result) {
        is TransponderSyncResult.Updated -> "updated ${result.count} satellites"
        is TransponderSyncResult.TooSoon -> "too soon, next allowed at ${result.nextAllowedAtMillis}"
        is TransponderSyncResult.Failed -> "failed: ${result.outcome}"
    }

    internal companion object {
        private const val TAG = "KepsRefreshWorker"

        /**
         * Retries only when under [KepsDownloadPolicy.MAX_ATTEMPTS] AND at least one failure was transient (or local
         * aggregate persistence failed transiently). Permanent refusals (HTTP 3xx/4xx, malformed/empty body) are never
         * retried automatically.
         */
        fun shouldRetry(result: MultiProviderRefreshResult.AllFailed, runAttemptCount: Int): Boolean {
            if (runAttemptCount + 1 >= KepsDownloadPolicy.MAX_ATTEMPTS) return false
            if (result.persistenceError != null) return true
            return result.providerResults.any { !it.isPermanentFailure }
        }
    }
}
