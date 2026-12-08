// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.satellite.OrbitalElements
import kotlin.math.abs

/** How [CatalogueAggregator] picks the winning orbital element set when multiple providers carry the same satellite. */
enum class AggregationStrategy {
    /** Pick the valid element set with the most recent UTC epoch, tie-breaking by provider priority. */
    NEWEST_EPOCH,

    /** Pick the highest-priority enabled provider whose record is valid and not stale; otherwise fall back. */
    PROVIDER_PRIORITY,
}

/** Why a particular provider's record was chosen for a satellite in the aggregated catalogue. */
enum class SelectionReason {
    ONLY_PROVIDER,
    NEWEST_EPOCH,
    PRIORITY_TIE_BREAK,
    PREFERRED_PROVIDER,
    STALE_FALLBACK,
    EPOCH_REGRESSION_RETAINED,
    WITHDRAWAL_GRACE,
}

/** One provider's validated cached elements supplied as input to [CatalogueAggregator]. */
data class ProviderSnapshot(
    val providerId: String,
    val elements: List<OrbitalElements>,
    /**
     * True when this provider's latest attempt succeeded (200 or 304) so absences represent a complete upstream bulletin
     * rather than a failed download.
     */
    val refreshedSuccessfully: Boolean = true,
)

/** One deduplicated satellite in the aggregated catalogue, with full provenance and comparison metadata. */
data class AggregatedSatellite(
    val elements: OrbitalElements,
    val selectedProviderId: String,
    val selectionReason: SelectionReason,
    val epochMillis: Long,
    /** Raw display name supplied by each enabled provider that carried this satellite. */
    val providerNames: Map<String, String>,
    /** UTC epoch millis supplied by each enabled provider that carried this satellite. */
    val providerEpochs: Map<String, Long>,
    /** True when two providers share an epoch (<= 1 s) but disagree on orbital parameters beyond TLE rounding. */
    val hasParameterDiscrepancy: Boolean = false,
    /** When the satellite first disappeared from all successfully refreshed enabled providers, or null if present. */
    val withdrawnSinceMillis: Long? = null,
    /** True when an older candidate was refused in favour of retaining a newer previously selected epoch. */
    val epochRegressionPrevented: Boolean = false,
)

/** Summary statistics across the aggregated catalogue for UI summaries and Diagnostics. */
data class CatalogueStats(
    val totalUnique: Int,
    val commonToAllEnabled: Int,
    val uniqueByProvider: Map<String, Int>,
    val selectedByProvider: Map<String, Int>,
    val staleCount: Int,
    val discrepancyCount: Int,
    val withdrawnCount: Int,
)

/** Snapshot of the aggregated multi-provider catalogue. */
data class AggregatedCatalogue(
    val aggregatedAtMillis: Long,
    val strategy: AggregationStrategy,
    val enabledProviderIds: List<String>,
    val satellites: List<AggregatedSatellite>,
    val stats: CatalogueStats,
)

/**
 * Pure, deterministic O(n) multi-source orbital element aggregator keyed by numeric NORAD catalogue number (`catnum`).
 *
 * Rules enforced:
 *  - Union of valid satellites across all enabled providers with at most one record per `catnum` (FR-011, FR-012).
 *  - Complete element sets only: orbital parameters are never mixed across providers (FR-014).
 *  - Deterministic irrespective of snapshot or download completion order (FR-015).
 *  - Display name preference: uses the OscarWatch name (or [preferredNameLookup]) where available without altering any
 *    orbital parameters (FR-009).
 *  - Epoch regression protection when [allowEpochRegression] is false (FR-018).
 *  - Seven-day withdrawal grace period when a satellite vanishes from all successfully refreshed enabled providers
 *    (FR-031), while immediately dropping obviously deorbited satellites.
 */
object CatalogueAggregator {

    const val WITHDRAWAL_GRACE_DAYS = 7L
    private const val MILLIS_PER_DAY = 86_400_000L
    private const val SAME_EPOCH_TOLERANCE_MILLIS = 1_000L

    // Tolerances accommodating fixed-width TLE rounding (7-digit ecc, 5-sig-fig BSTAR, 4-decimal angles) vs JSON GP.
    private const val ANGLE_TOLERANCE_DEG = 1e-3
    private const val MEAN_MOTION_TOLERANCE = 1e-6
    private const val ECCENTRICITY_TOLERANCE = 1e-6
    private const val BSTAR_TOLERANCE = 1e-5

