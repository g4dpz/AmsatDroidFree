// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import uk.me.g4dpz.HamSatDroid.domain.AggregatedCatalogue
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.CatalogueAggregator
import uk.me.g4dpz.HamSatDroid.domain.ElementAge
import uk.me.g4dpz.HamSatDroid.domain.OrbitalDecay
import uk.me.g4dpz.HamSatDroid.domain.OrbitalElementValidator
import uk.me.g4dpz.HamSatDroid.domain.ProviderSnapshot
import uk.me.g4dpz.HamSatDroid.domain.RejectedRecord
import uk.me.g4dpz.satellite.OrbitalElements
import uk.me.g4dpz.satellite.TLE
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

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
    /** True when the failure was a permanent refusal (HTTP 3xx/4xx, malformed/empty body, oversized) that must not be retried automatically. */
    val isPermanentFailure: Boolean = false,
)

/** Outcome of refreshing all enabled providers and publishing the aggregated catalogue. */
sealed interface MultiProviderRefreshResult {
    /** At least one provider succeeded (200 or 304) and an aggregated catalogue was published. */
    data class Completed(
        val catalogue: AggregatedCatalogue,
        val providerResults: List<ProviderRefreshSummary>,
        val anyProviderFailed: Boolean,
        /**
         * Monotonic aggregate write version captured inside `REFRESH_LOCK` when this catalogue was published. Required:
         * it decides whether the result can be shown as it is or the file must be read again, so leaving it out would
         * silently take the wrong path.
         */
        val aggregateVersion: Long,
        /**
         * The aggregate file's modification time, read inside `REFRESH_LOCK` straight after it was written, so it
         * belongs to this catalogue and not to a later write by another refresh. Null if there is no file.
         */
        val aggregateModifiedMillis: Long?,
    ) : MultiProviderRefreshResult

