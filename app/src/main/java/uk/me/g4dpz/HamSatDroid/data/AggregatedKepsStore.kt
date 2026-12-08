// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uk.me.g4dpz.HamSatDroid.domain.AggregatedCatalogue
import uk.me.g4dpz.HamSatDroid.domain.AggregatedSatellite
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.CatalogueStats
import uk.me.g4dpz.HamSatDroid.domain.SelectionReason
import uk.me.g4dpz.satellite.OrbitalElements

/** Health status of a provider's latest fetch attempt. */
enum class ProviderStatus {
    NEVER,
    OK,
    NOT_MODIFIED,
    FAILED,
}

/**
 * Independent last-known-good cache for a single orbital data provider (FR-026).
 *
 * A failed fetch updates [lastAttemptMillis], [lastStatus] and [lastError] while preserving [elements],
 * [fetchedAtMillis], [validatedAtMillis], [etag] and [lastModified].
 */
data class ProviderCache(
    val providerId: String,
    val endpoint: String,
    val detectedFormat: KepsFormat? = null,
    val elements: List<OrbitalElements> = emptyList(),
    val rejectedCount: Int = 0,
    val fetchedAtMillis: Long? = null,
    val validatedAtMillis: Long? = null,
    val lastAttemptMillis: Long? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastStatus: ProviderStatus = ProviderStatus.NEVER,
    val lastError: String? = null,
    /** Timestamp of the last permanent refusal (HTTP 4xx/malformed) for [permanentFailureEndpoint] (backoff guard). */
    val permanentFailureAtMillis: Long? = null,
    /** Endpoint URL that received the last permanent refusal (changing the URL clears the backoff). */
    val permanentFailureEndpoint: String? = null,
)

/** Atomic JSON persistence for per-provider caches (`provider_cache_<id>.json`) and the aggregate catalogue (`keps_aggregate.json`). */
object AggregatedKepsStore {

    private const val PROVIDER_SCHEMA = 1
    private const val AGGREGATE_SCHEMA = 1
    const val AGGREGATE_FILE = "keps_aggregate.json"

    fun providerFileName(providerId: String): String {
        val safe = providerId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return "provider_cache_$safe.json"
    }

    fun encodeProviderCache(cache: ProviderCache): String {
        val array = JSONArray()
        for (e in cache.elements) array.put(KepsJson.encodeElement(e))
        return JSONObject()
            .put("schema", PROVIDER_SCHEMA)
            .put("providerId", cache.providerId)
            .put("endpoint", cache.endpoint)
            .put("detectedFormat", cache.detectedFormat?.name ?: JSONObject.NULL)
            .put("rejectedCount", cache.rejectedCount)
            .put("fetchedAtMillis", cache.fetchedAtMillis ?: JSONObject.NULL)
            .put("validatedAtMillis", cache.validatedAtMillis ?: JSONObject.NULL)
            .put("lastAttemptMillis", cache.lastAttemptMillis ?: JSONObject.NULL)
            .put("etag", cache.etag ?: JSONObject.NULL)
            .put("lastModified", cache.lastModified ?: JSONObject.NULL)
            .put("lastStatus", cache.lastStatus.name)
            .put("lastError", cache.lastError ?: JSONObject.NULL)
            .put("permanentFailureAtMillis", cache.permanentFailureAtMillis ?: JSONObject.NULL)
            .put("permanentFailureEndpoint", cache.permanentFailureEndpoint ?: JSONObject.NULL)
            .put("elements", array)
            .toString()
    }