    fun aggregate(
        snapshots: List<ProviderSnapshot>,
        providerPriority: List<String>,
        strategy: AggregationStrategy,
        nowMillis: Long,
        previousCatalogue: AggregatedCatalogue? = null,
        allowEpochRegression: Boolean = false,
        staleAfterDays: Int = ElementAge.STALE_AFTER_DAYS,
        preferredNameProviderId: String = ProviderIds.OSCARWATCH,
        preferredNameLookup: (Int) -> String? = { null },
    ): AggregatedCatalogue {
        // Order enabled snapshots deterministically according to providerPriority, then providerId for any extras.
        val priorityRank = HashMap<String, Int>(providerPriority.size * 2)
        providerPriority.forEachIndexed { idx, id -> priorityRank[id] = idx }
        val orderedSnapshots = snapshots.sortedWith(
            compareBy<ProviderSnapshot>({ priorityRank[it.providerId] ?: Int.MAX_VALUE }, { it.providerId })
        )
        val enabledIds = orderedSnapshots.map { it.providerId }
        val enabledSet = enabledIds.toSet()

        // Step 1: O(n) grouping by catnum, deduplicating within each provider deterministically (newest valid epoch).
        val byCatnum = HashMap<Int, LinkedHashMap<String, OrbitalElements>>()
        for (snapshot in orderedSnapshots) {
            val perProvider = HashMap<Int, OrbitalElements>(snapshot.elements.size * 2)
            for (el in snapshot.elements) {
                val existing = perProvider[el.catnum]
                if (existing == null || el.epochMillis() > existing.epochMillis()) {
                    perProvider[el.catnum] = el
                }
            }
            for ((catnum, el) in perProvider) {
                byCatnum.getOrPut(catnum) { LinkedHashMap() }[snapshot.providerId] = el
            }
        }

        val previousByCatnum = previousCatalogue?.satellites?.associateBy { it.elements.catnum }.orEmpty()
        val allProvidersRefreshed = orderedSnapshots.isNotEmpty() && orderedSnapshots.all { it.refreshedSuccessfully }
        val staleThresholdMillis = staleAfterDays.toLong() * MILLIS_PER_DAY
        val graceMillis = WITHDRAWAL_GRACE_DAYS * MILLIS_PER_DAY

        val results = ArrayList<AggregatedSatellite>(byCatnum.size + previousByCatnum.size)

        // Step 2: Select winning element set per catnum present in enabled provider caches.
        for (catnum in byCatnum.keys.sorted()) {
            val candidates = byCatnum[catnum]!! // ordered by provider priority

            val providerNames = LinkedHashMap<String, String>(candidates.size)
            val providerEpochs = LinkedHashMap<String, Long>(candidates.size)
            for ((pid, el) in candidates) {
                providerNames[pid] = el.name
                providerEpochs[pid] = el.epochMillis()
            }

            val hasDiscrepancy = detectSameEpochDiscrepancy(candidates, providerEpochs)

            val (pickedProvider, pickedElement, initialReason) = selectCandidate(
                candidates = candidates,
                providerEpochs = providerEpochs,
                strategy = strategy,
                nowMillis = nowMillis,
                staleThresholdMillis = staleThresholdMillis,
            )

            val prev = previousByCatnum[catnum]
            val pickedEpoch = providerEpochs[pickedProvider]!!
            val keepPreviousForRegression = !allowEpochRegression &&
                prev != null &&
                prev.selectedProviderId in enabledSet &&
                prev.epochMillis > pickedEpoch &&
                !OrbitalDecay.isObviouslyDeorbited(prev.elements, nowMillis) &&
                !OrbitalElementValidator.isExpired(prev.elements, nowMillis)

            val winningProviderId: String
            val winningElements: OrbitalElements
            val winningEpoch: Long
            val winningReason: SelectionReason
            val regressionPrevented: Boolean
            if (keepPreviousForRegression) {
                winningProviderId = prev.selectedProviderId
                winningElements = prev.elements
                winningEpoch = prev.epochMillis
                winningReason = SelectionReason.EPOCH_REGRESSION_RETAINED
                regressionPrevented = true
            } else {
                winningProviderId = pickedProvider
                winningElements = pickedElement
                winningEpoch = pickedEpoch
                winningReason = initialReason
                regressionPrevented = false
            }

            val preferredName = resolveDisplayName(
                catnum = catnum,
                winningName = winningElements.name,
                providerNames = providerNames,
                preferredNameProviderId = preferredNameProviderId,
                preferredNameLookup = preferredNameLookup,
            )
            val finalElements = if (preferredName == winningElements.name) {
                winningElements
            } else {
                winningElements.copy(name = preferredName)
            }

            results.add(
                AggregatedSatellite(
                    elements = finalElements,
                    selectedProviderId = winningProviderId,
                    selectionReason = winningReason,
                    epochMillis = winningEpoch,
                    providerNames = providerNames,
                    providerEpochs = providerEpochs,
                    hasParameterDiscrepancy = hasDiscrepancy,
                    withdrawnSinceMillis = null,
                    epochRegressionPrevented = regressionPrevented,
                )
            )
        }

        // Step 3: Withdrawal grace period (FR-031) for satellites previously present but now absent from enabled caches.
        if (previousByCatnum.isNotEmpty()) {
            for (catnum in previousByCatnum.keys.sorted()) {
                if (catnum in byCatnum) continue
                val prev = previousByCatnum[catnum]!!
                // If the satellite's provider was explicitly disabled, remove it immediately.
                if (prev.selectedProviderId !in enabledSet) continue
                // Never retain obviously deorbited or expired (> 30d LEO / > 90d MEO/HEO/GEO) satellites.
                if (OrbitalDecay.isObviouslyDeorbited(prev.elements, nowMillis) ||
                    OrbitalElementValidator.isExpired(prev.elements, nowMillis)
                ) continue

                val withdrawnSince = if (allProvidersRefreshed) {
                    prev.withdrawnSinceMillis ?: nowMillis
                } else {
                    // At least one enabled provider failed to refresh; do not start withdrawal clock on a failure.
                    prev.withdrawnSinceMillis
                }
                if (withdrawnSince != null && nowMillis - withdrawnSince >= graceMillis) {
                    continue
                }

                results.add(
                    prev.copy(
                        selectionReason = if (withdrawnSince != null) SelectionReason.WITHDRAWAL_GRACE else prev.selectionReason,
                        withdrawnSinceMillis = withdrawnSince,
                    )
                )
            }
        }

        results.sortBy { it.elements.catnum }

        val stats = computeStats(
            satellites = results,
            enabledProviderIds = enabledIds,
            nowMillis = nowMillis,
        )

        return AggregatedCatalogue(
            aggregatedAtMillis = nowMillis,
            strategy = strategy,
            enabledProviderIds = enabledIds,
            satellites = results,
            stats = stats,
        )
    }

