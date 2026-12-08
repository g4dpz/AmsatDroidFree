// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import uk.me.g4dpz.HamSatDroid.domain.AggregatedCatalogue
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.CatalogueAggregator
import uk.me.g4dpz.HamSatDroid.domain.ElementAge
import uk.me.g4dpz.HamSatDroid.domain.OrbitalDecay
import uk.me.g4dpz.HamSatDroid.domain.ProviderSnapshot
import uk.me.g4dpz.satellite.TLE
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Snapshot of multi-provider configuration read by [AggregatedKepsRepository] on each refresh or re-aggregation. */
data class AggregationConfig(
    val enabledProviderIds: List<String>,
    val providerPriority: List<String>,
    val strategy: AggregationStrategy = AggregationStrategy.NEWEST_EPOCH,
    val staleAfterDays: Int = ElementAge.STALE_AFTER_DAYS,
)

/** Per-provider outcome summary produced by a multi-provider refresh. */
data class ProviderRefreshSummary(
    val providerId: String,
    val status: ProviderStatus,
    val validCount: Int,
    val rejectedCount: Int,
    val error: String? = null,
)

/** Outcome of refreshing all enabled providers and publishing the aggregated catalogue. */
sealed interface MultiProviderRefreshResult {
    /** At least one provider succeeded (200 or 304) and an aggregated catalogue was published. */
    data class Completed(
        val catalogue: AggregatedCatalogue,
        val providerResults: List<ProviderRefreshSummary>,
        val anyProviderFailed: Boolean,
    ) : MultiProviderRefreshResult

    /** All enabled providers failed; any previously persisted aggregate catalogue and provider caches were preserved. */
    data class AllFailed(
        val providerResults: List<ProviderRefreshSummary>,
        val retainedCatalogue: AggregatedCatalogue?,
    ) : MultiProviderRefreshResult
}

/**
 * Coordinates concurrent multi-provider orbital element downloads, independent per-provider caches, deterministic
 * aggregation via [CatalogueAggregator], and atomic persistence of the resulting catalogue.
 *
 * Guarantees:
 *  - Concurrent provider downloads with independent failure isolation (FR-019, FR-020).
 *  - Conditional HTTP caching (`ETag`/`Last-Modified`/`HTTP 304`) per provider (FR-021, FR-026).
 *  - Atomic per-provider cache updates and atomic aggregate catalogue publication (FR-027, FR-028).
 *  - Full offline operation from persisted caches; total failure preserves all existing data (FR-029, FR-030).
 *  - Single-flight lock preventing overlapping scheduled and manual updates (FR-035).
 *  - Immediate cache-only re-aggregation on configuration changes (FR-036).
 */
