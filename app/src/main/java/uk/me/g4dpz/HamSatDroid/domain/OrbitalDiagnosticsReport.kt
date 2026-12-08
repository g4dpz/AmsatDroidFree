// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.json.JSONArray
import org.json.JSONObject
import uk.me.g4dpz.HamSatDroid.data.AggregationConfig
import uk.me.g4dpz.HamSatDroid.data.OrbitalProviderConfig
import uk.me.g4dpz.HamSatDroid.data.ProviderCache
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import kotlin.math.abs

/** Diagnostics summary for a single configured orbital data provider (Section 13.1). */
data class ProviderDiagnostic(
    val providerId: String,
    val displayName: String,
    val endpoint: String,
    val enabled: Boolean,
    val lastAttemptMillis: Long?,
    val lastSuccessMillis: Long?,
    val validCount: Int,
    val rejectedCount: Int,
    val selectedCount: Int,
    val status: ProviderStatus,
    val lastError: String?,
)

/** Per-satellite cross-provider comparison row (Section 13.3). */
data class SatelliteComparison(
    val catnum: Int,
    val displayName: String,
    val selectedProviderId: String,
    val selectionReason: SelectionReason,
    val epochMillis: Long,
    val ageDays: Int,
    val isStale: Boolean,
    val providerNames: Map<String, String>,
    val providerEpochs: Map<String, Long>,
    /** Difference in milliseconds between the newest and oldest provider epoch for this satellite (0 if <= 1 provider). */
    val epochSpreadMillis: Long,
    val hasParameterDiscrepancy: Boolean,
    val epochRegressionPrevented: Boolean,
    val withdrawnSinceMillis: Long?,
)

/** Complete snapshot rendered by the Orbital Data Diagnostics screen and exported on user request (Section 13). */
data class DiagnosticsSnapshot(
    val generatedAtMillis: Long,
    val strategy: AggregationStrategy,
    val enabledProviderIds: List<String>,
    val providers: List<ProviderDiagnostic>,
    val catalogueStats: CatalogueStats?,
    val satellites: List<SatelliteComparison>,
)

/**
 * Pure builder and privacy-safe plain-text / JSON exporter for orbital data diagnostics (Section 13).
 *
 * Reports contain only public orbital-element metadata, provider counts, and aggregation outcomes — never user
 * location, Maidenhead locator, callsign, device identifiers, or credentials (Section 13.4).
 */
object OrbitalDiagnosticsReport {

    private val URL_IN_TEXT = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val USERINFO_FALLBACK = Regex("""(https?://)[^/@\s]+@""", RegexOption.IGNORE_CASE)
    private val QUERY_OR_FRAGMENT = Regex("""[?#].*$""")
    private val AUTH_HEADER = Regex("""(Authorization\s*:\s*(?:Bearer|Basic)\s+)\S+""", RegexOption.IGNORE_CASE)
    private const val TRAILING_PUNCT = ".,;:)]}"

    /**
     * Strips user-info credentials, query parameters, and fragments from a URL so shared diagnostics cannot leak
     * tokens or passwords embedded in a configurable endpoint.
     */
    fun sanitizeEndpoint(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        return try {
            val uri = URI(trimmed)
            if (uri.scheme != null && uri.host != null) {
                URI(uri.scheme, null, uri.host, uri.port, uri.path, null, null).toASCIIString()
            } else {
                sanitizeUrlFallback(trimmed)
            }
        } catch (e: URISyntaxException) {
            sanitizeUrlFallback(trimmed)
        }
    }

    private fun sanitizeUrlFallback(url: String): String =
        url.replace(USERINFO_FALLBACK, "$1").replace(QUERY_OR_FRAGMENT, "")

    /** Sanitizes URLs and Authorization header values that may appear inside provider error strings. */
    fun sanitizeError(raw: String?): String? {
        if (raw == null) return null
        val urlsRedacted = URL_IN_TEXT.replace(raw) { match ->
            var token = match.value
            var suffix = ""
            while (token.isNotEmpty() && token.last() in TRAILING_PUNCT) {
                suffix = token.last() + suffix
                token = token.dropLast(1)
            }
            sanitizeEndpoint(token) + suffix
        }
        return urlsRedacted.replace(AUTH_HEADER, "$1<redacted>")
    }