    /**
     * Recomputes [CatalogueStats] from [satellites] at [nowMillis] using the same membership and staleness rules as
     * [aggregate]. Used both during aggregation and after post-load decay filtering or offline diagnostics inspection.
     */
    fun computeStats(
        satellites: List<AggregatedSatellite>,
        enabledProviderIds: List<String>,
        nowMillis: Long,
    ): CatalogueStats {
        val enabledSet = enabledProviderIds.toSet()
        val selectedByProvider = LinkedHashMap<String, Int>().apply {
            for (id in enabledProviderIds) put(id, 0)
        }
        val uniqueByProvider = LinkedHashMap<String, Int>().apply {
            for (id in enabledProviderIds) put(id, 0)
        }
        var commonToAll = 0
        var staleCount = 0
        var discrepancyCount = 0
        var withdrawnCount = 0

        for (sat in satellites) {
            selectedByProvider[sat.selectedProviderId] = (selectedByProvider[sat.selectedProviderId] ?: 0) + 1
            if (ElementAge.staleDays(sat.epochMillis, nowMillis) != null) staleCount++
            if (sat.withdrawnSinceMillis != null) {
                withdrawnCount++
                continue
            }
            var presentCount = 0
            var onlyProvider: String? = null
            for (pid in sat.providerEpochs.keys) {
                if (pid in enabledSet) {
                    presentCount++
                    onlyProvider = pid
                }
            }
            if (enabledProviderIds.size > 1 && presentCount == enabledProviderIds.size) {
                commonToAll++
            }
            if (presentCount == 1 && onlyProvider != null) {
                uniqueByProvider[onlyProvider] = (uniqueByProvider[onlyProvider] ?: 0) + 1
            }
            if (sat.hasParameterDiscrepancy) {
                discrepancyCount++
            }
        }

        return CatalogueStats(
            totalUnique = satellites.size,
            commonToAllEnabled = commonToAll,
            uniqueByProvider = uniqueByProvider,
            selectedByProvider = selectedByProvider,
            staleCount = staleCount,
            discrepancyCount = discrepancyCount,
            withdrawnCount = withdrawnCount,
        )
    }

