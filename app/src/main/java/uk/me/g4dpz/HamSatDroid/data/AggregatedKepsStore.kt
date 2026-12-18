// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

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

/**
 * What a provider cache records about its last fetch, without the elements: cheap to read for the failure banner.
 * A separate type, so a value read without elements can never be mistaken for a cache that has none (an empty
 * [ProviderCache] means "this provider has nothing stored" and drives deletion and refetching).
 */
data class ProviderCacheMetadata(
    val providerId: String,
    val endpoint: String,
    val detectedFormat: KepsFormat?,
    val rejectedCount: Int,
    val fetchedAtMillis: Long?,
    val validatedAtMillis: Long?,
    val lastAttemptMillis: Long?,
    val etag: String?,
    val lastModified: String?,
    val lastStatus: ProviderStatus,
    val lastError: String?,
    val permanentFailureAtMillis: Long?,
    val permanentFailureEndpoint: String?,
)

/** Atomic JSON persistence for per-provider caches (`provider_cache_<id>.json`) and the aggregate catalogue (`keps_aggregate.json`). */
object AggregatedKepsStore {

    private const val PROVIDER_SCHEMA = 1
    private const val AGGREGATE_SCHEMA = 1
    const val AGGREGATE_FILE = "keps_aggregate.json"
    private val UNSAFE_PROVIDER_ID_CHARS = Regex("[^A-Za-z0-9_-]")

    fun providerFileName(providerId: String): String {
        val safe = UNSAFE_PROVIDER_ID_CHARS.replace(providerId, "_")
        return "provider_cache_$safe.json"
    }

    fun encodeProviderCache(cache: ProviderCache): String {
        val sb = StringBuilder(256 + cache.elements.size * 280)
        sb.append("{\"schema\":").append(PROVIDER_SCHEMA)
        sb.append(",\"providerId\":")
        KepsJson.appendJsonString(sb, cache.providerId)
        sb.append(",\"endpoint\":")
        KepsJson.appendJsonString(sb, cache.endpoint)
        sb.append(",\"detectedFormat\":")
        KepsJson.appendNullableJsonString(sb, cache.detectedFormat?.name)
        sb.append(",\"rejectedCount\":").append(cache.rejectedCount)
        sb.append(",\"fetchedAtMillis\":")
        KepsJson.appendNullableLong(sb, cache.fetchedAtMillis)
        sb.append(",\"validatedAtMillis\":")
        KepsJson.appendNullableLong(sb, cache.validatedAtMillis)
        sb.append(",\"lastAttemptMillis\":")
        KepsJson.appendNullableLong(sb, cache.lastAttemptMillis)
        sb.append(",\"etag\":")
        KepsJson.appendNullableJsonString(sb, cache.etag)
        sb.append(",\"lastModified\":")
        KepsJson.appendNullableJsonString(sb, cache.lastModified)
        sb.append(",\"lastStatus\":")
        KepsJson.appendJsonString(sb, cache.lastStatus.name)
        sb.append(",\"lastError\":")
        KepsJson.appendNullableJsonString(sb, cache.lastError)
        sb.append(",\"permanentFailureAtMillis\":")
        KepsJson.appendNullableLong(sb, cache.permanentFailureAtMillis)
        sb.append(",\"permanentFailureEndpoint\":")
        KepsJson.appendNullableJsonString(sb, cache.permanentFailureEndpoint)
        sb.append(",\"elements\":[")
        for (i in cache.elements.indices) {
            if (i > 0) sb.append(',')
            KepsJson.appendElementJson(sb, cache.elements[i])
        }
        sb.append("]}")
        return sb.toString()
    }