    fun build(
        catalogue: AggregatedCatalogue?,
        providerCaches: Map<String, ProviderCache>,
        providerConfigs: List<OrbitalProviderConfig>,
        config: AggregationConfig,
        nowMillis: Long,
    ): DiagnosticsSnapshot {
        val enabledSet = config.enabledProviderIds.toSet()
        val liveStats = catalogue?.let {
            CatalogueAggregator.computeStats(
                satellites = it.satellites,
                enabledProviderIds = it.enabledProviderIds,
                nowMillis = nowMillis,
            )
        }
        val selectedByProvider = liveStats?.selectedByProvider.orEmpty()

        val providers = providerConfigs.map { cfg ->
            val cache = providerCaches[cfg.id]
            ProviderDiagnostic(
                providerId = cfg.id,
                displayName = cfg.displayName,
                endpoint = sanitizeEndpoint(cache?.endpoint ?: cfg.endpoint),
                enabled = cfg.id in enabledSet,
                lastAttemptMillis = cache?.lastAttemptMillis,
                lastSuccessMillis = cache?.fetchedAtMillis,
                validCount = cache?.elements?.size ?: 0,
                rejectedCount = cache?.rejectedCount ?: 0,
                selectedCount = selectedByProvider[cfg.id] ?: 0,
                status = cache?.lastStatus ?: ProviderStatus.NEVER,
                lastError = sanitizeError(cache?.lastError),
            )
        }

        val satellites = catalogue?.satellites.orEmpty()
            .map { sat ->
                val epochs = sat.providerEpochs.values
                val spread = if (epochs.size >= 2) (epochs.max() - epochs.min()) else 0L
                val ageDays = ElementAge.ageDays(sat.epochMillis, nowMillis)
                SatelliteComparison(
                    catnum = sat.elements.catnum,
                    displayName = sat.elements.name,
                    selectedProviderId = sat.selectedProviderId,
                    selectionReason = sat.selectionReason,
                    epochMillis = sat.epochMillis,
                    ageDays = ageDays,
                    isStale = ElementAge.staleDays(sat.epochMillis, nowMillis) != null,
                    providerNames = sat.providerNames,
                    providerEpochs = sat.providerEpochs,
                    epochSpreadMillis = spread,
                    hasParameterDiscrepancy = sat.hasParameterDiscrepancy,
                    epochRegressionPrevented = sat.epochRegressionPrevented,
                    withdrawnSinceMillis = sat.withdrawnSinceMillis,
                )
            }
            .sortedWith(SatelliteOrder.byName { it.displayName })

        return DiagnosticsSnapshot(
            generatedAtMillis = nowMillis,
            strategy = config.strategy,
            enabledProviderIds = config.enabledProviderIds,
            providers = providers,
            catalogueStats = liveStats,
            satellites = satellites,
        )
    }

    /** Formats a millisecond delta between two provider epochs into a concise readable string. */
    fun formatEpochDelta(deltaMillis: Long): String {
        val totalSeconds = abs(deltaMillis) / 1_000L
        return when {
            totalSeconds < 60L -> "${totalSeconds}s"
            totalSeconds < 3_600L -> {
                val mins = totalSeconds / 60L
                val secs = totalSeconds % 60L
                if (secs == 0L) "${mins}m" else "${mins}m ${secs}s"
            }
            totalSeconds < 86_400L -> {
                val hours = totalSeconds / 3_600L
                val mins = (totalSeconds % 3_600L) / 60L
                if (mins == 0L) "${hours}h" else "${hours}h ${mins}m"
            }
            else -> {
                val days = totalSeconds / 86_400L
                val hours = (totalSeconds % 86_400L) / 3_600L
                if (hours == 0L) "${days}d" else "${days}d ${hours}h"
            }
        }
    }