    fun decodeProviderCache(text: String): ProviderCache? = try {
        val root = JSONObject(text)
        if (root.getInt("schema") != PROVIDER_SCHEMA) return null
        val array = root.getJSONArray("elements")
        val elements = ArrayList<OrbitalElements>(array.length())
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(KepsJson::decodeElement)?.let(elements::add)
        }
        val formatName = root.optNullableString("detectedFormat")
        val format = formatName?.let { runCatching { KepsFormat.valueOf(it) }.getOrNull() }
        val statusName = root.optNullableString("lastStatus")
        val status = statusName?.let { runCatching { ProviderStatus.valueOf(it) }.getOrNull() } ?: ProviderStatus.NEVER
        ProviderCache(
            providerId = root.getString("providerId"),
            endpoint = root.getString("endpoint"),
            detectedFormat = format,
            elements = elements,
            rejectedCount = root.optInt("rejectedCount", 0),
            fetchedAtMillis = root.optNullableLong("fetchedAtMillis"),
            validatedAtMillis = root.optNullableLong("validatedAtMillis"),
            lastAttemptMillis = root.optNullableLong("lastAttemptMillis"),
            etag = root.optNullableString("etag"),
            lastModified = root.optNullableString("lastModified"),
            lastStatus = status,
            lastError = root.optNullableString("lastError"),
            permanentFailureAtMillis = root.optNullableLong("permanentFailureAtMillis"),
            permanentFailureEndpoint = root.optNullableString("permanentFailureEndpoint"),
        )
    } catch (e: JSONException) {
        null
    }

    fun encodeAggregate(catalogue: AggregatedCatalogue): String {
        val enabled = JSONArray()
        for (id in catalogue.enabledProviderIds) enabled.put(id)

        val sats = JSONArray()
        for (sat in catalogue.satellites) {
            val namesObj = JSONObject()
            for ((k, v) in sat.providerNames) namesObj.put(k, v)
            val epochsObj = JSONObject()
            for ((k, v) in sat.providerEpochs) epochsObj.put(k, v)
            sats.put(
                JSONObject()
                    .put("elements", KepsJson.encodeElement(sat.elements))
                    .put("selectedProviderId", sat.selectedProviderId)
                    .put("selectionReason", sat.selectionReason.name)
                    .put("epochMillis", sat.epochMillis)
                    .put("providerNames", namesObj)
                    .put("providerEpochs", epochsObj)
                    .put("hasParameterDiscrepancy", sat.hasParameterDiscrepancy)
                    .put("withdrawnSinceMillis", sat.withdrawnSinceMillis ?: JSONObject.NULL)
                    .put("epochRegressionPrevented", sat.epochRegressionPrevented)
            )
        }

        val uniqueBy = JSONObject()
        for ((k, v) in catalogue.stats.uniqueByProvider) uniqueBy.put(k, v)
        val selectedBy = JSONObject()
        for ((k, v) in catalogue.stats.selectedByProvider) selectedBy.put(k, v)
        val statsObj = JSONObject()
            .put("totalUnique", catalogue.stats.totalUnique)
            .put("commonToAllEnabled", catalogue.stats.commonToAllEnabled)
            .put("uniqueByProvider", uniqueBy)
            .put("selectedByProvider", selectedBy)
            .put("staleCount", catalogue.stats.staleCount)
            .put("discrepancyCount", catalogue.stats.discrepancyCount)
            .put("withdrawnCount", catalogue.stats.withdrawnCount)

        return JSONObject()
            .put("schema", AGGREGATE_SCHEMA)
            .put("aggregatedAtMillis", catalogue.aggregatedAtMillis)
            .put("strategy", catalogue.strategy.name)
            .put("enabledProviderIds", enabled)
            .put("satellites", sats)
            .put("stats", statsObj)
            .toString()
    }

    fun decodeAggregate(text: String): AggregatedCatalogue? = try {
        val root = JSONObject(text)
        if (root.getInt("schema") != AGGREGATE_SCHEMA) return null
        val strategy = runCatching { AggregationStrategy.valueOf(root.getString("strategy")) }
            .getOrDefault(AggregationStrategy.NEWEST_EPOCH)
        val enabledArr = root.getJSONArray("enabledProviderIds")
        val enabledIds = ArrayList<String>(enabledArr.length())
        for (i in 0 until enabledArr.length()) enabledIds.add(enabledArr.getString(i))

        val satsArr = root.getJSONArray("satellites")
        val satellites = ArrayList<AggregatedSatellite>(satsArr.length())
        for (i in 0 until satsArr.length()) {
            val s = satsArr.optJSONObject(i) ?: continue
            val elements = s.optJSONObject("elements")?.let(KepsJson::decodeElement) ?: continue
            val providerId = s.optString("selectedProviderId", "")
            if (providerId.isEmpty()) continue
            val reason = runCatching { SelectionReason.valueOf(s.getString("selectionReason")) }
                .getOrDefault(SelectionReason.ONLY_PROVIDER)
            val namesObj = s.optJSONObject("providerNames")
            val providerNames = LinkedHashMap<String, String>()
            namesObj?.keys()?.forEach { k -> providerNames[k] = namesObj.getString(k) }
            val epochsObj = s.optJSONObject("providerEpochs")
            val providerEpochs = LinkedHashMap<String, Long>()
            epochsObj?.keys()?.forEach { k -> providerEpochs[k] = epochsObj.getLong(k) }
            satellites.add(
                AggregatedSatellite(
                    elements = elements,
                    selectedProviderId = providerId,
                    selectionReason = reason,
                    epochMillis = s.optLong("epochMillis", elements.epochMillis()),
                    providerNames = providerNames,
                    providerEpochs = providerEpochs,
                    hasParameterDiscrepancy = s.optBoolean("hasParameterDiscrepancy", false),
                    withdrawnSinceMillis = s.optNullableLong("withdrawnSinceMillis"),
                    epochRegressionPrevented = s.optBoolean("epochRegressionPrevented", false),
                )
            )
        }

        val st = root.getJSONObject("stats")
        val uniqueBy = LinkedHashMap<String, Int>()
        st.optJSONObject("uniqueByProvider")?.let { obj -> obj.keys().forEach { k -> uniqueBy[k] = obj.getInt(k) } }
        val selectedBy = LinkedHashMap<String, Int>()
        st.optJSONObject("selectedByProvider")?.let { obj -> obj.keys().forEach { k -> selectedBy[k] = obj.getInt(k) } }

        val stats = CatalogueStats(
            totalUnique = st.optInt("totalUnique", satellites.size),
            commonToAllEnabled = st.optInt("commonToAllEnabled", 0),
            uniqueByProvider = uniqueBy,
            selectedByProvider = selectedBy,
            staleCount = st.optInt("staleCount", 0),
            discrepancyCount = st.optInt("discrepancyCount", 0),
            withdrawnCount = st.optInt("withdrawnCount", 0),
        )

        AggregatedCatalogue(
            aggregatedAtMillis = root.getLong("aggregatedAtMillis"),
            strategy = strategy,
            enabledProviderIds = enabledIds,
            satellites = satellites,
            stats = stats,
        )
    } catch (e: JSONException) {
        null
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key, "").takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableLong(key: String): Long? =
        if (!has(key) || isNull(key)) null else getLong(key)
}