    /**
     * All enabled providers failed, or publishing the updated aggregate catalogue to storage failed; any previously
     * persisted aggregate catalogue was preserved intact.
     */
    data class AllFailed(
        val providerResults: List<ProviderRefreshSummary>,
        val retainedCatalogue: AggregatedCatalogue?,
        /** Non-null when providers succeeded but persisting the aggregate catalogue to disk failed transiently. */
        val persistenceError: String? = null,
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
     *
     * Returns `null` only when no aggregate catalogue has been stored yet (or the file is corrupt). If an aggregate
     * exists on disk but every entry has decayed or expired (`> 30d` LEO / `> 90d` MEO/HEO/GEO), returns an empty
     * [AggregatedCatalogue] rather than `null` so callers preserve the empty state instead of falling back to expired
     * legacy or bundled elements.
     */
    /** Monotonic version bumped inside [REFRESH_LOCK] on every persisted aggregate write or delete. */
    fun aggregateVersion(): Long = AGGREGATE_VERSION.get()

    /**
     * Runs [onCurrent] if [expected] is still the aggregate version, otherwise [onSuperseded], with aggregate writes
     * held off for the duration. A write holds `WRITE_LOCK` from replacing (or deleting) the file to bumping the
     * version, so the check and what follows cannot be split by one. That lock is held for the file operation only,
     * not for a download, so this does not wait for a refresh in flight. Keep [onCurrent] short.
     */
    internal fun <T> ifVersionIs(expected: Long, onCurrent: () -> T, onSuperseded: () -> T): T =
        synchronized(WRITE_LOCK) { if (AGGREGATE_VERSION.get() == expected) onCurrent() else onSuperseded() }

    /** A test seam: called inside the write lock after the file operation and before the version bump. */
    @Volatile
    internal var beforeVersionBump: (() -> Unit)? = null

    fun loadCatalogue(): AggregatedCatalogue? {
        val text = files.readTextOrNull(AggregatedKepsStore.AGGREGATE_FILE) ?: return null
        val stored = AggregatedKepsStore.decodeAggregate(text) ?: return null
        return filterActive(stored, clock())
    }

    private fun filterActive(stored: AggregatedCatalogue, now: Long): AggregatedCatalogue {
        val active = stored.satellites.filterNot {
            OrbitalDecay.isObviouslyDeorbited(it.elements, now) || OrbitalElementValidator.isExpired(it.elements, now)
        }
        return if (active.size == stored.satellites.size && stored.satellites.isNotEmpty()) {
            stored
        } else {
            stored.copy(
                satellites = active,
                stats = CatalogueAggregator.computeStats(
                    satellites = active,
                    enabledProviderIds = stored.enabledProviderIds,
                    nowMillis = now,
                ),
            )
        }
    }

    /**
     * Convenience helper returning ready-to-propagate [TLE]s from [loadCatalogue], or `null` only when no aggregate
     * catalogue is stored. An exhausted aggregate returns an empty list rather than `null`.
     */
    fun loadTles(): List<TLE>? {
        val catalogue = loadCatalogue() ?: return null
        return catalogue.satellites.mapNotNull { sat ->
            try {
                TLE.fromElements(sat.elements)
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }

    /** A catalogue with the version and file modification time captured with it, inside `REFRESH_LOCK`. */
    internal data class Reaggregated(val catalogue: AggregatedCatalogue?, val version: Long, val modifiedMillis: Long?)

    /**
     * [catalogue] as a reload would show it now: elements that have expired or decayed since it was built (a slow
     * refresh can cross the 30-day line while it runs) are left out, with a clock read at this moment.
     */
    fun activeNow(catalogue: AggregatedCatalogue): AggregatedCatalogue = filterActive(catalogue, clock())

    /** Timestamp of the persisted aggregate catalogue file, or null if none exists yet. */
    fun lastModifiedMillis(): Long? = files.lastModified(AggregatedKepsStore.AGGREGATE_FILE)

    /** Reads the last-known-good cache for a single provider, or null if never cached. */
    fun loadProviderCache(providerId: String): ProviderCache? =
        files.readTextOrNull(AggregatedKepsStore.providerFileName(providerId))
            ?.let(AggregatedKepsStore::decodeProviderCache)

    /** Reads all available provider caches keyed by provider ID, with their elements (for Diagnostics). */
    fun loadProviderCaches(): Map<String, ProviderCache> {
        val result = LinkedHashMap<String, ProviderCache>()
        for (provider in providers()) {
            loadProviderCache(provider.config.id)?.let { result[provider.config.id] = it }
        }
        return result
    }

    /** What each provider's cache says about its last fetch, without the elements; keyed by provider ID. */
    fun loadProviderMetadata(): Map<String, ProviderCacheMetadata> {
        val result = LinkedHashMap<String, ProviderCacheMetadata>()
        for (provider in providers()) {
            files.readTextOrNull(AggregatedKepsStore.providerFileName(provider.config.id))
                ?.let(AggregatedKepsStore::decodeProviderCacheMetadata)
                ?.let { result[provider.config.id] = it }
        }
        return result
    }

    /**
     * Re-aggregates from existing per-provider caches without downloading (FR-036).
     * Called when the user enables/disables providers, changes priority order, or switches aggregation strategy.
     *
     * When no enabled provider has ever cached any elements, the obsolete persisted aggregate is removed so
     * disabled-provider satellites cannot remain displayed. When enabled providers *do* have cached elements that have
     * all decayed or expired, an empty aggregate is persisted and returned so callers preserve the exhausted state
     * rather than falling back to bundled 2010 elements.
     */
    fun reaggregate(allowEpochRegression: Boolean = true): AggregatedCatalogue? =
        reaggregateWithVersion(allowEpochRegression).catalogue

    /**
     * Same as [reaggregate], also returning the [aggregateVersion] captured before releasing [REFRESH_LOCK] so callers
     * can avoid stale out-of-order UI publication without re-reading the file from disk on the uncontended path.
     */
    internal fun reaggregateWithVersion(allowEpochRegression: Boolean = true): Reaggregated =
        synchronized(REFRESH_LOCK) {
            val cfg = config()
            val now = clock()
            val caches = cfg.enabledProviderIds.associateWith { id -> loadProviderCache(id) }
            val anyEnabledHasStoredCache = caches.values.any { it != null && it.elements.isNotEmpty() }
            if (!anyEnabledHasStoredCache) {
                val version = synchronized(WRITE_LOCK) {
                    files.delete(AggregatedKepsStore.AGGREGATE_FILE)
                    beforeVersionBump?.invoke()
                    AGGREGATE_VERSION.incrementAndGet()
                }
                return@synchronized Reaggregated(null, version, null)
            }
            val snapshots = cfg.enabledProviderIds.map { id ->
                val elements = caches[id]?.elements.orEmpty()
                    .filterNot { OrbitalDecay.isObviouslyDeorbited(it, now) || OrbitalElementValidator.isExpired(it, now) }
                ProviderSnapshot(
                    providerId = id,
                    elements = elements,
                    refreshedSuccessfully = false,
                )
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
            val writeError = writeAggregate(aggregated)
            val result = if (writeError == null) aggregated else previous?.let { filterActive(it, now) }
            Reaggregated(result, AGGREGATE_VERSION.get(), files.lastModified(AggregatedKepsStore.AGGREGATE_FILE))
        }

    /**
     * Concurrently refreshes all enabled providers, updates each provider's independent cache atomically, and publishes
     * a new aggregated catalogue (FR-019..FR-031, FR-035).
     *
     * @param respectPermanentBackoff when true (used by background worker retries), skips network requests for
     *   providers that received a permanent refusal on the same endpoint within [KepsSource.MIN_DOWNLOAD_INTERVAL_MILLIS]
     */
    fun refresh(
        allowEpochRegression: Boolean = false,
        respectPermanentBackoff: Boolean = false,
    ): MultiProviderRefreshResult = synchronized(REFRESH_LOCK) {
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

        val skippedByPermanentBackoff = HashSet<String>()
        val providersToFetch = ArrayList<OrbitalDataProvider>(enabledProviders.size)
        for (provider in enabledProviders) {
            val id = provider.config.id
            val cache = existingCaches[id]
            val permanentAt = cache?.permanentFailureAtMillis
            val samePermanentEndpoint = cache?.permanentFailureEndpoint == provider.config.endpoint
            if (respectPermanentBackoff &&
                permanentAt != null &&
                samePermanentEndpoint &&
                now >= permanentAt &&
                now - permanentAt < KepsSource.MIN_DOWNLOAD_INTERVAL_MILLIS
            ) {
                skippedByPermanentBackoff.add(id)
            } else {
                providersToFetch.add(provider)
            }
        }

        // Concurrent retrieval of eligible enabled providers (FR-019)
        val fetchResults: Map<String, ProviderFetchResult> = if (providersToFetch.isEmpty()) {
            emptyMap()
        } else {
            fetchConcurrently(providersToFetch, existingCaches, now)
        }

        val summaries = ArrayList<ProviderRefreshSummary>(enabledProviders.size)
        val refreshedOkIds = HashSet<String>()
        val updatedCaches = LinkedHashMap<String, ProviderCache>()
        var anySucceeded = false
        var anyFailed = false

        for (provider in enabledProviders) {
            val id = provider.config.id
            val previousCache = existingCaches[id]
            if (id in skippedByPermanentBackoff) {
                anyFailed = true
                val retained = previousCache ?: ProviderCache(id, provider.config.endpoint)
                updatedCaches[id] = retained
                summaries.add(
                    ProviderRefreshSummary(
                        providerId = id,
                        status = ProviderStatus.FAILED,
                        validCount = retained.elements.size,
                        rejectedCount = retained.rejectedCount,
                        error = retained.lastError ?: "Permanent failure backoff active",
                        isPermanentFailure = true,
                    )
                )
                continue
            }
            val result = fetchResults[id]!!
            when (result) {
                is ProviderFetchResult.Updated -> {
                    anySucceeded = true
                    refreshedOkIds.add(id)
                    val mergedElements = mergeRetainingMalformed(
                        fresh = result.elements,
                        rejected = result.rejected,
                        previous = previousCache?.elements.orEmpty(),
                        nowMillis = now,
                    )
                    val cache = ProviderCache(
                        providerId = id,
                        endpoint = provider.config.endpoint,
                        detectedFormat = result.detectedFormat,
                        elements = mergedElements,
                        rejectedCount = result.rejected.size,
                        fetchedAtMillis = result.fetchedAtMillis,
                        validatedAtMillis = result.validatedAtMillis,
                        lastAttemptMillis = now,
                        etag = result.etag,
                        lastModified = result.lastModified,
                        lastStatus = ProviderStatus.OK,
                        lastError = null,
                        permanentFailureAtMillis = null,
                        permanentFailureEndpoint = null,
                    )
                    writeProviderCacheBestEffort(cache)
                    updatedCaches[id] = cache
                    summaries.add(
                        ProviderRefreshSummary(
                            providerId = id,
                            status = ProviderStatus.OK,
                            validCount = mergedElements.size,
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
                            permanentFailureAtMillis = null,
                            permanentFailureEndpoint = null,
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
                        // Server sent 304 despite having no local cache; treat as a permanent failure without losing anything.
                        anyFailed = true
                        val cache = (previousCache ?: ProviderCache(id, provider.config.endpoint)).copy(
                            endpoint = provider.config.endpoint,
                            lastAttemptMillis = now,
                            lastStatus = ProviderStatus.FAILED,
                            lastError = "HTTP 304 Not Modified without a cached copy",
                            permanentFailureAtMillis = now,
                            permanentFailureEndpoint = provider.config.endpoint,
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
                                isPermanentFailure = true,
                            )
                        )
                    }
                }

                is ProviderFetchResult.Failed -> {
                    anyFailed = true
                    val isPermanent = result.outcome is DownloadOutcome.Permanent
                    val reason = when (val o = result.outcome) {
                        is DownloadOutcome.Transient -> o.reason
                        is DownloadOutcome.Permanent -> o.reason
                        DownloadOutcome.Success, DownloadOutcome.NotModified -> "Unknown error"
                    }
                    // Retain last-known-good elements, HTTP validators, and the endpoint they came from (FR-006, FR-026, FR-030)
                    // so changing the endpoint URL and failing never sends old validators to the new endpoint.
                    val hasCachedElements = previousCache != null && previousCache.elements.isNotEmpty()
                    val preservedEndpoint = if (hasCachedElements) previousCache.endpoint else provider.config.endpoint
                    val retained = (previousCache ?: ProviderCache(id, provider.config.endpoint)).copy(
                        endpoint = preservedEndpoint,
                        lastAttemptMillis = now,
                        lastStatus = ProviderStatus.FAILED,
                        lastError = reason,
                        permanentFailureAtMillis = if (isPermanent) now else previousCache?.permanentFailureAtMillis,
                        permanentFailureEndpoint = if (isPermanent) provider.config.endpoint else previousCache?.permanentFailureEndpoint,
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
                            isPermanentFailure = isPermanent,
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
                .filterNot { OrbitalDecay.isObviouslyDeorbited(it, now) || OrbitalElementValidator.isExpired(it, now) }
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

        val writeError = writeAggregate(aggregated)
        if (writeError != null) {
            return@synchronized MultiProviderRefreshResult.AllFailed(
                providerResults = summaries,
                retainedCatalogue = previousAggregate,
                persistenceError = "Could not save orbital data: ${writeError.message ?: writeError.javaClass.simpleName}",
            )
        }

        MultiProviderRefreshResult.Completed(
            catalogue = aggregated,
            providerResults = summaries,
            anyProviderFailed = anyFailed,
            aggregateVersion = AGGREGATE_VERSION.get(),
            aggregateModifiedMillis = files.lastModified(AggregatedKepsStore.AGGREGATE_FILE),
        )
    }

    /**
     * Merges a provider's freshly validated elements with last-known-good cached elements for any identifiable satellite
     * whose replacement record in this bulletin was malformed (FR-006, FR-014). Explicitly deorbited records and
     * genuinely absent satellites are not retained here (absences are handled by the aggregator's withdrawal grace).
     */
    private fun mergeRetainingMalformed(
        fresh: List<OrbitalElements>,
        rejected: List<RejectedRecord>,
        previous: List<OrbitalElements>,
        nowMillis: Long,
    ): List<OrbitalElements> {
        if (rejected.isEmpty() || previous.isEmpty()) return fresh
        val malformedCatnums = HashSet<Int>()
        for (rec in rejected) {
            if (!rec.isDeorbited && !rec.isExpired && rec.catnum != null) malformedCatnums.add(rec.catnum)
        }
        if (malformedCatnums.isEmpty()) return fresh

        val presentCatnums = HashSet<Int>(fresh.size * 2)
        for (el in fresh) presentCatnums.add(el.catnum)

        val merged = ArrayList<OrbitalElements>(fresh.size + malformedCatnums.size)
        merged.addAll(fresh)
        for (prev in previous) {
            if (prev.catnum in malformedCatnums &&
                prev.catnum !in presentCatnums &&
                !OrbitalDecay.isObviouslyDeorbited(prev, nowMillis) &&
                !OrbitalElementValidator.isExpired(prev, nowMillis)
            ) {
                merged.add(prev)
                presentCatnums.add(prev.catnum)
            }
        }
        return merged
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

    private fun writeAggregate(catalogue: AggregatedCatalogue): IOException? = try {
        val text = AggregatedKepsStore.encodeAggregate(catalogue)
        synchronized(WRITE_LOCK) {
            files.writeTextAtomic(AggregatedKepsStore.AGGREGATE_FILE, text)
            beforeVersionBump?.invoke()
            AGGREGATE_VERSION.incrementAndGet()
        }
        null
    } catch (e: IOException) {
        // Leave previous persisted aggregate intact on disk and let the caller report the failure.
        e
    }

    companion object {
        /** Prevents overlapping scheduled and manual multi-provider updates (FR-035). */
        private val REFRESH_LOCK = Any()
        /** Monotonic counter bumped inside [WRITE_LOCK] (and so [REFRESH_LOCK]) whenever `keps_aggregate.json` is written or deleted. */
        private val AGGREGATE_VERSION = AtomicLong(0L)
        /** Held only from an aggregate file write or delete to the version bump, never across a download. */
        private val WRITE_LOCK = Any()
    }
}