    /** Decodes a persisted provider cache, with its elements. */
    fun decodeProviderCache(text: String): ProviderCache? = try {
        val root = JSONObject(text)
        if (root.getInt("schema") != PROVIDER_SCHEMA) return null
        val array = root.getJSONArray("elements")
        val elements = ArrayList<OrbitalElements>(array.length()).also { out ->
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let(KepsJson::decodeElement)?.let(out::add)
            }
        }
        val m = readMetadata(root)
        ProviderCache(
            providerId = m.providerId,
            endpoint = m.endpoint,
            detectedFormat = m.detectedFormat,
            elements = elements,
            rejectedCount = m.rejectedCount,
            fetchedAtMillis = m.fetchedAtMillis,
            validatedAtMillis = m.validatedAtMillis,
            lastAttemptMillis = m.lastAttemptMillis,
            etag = m.etag,
            lastModified = m.lastModified,
            lastStatus = m.lastStatus,
            lastError = m.lastError,
            permanentFailureAtMillis = m.permanentFailureAtMillis,
            permanentFailureEndpoint = m.permanentFailureEndpoint,
        )
    } catch (e: JSONException) {
        null
    }

    /**
     * Decodes only what the cache says about its last fetch, without building or validating any [OrbitalElements].
     * The JSON structure is still checked, including that `elements` is an array.
     */
    fun decodeProviderCacheMetadata(text: String): ProviderCacheMetadata? = try {
        val root = JSONObject(text)
        if (root.getInt("schema") != PROVIDER_SCHEMA) return null
        root.getJSONArray("elements")
        readMetadata(root)
    } catch (e: JSONException) {
        null
    }

    private fun readMetadata(root: JSONObject): ProviderCacheMetadata {
        val format = root.optNullableString("detectedFormat")?.let { runCatching { KepsFormat.valueOf(it) }.getOrNull() }
        val status = root.optNullableString("lastStatus")?.let { runCatching { ProviderStatus.valueOf(it) }.getOrNull() }
            ?: ProviderStatus.NEVER
        return ProviderCacheMetadata(
            providerId = root.getString("providerId"),
            endpoint = root.getString("endpoint"),
            detectedFormat = format,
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
    }

    fun encodeAggregate(catalogue: AggregatedCatalogue): String {
        val sb = StringBuilder(256 + catalogue.satellites.size * 420)
        sb.append("{\"schema\":").append(AGGREGATE_SCHEMA)
        sb.append(",\"aggregatedAtMillis\":").append(catalogue.aggregatedAtMillis)
        sb.append(",\"strategy\":")
        KepsJson.appendJsonString(sb, catalogue.strategy.name)
        sb.append(",\"enabledProviderIds\":[")
        for (i in catalogue.enabledProviderIds.indices) {
            if (i > 0) sb.append(',')
            KepsJson.appendJsonString(sb, catalogue.enabledProviderIds[i])
        }
        sb.append("],\"satellites\":[")
        for (i in catalogue.satellites.indices) {
            if (i > 0) sb.append(',')
            val sat = catalogue.satellites[i]
            sb.append("{\"elements\":")
            KepsJson.appendElementJson(sb, sat.elements)
            sb.append(",\"selectedProviderId\":")
            KepsJson.appendJsonString(sb, sat.selectedProviderId)
            sb.append(",\"selectionReason\":")
            KepsJson.appendJsonString(sb, sat.selectionReason.name)
            sb.append(",\"epochMillis\":").append(sat.epochMillis)
            sb.append(",\"providerNames\":{")
            var first = true
            for ((k, v) in sat.providerNames) {
                if (!first) sb.append(',') else first = false
                KepsJson.appendJsonString(sb, k)
                sb.append(':')
                KepsJson.appendJsonString(sb, v)
            }
            sb.append("},\"providerEpochs\":{")
            first = true
            for ((k, v) in sat.providerEpochs) {
                if (!first) sb.append(',') else first = false
                KepsJson.appendJsonString(sb, k)
                sb.append(':').append(v)
            }
            sb.append("},\"hasParameterDiscrepancy\":").append(sat.hasParameterDiscrepancy)
            sb.append(",\"withdrawnSinceMillis\":")
            KepsJson.appendNullableLong(sb, sat.withdrawnSinceMillis)
            sb.append(",\"epochRegressionPrevented\":").append(sat.epochRegressionPrevented)
            sb.append('}')
        }
        sb.append("],\"stats\":{\"totalUnique\":").append(catalogue.stats.totalUnique)
        sb.append(",\"commonToAllEnabled\":").append(catalogue.stats.commonToAllEnabled)
        sb.append(",\"uniqueByProvider\":{")
        var first = true
        for ((k, v) in catalogue.stats.uniqueByProvider) {
            if (!first) sb.append(',') else first = false
            KepsJson.appendJsonString(sb, k)
            sb.append(':').append(v)
        }
        sb.append("},\"selectedByProvider\":{")
        first = true
        for ((k, v) in catalogue.stats.selectedByProvider) {
            if (!first) sb.append(',') else first = false
            KepsJson.appendJsonString(sb, k)
            sb.append(':').append(v)
        }
        sb.append("},\"staleCount\":").append(catalogue.stats.staleCount)
        sb.append(",\"discrepancyCount\":").append(catalogue.stats.discrepancyCount)
        sb.append(",\"withdrawnCount\":").append(catalogue.stats.withdrawnCount)
        sb.append("}}")
        return sb.toString()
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

    /** A string value, or null when the key is missing, null, empty, or not a string (an object or array in a damaged file). */
    private fun JSONObject.optNullableString(key: String): String? =
        (opt(key) as? String)?.takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableLong(key: String): Long? {
        val raw = opt(key)
        if (raw == null || raw === JSONObject.NULL) return null
        return when (raw) {
            is Number -> raw.toLong()
            else -> getLong(key)
        }
    }
}