    private fun selectCandidate(
        candidates: LinkedHashMap<String, OrbitalElements>,
        providerEpochs: Map<String, Long>,
        strategy: AggregationStrategy,
        nowMillis: Long,
        staleThresholdMillis: Long,
    ): Triple<String, OrbitalElements, SelectionReason> {
        if (candidates.size == 1) {
            val entry = candidates.entries.first()
            return Triple(entry.key, entry.value, SelectionReason.ONLY_PROVIDER)
        }

        return when (strategy) {
            AggregationStrategy.NEWEST_EPOCH -> {
                var bestProvider = ""
                var bestElement: OrbitalElements? = null
                var bestEpoch = Long.MIN_VALUE
                var tied = false
                for ((pid, el) in candidates) {
                    val ep = providerEpochs[pid]!!
                    if (bestElement == null || ep > bestEpoch) {
                        bestProvider = pid
                        bestElement = el
                        bestEpoch = ep
                        tied = false
                    } else if (ep == bestEpoch) {
                        // candidates are already ordered by providerPriority, so the earlier one wins the tie.
                        tied = true
                    }
                }
                val reason = if (tied) SelectionReason.PRIORITY_TIE_BREAK else SelectionReason.NEWEST_EPOCH
                Triple(bestProvider, bestElement!!, reason)
            }

            AggregationStrategy.PROVIDER_PRIORITY -> {
                val firstEntry = candidates.entries.first()
                for ((index, entry) in candidates.entries.withIndex()) {
                    val ep = providerEpochs[entry.key]!!
                    val ageMillis = (nowMillis - ep).coerceAtLeast(0L)
                    if (ageMillis <= staleThresholdMillis) {
                        val reason = if (index == 0) SelectionReason.PREFERRED_PROVIDER else SelectionReason.STALE_FALLBACK
                        return Triple(entry.key, entry.value, reason)
                    }
                }
                // All candidates are stale: fall back to the highest-priority valid record so offline tracking continues.
                Triple(firstEntry.key, firstEntry.value, SelectionReason.PREFERRED_PROVIDER)
            }
        }
    }

    private fun resolveDisplayName(
        catnum: Int,
        winningName: String,
        providerNames: Map<String, String>,
        preferredNameProviderId: String,
        preferredNameLookup: (Int) -> String?,
    ): String {
        providerNames[preferredNameProviderId]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        preferredNameLookup(catnum)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return winningName
    }

    private fun detectSameEpochDiscrepancy(
        candidates: LinkedHashMap<String, OrbitalElements>,
        providerEpochs: Map<String, Long>,
    ): Boolean {
        if (candidates.size < 2) return false
        val list = candidates.entries.toList()
        for (i in 0 until list.size) {
            val epI = providerEpochs[list[i].key]!!
            val a = list[i].value
            for (j in i + 1 until list.size) {
                val epJ = providerEpochs[list[j].key]!!
                if (abs(epI - epJ) <= SAME_EPOCH_TOLERANCE_MILLIS && parametersDisagree(a, list[j].value)) {
                    return true
                }
            }
        }
        return false
    }

    private fun parametersDisagree(a: OrbitalElements, b: OrbitalElements): Boolean =
        abs(a.meanMotion - b.meanMotion) > MEAN_MOTION_TOLERANCE ||
            abs(a.eccentricity - b.eccentricity) > ECCENTRICITY_TOLERANCE ||
            abs(a.inclination - b.inclination) > ANGLE_TOLERANCE_DEG ||
            abs(a.raan - b.raan) > ANGLE_TOLERANCE_DEG ||
            abs(a.argPerigee - b.argPerigee) > ANGLE_TOLERANCE_DEG ||
            abs(a.meanAnomaly - b.meanAnomaly) > ANGLE_TOLERANCE_DEG ||
            abs(a.bstar - b.bstar) > BSTAR_TOLERANCE
}