class AggregatedKepsRepository(
    private val files: FileStore,
    private val providers: () -> List<OrbitalDataProvider>,
    private val config: () -> AggregationConfig,
    private val clock: () -> Long = System::currentTimeMillis,
    private val preferredNameLookup: (Int) -> String? = { null },
) {

    /**
     * Loads the persisted aggregated catalogue without network access (FR-027, FR-029).
     * Drops entries that have obviously deorbited since last aggregation unless every entry has decayed.
     */
    fun loadCatalogue(): AggregatedCatalogue? {
        val text = files.readTextOrNull(AggregatedKepsStore.AGGREGATE_FILE) ?: return null
        val stored = AggregatedKepsStore.decodeAggregate(text) ?: return null
        if (stored.satellites.isEmpty()) return null
        val now = clock()
        val active = stored.satellites.filterNot { OrbitalDecay.isObviouslyDeorbited(it.elements, now) }
        return if (active.isEmpty() || active.size == stored.satellites.size) {
            stored
        } else {
            stored.copy(
                satellites = active,
                stats = stored.stats.copy(totalUnique = active.size),
            )
        }
    }

    /** Convenience helper returning ready-to-propagate [TLE]s from [loadCatalogue], or null if none is stored. */
    fun loadTles(): List<TLE>? {
        val catalogue = loadCatalogue() ?: return null
        val tles = catalogue.satellites.mapNotNull { sat ->
            try {
                TLE.fromElements(sat.elements)
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        return tles.takeIf { it.isNotEmpty() }
    }

    /** Timestamp of the persisted aggregate catalogue file, or null if none exists yet. */
    fun lastModifiedMillis(): Long? = files.lastModified(AggregatedKepsStore.AGGREGATE_FILE)

    /** Reads the last-known-good cache for a single provider, or null if never cached. */
    fun loadProviderCache(providerId: String): ProviderCache? =
        files.readTextOrNull(AggregatedKepsStore.providerFileName(providerId))
            ?.let(AggregatedKepsStore::decodeProviderCache)

    /** Reads all available provider caches keyed by provider ID (for Diagnostics). */
    fun loadProviderCaches(): Map<String, ProviderCache> {
        val result = LinkedHashMap<String, ProviderCache>()
        for (provider in providers()) {
            loadProviderCache(provider.config.id)?.let { result[provider.config.id] = it }
        }
        return result
    }

    /**
     * Re-aggregates from existing per-provider caches without downloading (FR-036).
     * Called when the user enables/disables providers, changes priority order, or switches aggregation strategy.
     */
    fun reaggregate(allowEpochRegression: Boolean = true): AggregatedCatalogue? = synchronized(REFRESH_LOCK) {
        val cfg = config()
        val now = clock()
        val snapshots = buildSnapshotsFromCaches(cfg.enabledProviderIds, refreshedIds = emptySet())
        if (snapshots.all { it.elements.isEmpty() }) {
            return@synchronized loadCatalogue()
        }
        val previous = files.readTextOrNull(AggregatedKepsStore.AGGREGATE_FILE)
            ?.let(AggregatedKepsStore::decodeAggregate)
        val aggregated = CatalogueAggregator.aggregate(
            snapshots = snapshots,
            providerPriority = cfg.providerPriority,
            strategy = cfg.strategy,
            nowMillis = now,
            previousCatalogue = previous,
            allowEpochRegression = allowEpochRegression,
            staleAfterDays = cfg.staleAfterDays,
            preferredNameLookup = preferredNameLookup,
        )
        if (aggregated.satellites.isNotEmpty()) {
            writeAggregateBestEffort(aggregated)
            aggregated
        } else {
            previous
        }
    }

    /**
     * Concurrently refreshes all enabled providers, updates each provider's independent cache atomically, and publishes
     * a new aggregated catalogue (FR-019..FR-031, FR-035).
     */
    fun refresh(allowEpochRegression: Boolean = false): MultiProviderRefreshResult = synchronized(REFRESH_LOCK) {
        val now = clock()
        val cfg = config()
        val allProviders = providers().associateBy { it.config.id }
        val enabledProviders = cfg.enabledProviderIds.mapNotNull { allProviders[it] }
        if (enabledProviders.isEmpty()) {
            return@synchronized MultiProviderRefreshResult.AllFailed(emptyList(), loadCatalogue())
        }

        val existingCaches = enabledProviders.associate { p ->
            p.config.id to loadProviderCache(p.config.id)
        }

        // Concurrent retrieval of enabled providers (FR-019)
        val fetchResults: Map<String, ProviderFetchResult> = fetchConcurrently(enabledProviders, existingCaches, now)

        val summaries = ArrayList<ProviderRefreshSummary>(enabledProviders.size)
        val refreshedOkIds = HashSet<String>()
        val updatedCaches = LinkedHashMap<String, ProviderCache>()
        var anySucceeded = false
        var anyFailed = false

        for (provider in enabledProviders) {
            val id = provider.config.id
            val previousCache = existingCaches[id]
            val result = fetchResults[id]!!
            when (result) {
                is ProviderFetchResult.Updated -> {
                    anySucceeded = true
                    refreshedOkIds.add(id)
                    val cache = ProviderCache(
                        providerId = id,
                        endpoint = provider.config.endpoint,
                        detectedFormat = result.detectedFormat,
                        elements = result.elements,
                        rejectedCount = result.rejected.size,
                        fetchedAtMillis = result.fetchedAtMillis,
                        validatedAtMillis = result.validatedAtMillis,
                        lastAttemptMillis = now,
                        etag = result.etag,
                        lastModified = result.lastModified,
                        lastStatus = ProviderStatus.OK,
                        lastError = null,
                    )
                    writeProviderCacheBestEffort(cache)
                    updatedCaches[id] = cache
                    summaries.add(
                        ProviderRefreshSummary(
                            providerId = id,
                            status = ProviderStatus.OK,
                            validCount = result.elements.size,
                            rejectedCount = result.rejected.size,
                        )
                    )
                }

                is ProviderFetchResult.NotModified -> {
                    if (previousCache != null && previousCache.elements.isNotEmpty()) {
                        anySucceeded = true
                        refreshedOkIds.add(id)
                        val cache = previousCache.copy(
                            endpoint = provider.config.endpoint,
                            lastAttemptMillis = now,
                            etag = result.etag ?: previousCache.etag,
                            lastModified = result.lastModified ?: previousCache.lastModified,
                            lastStatus = ProviderStatus.NOT_MODIFIED,
                            lastError = null,
                        )
                        writeProviderCacheBestEffort(cache)
                        updatedCaches[id] = cache
                        summaries.add(
                            ProviderRefreshSummary(
                                providerId = id,
                                status = ProviderStatus.NOT_MODIFIED,
                                validCount = cache.elements.size,
                                rejectedCount = cache.rejectedCount,
                            )
                        )
                    } else {
                        // Server sent 304 despite having no local cache; treat as a failure without losing anything.
                        anyFailed = true
                        val cache = (previousCache ?: ProviderCache(id, provider.config.endpoint)).copy(
                            lastAttemptMillis = now,
                            lastStatus = ProviderStatus.FAILED,
                            lastError = "HTTP 304 Not Modified without a cached copy",
                        )
                        writeProviderCacheBestEffort(cache)
                        updatedCaches[id] = cache
                        summaries.add(
                            ProviderRefreshSummary(
                                providerId = id,
                                status = ProviderStatus.FAILED,
                                validCount = 0,
                                rejectedCount = 0,
                                error = cache.lastError,
                            )
                        )
                    }
                }

                is ProviderFetchResult.Failed -> {
                    anyFailed = true
                    val reason = when (val o = result.outcome) {
                        is DownloadOutcome.Transient -> o.reason
                        is DownloadOutcome.Permanent -> o.reason
                        DownloadOutcome.Success, DownloadOutcome.NotModified -> "Unknown error"
                    }
                    // Retain last-known-good elements and HTTP validators on failure (FR-006, FR-026, FR-030).
                    val retained = (previousCache ?: ProviderCache(id, provider.config.endpoint)).copy(
                        endpoint = provider.config.endpoint,
                        lastAttemptMillis = now,
                        lastStatus = ProviderStatus.FAILED,
                        lastError = reason,
                    )
                    writeProviderCacheBestEffort(retained)
                    updatedCaches[id] = retained
                    summaries.add(
                        ProviderRefreshSummary(
                            providerId = id,
                            status = ProviderStatus.FAILED,
                            validCount = retained.elements.size,
                            rejectedCount = retained.rejectedCount,
                            error = reason,
                        )
                    )
                }
            }
        }

        val previousAggregate = files.readTextOrNull(AggregatedKepsStore.AGGREGATE_FILE)
            ?.let(AggregatedKepsStore::decodeAggregate)

        if (!anySucceeded) {
            return@synchronized MultiProviderRefreshResult.AllFailed(
                providerResults = summaries,
                retainedCatalogue = previousAggregate,
            )
        }

        val snapshots = enabledProviders.map { provider ->
            val id = provider.config.id
            val cache = updatedCaches[id]
            val activeElements = cache?.elements.orEmpty()
                .filterNot { OrbitalDecay.isObviouslyDeorbited(it, now) }
            ProviderSnapshot(
                providerId = id,
                elements = activeElements,
                refreshedSuccessfully = id in refreshedOkIds,
            )
        }

        val aggregated = CatalogueAggregator.aggregate(
            snapshots = snapshots,
            providerPriority = cfg.providerPriority,
            strategy = cfg.strategy,
            nowMillis = now,
            previousCatalogue = previousAggregate,
            allowEpochRegression = allowEpochRegression,
            staleAfterDays = cfg.staleAfterDays,
            preferredNameLookup = preferredNameLookup,
        )

        if (aggregated.satellites.isEmpty()) {
            return@synchronized MultiProviderRefreshResult.AllFailed(
                providerResults = summaries,
                retainedCatalogue = previousAggregate,
            )
        }

        writeAggregateBestEffort(aggregated)
        MultiProviderRefreshResult.Completed(
            catalogue = aggregated,
            providerResults = summaries,
            anyProviderFailed = anyFailed,
        )
    }

    private fun fetchConcurrently(
        enabledProviders: List<OrbitalDataProvider>,
        existingCaches: Map<String, ProviderCache?>,
        now: Long,
    ): Map<String, ProviderFetchResult> {
        if (enabledProviders.size == 1) {
            val p = enabledProviders.single()
            val cache = existingCaches[p.config.id]
            val sameEndpoint = cache != null && cache.endpoint == p.config.endpoint
            val result = p.fetch(
                cachedEtag = if (sameEndpoint) cache.etag else null,
                cachedLastModified = if (sameEndpoint) cache.lastModified else null,
                nowMillis = now,
            )
            return mapOf(p.config.id to result)
        }

        val executor = Executors.newFixedThreadPool(enabledProviders.size)
        return try {
            val futures = enabledProviders.associate { p ->
                val cache = existingCaches[p.config.id]
                val sameEndpoint = cache != null && cache.endpoint == p.config.endpoint
                p.config.id to executor.submit(
                    Callable {
                        p.fetch(
                            cachedEtag = if (sameEndpoint) cache.etag else null,
                            cachedLastModified = if (sameEndpoint) cache.lastModified else null,
                            nowMillis = now,
                        )
                    }
                )
            }
            val results = LinkedHashMap<String, ProviderFetchResult>(futures.size)
            for ((id, future) in futures) {
                results[id] = try {
                    future.get()
                } catch (e: Exception) {
                    val cause = e.cause ?: e
                    ProviderFetchResult.Failed(
                        outcome = KepsDownloadPolicy.classifyNetworkFailure(cause.message ?: cause.javaClass.simpleName),
                        answered = false,
                        attemptedAtMillis = now,
                    )
                }
            }
            results
        } finally {
            executor.shutdown()
        }
    }

    private fun buildSnapshotsFromCaches(
        enabledProviderIds: List<String>,
        refreshedIds: Set<String>,
    ): List<ProviderSnapshot> {
        val now = clock()
        return enabledProviderIds.map { id ->
            val elements = loadProviderCache(id)?.elements.orEmpty()
                .filterNot { OrbitalDecay.isObviouslyDeorbited(it, now) }
            ProviderSnapshot(
                providerId = id,
                elements = elements,
                refreshedSuccessfully = id in refreshedIds,
            )
        }
    }

    private fun writeProviderCacheBestEffort(cache: ProviderCache) {
        try {
            files.writeTextAtomic(
                AggregatedKepsStore.providerFileName(cache.providerId),
                AggregatedKepsStore.encodeProviderCache(cache),
            )
        } catch (e: IOException) {
            // Keep running with in-memory data if storage write fails transiently.
        }
    }

    private fun writeAggregateBestEffort(catalogue: AggregatedCatalogue) {
        try {
            files.writeTextAtomic(
                AggregatedKepsStore.AGGREGATE_FILE,
                AggregatedKepsStore.encodeAggregate(catalogue),
            )
        } catch (e: IOException) {
            // Leave previous persisted aggregate intact on disk.
        }
    }

    companion object {
        /** Prevents overlapping scheduled and manual multi-provider updates (FR-035). */
        private val REFRESH_LOCK = Any()
    }
}