    /** Privacy-safe plain-text diagnostic report suitable for manual sharing (Section 13.4). */
    fun formatPlainText(snapshot: DiagnosticsSnapshot, appVersion: String): String = buildString {
        appendLine("AmsatDroid Orbital Data Diagnostics")
        appendLine("App version: $appVersion")
        appendLine("Generated (UTC): ${Instant.ofEpochMilli(snapshot.generatedAtMillis)}")
        appendLine("Strategy: ${snapshot.strategy.name}")
        appendLine("Enabled providers: ${snapshot.enabledProviderIds.joinToString(", ")}")
        appendLine()
        appendLine("Providers:")
        for (p in snapshot.providers) {
            appendLine("- ${p.displayName} (${p.providerId}) [enabled=${p.enabled}, status=${p.status}]")
            appendLine("  Endpoint: ${p.endpoint}")
            appendLine("  Valid: ${p.validCount}, Rejected: ${p.rejectedCount}, Selected: ${p.selectedCount}")
            appendLine("  Last attempt: ${p.lastAttemptMillis?.let { Instant.ofEpochMilli(it).toString() } ?: "never"}")
            appendLine("  Last success: ${p.lastSuccessMillis?.let { Instant.ofEpochMilli(it).toString() } ?: "never"}")
            p.lastError?.let { appendLine("  Last error: $it") }
        }
        snapshot.catalogueStats?.let { st ->
            appendLine()
            appendLine("Catalogue:")
            appendLine("- Total unique satellites: ${st.totalUnique}")
            appendLine("- Common to all enabled: ${st.commonToAllEnabled}")
            appendLine("- Unique by provider: ${st.uniqueByProvider.entries.joinToString(", ") { "${it.key}=${it.value}" }}")
            appendLine("- Selected by provider: ${st.selectedByProvider.entries.joinToString(", ") { "${it.key}=${it.value}" }}")
            appendLine("- Stale (> ${ElementAge.STALE_AFTER_DAYS}d): ${st.staleCount}")
            appendLine("- Same-epoch discrepancies: ${st.discrepancyCount}")
            appendLine("- In withdrawal grace: ${st.withdrawnCount}")
        }
        val flagged = snapshot.satellites.filter { it.hasParameterDiscrepancy || it.isStale || it.epochRegressionPrevented }
        if (flagged.isNotEmpty()) {
            appendLine()
            appendLine("Flagged satellites (${flagged.size}):")
            for (s in flagged) {
                val flags = buildList {
                    if (s.hasParameterDiscrepancy) add("DISCREPANCY")
                    if (s.isStale) add("STALE(${s.ageDays}d)")
                    if (s.epochRegressionPrevented) add("REGRESSION_PREVENTED")
                }.joinToString(",")
                appendLine("- ${s.catnum} ${s.displayName}: ${s.selectedProviderId} (${s.selectionReason}) [$flags]")
            }
        }
    }

    /** Privacy-safe JSON diagnostic report suitable for manual sharing (Section 13.4). */
    fun formatJson(snapshot: DiagnosticsSnapshot, appVersion: String): String {
        val providersArr = JSONArray()
        for (p in snapshot.providers) {
            providersArr.put(
                JSONObject()
                    .put("providerId", p.providerId)
                    .put("displayName", p.displayName)
                    .put("endpoint", p.endpoint)
                    .put("enabled", p.enabled)
                    .put("status", p.status.name)
                    .put("validCount", p.validCount)
                    .put("rejectedCount", p.rejectedCount)
                    .put("selectedCount", p.selectedCount)
                    .put("lastAttemptUtc", p.lastAttemptMillis?.let { Instant.ofEpochMilli(it).toString() } ?: JSONObject.NULL)
                    .put("lastSuccessUtc", p.lastSuccessMillis?.let { Instant.ofEpochMilli(it).toString() } ?: JSONObject.NULL)
                    .put("lastError", p.lastError ?: JSONObject.NULL)
            )
        }

        val statsObj = snapshot.catalogueStats?.let { st ->
            JSONObject()
                .put("totalUnique", st.totalUnique)
                .put("commonToAllEnabled", st.commonToAllEnabled)
                .put("uniqueByProvider", JSONObject(st.uniqueByProvider))
                .put("selectedByProvider", JSONObject(st.selectedByProvider))
                .put("staleCount", st.staleCount)
                .put("discrepancyCount", st.discrepancyCount)
                .put("withdrawnCount", st.withdrawnCount)
        } ?: JSONObject.NULL

        val satsArr = JSONArray()
        for (s in snapshot.satellites) {
            val epochsObj = JSONObject()
            for ((k, v) in s.providerEpochs) epochsObj.put(k, Instant.ofEpochMilli(v).toString())
            satsArr.put(
                JSONObject()
                    .put("noradCatId", s.catnum)
                    .put("displayName", s.displayName)
                    .put("selectedProviderId", s.selectedProviderId)
                    .put("selectionReason", s.selectionReason.name)
                    .put("epochUtc", Instant.ofEpochMilli(s.epochMillis).toString())
                    .put("ageDays", s.ageDays)
                    .put("isStale", s.isStale)
                    .put("providerNames", JSONObject(s.providerNames))
                    .put("providerEpochsUtc", epochsObj)
                    .put("epochSpreadMillis", s.epochSpreadMillis)
                    .put("hasParameterDiscrepancy", s.hasParameterDiscrepancy)
                    .put("epochRegressionPrevented", s.epochRegressionPrevented)
            )
        }

        return JSONObject()
            .put("appVersion", appVersion)
            .put("generatedUtc", Instant.ofEpochMilli(snapshot.generatedAtMillis).toString())
            .put("strategy", snapshot.strategy.name)
            .put("enabledProviders", JSONArray(snapshot.enabledProviderIds))
            .put("providers", providersArr)
            .put("catalogue", statsObj)
            .put("satellites", satsArr)
            .toString(2)
    }
}
