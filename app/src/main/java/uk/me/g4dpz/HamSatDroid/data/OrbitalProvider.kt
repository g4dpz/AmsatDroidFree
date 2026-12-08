// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import uk.me.g4dpz.HamSatDroid.domain.OrbitalElementValidator
import uk.me.g4dpz.HamSatDroid.domain.RejectedRecord
import uk.me.g4dpz.HamSatDroid.domain.ValidationOutcome
import uk.me.g4dpz.satellite.OrbitalElements
import java.io.IOException

/** Stable provider identifiers stored in preferences, caches and diagnostics. */
object ProviderIds {
    const val OSCARWATCH = "OSCARWATCH"
    const val AMSAT_GP = "AMSAT_GP"
}

/** Configuration for a single orbital data provider. */
data class OrbitalProviderConfig(
    val id: String,
    val displayName: String,
    val endpoint: String,
    val format: KepsFormat,
    /** Minimum interval between network attempts for this provider (0 allows immediate conditional GET). */
    val minIntervalMillis: Long = 0L,
)

/** Outcome of fetching and validating one provider's bulletin. */
sealed interface ProviderFetchResult {
    /** A fresh bulletin was downloaded, parsed and yielded at least one valid active satellite. */
    data class Updated(
        val elements: List<OrbitalElements>,
        val rejected: List<RejectedRecord>,
        val detectedFormat: KepsFormat,
        val etag: String?,
        val lastModified: String?,
        val fetchedAtMillis: Long,
        val validatedAtMillis: Long,
    ) : ProviderFetchResult

    /** The server answered HTTP 304 Not Modified; the previously cached bulletin remains valid. */
    data class NotModified(
        val etag: String?,
        val lastModified: String?,
        val checkedAtMillis: Long,
    ) : ProviderFetchResult

    /** Retrieval or validation failed; any previously cached bulletin must be retained. */
    data class Failed(
        val outcome: DownloadOutcome,
        val answered: Boolean,
        val attemptedAtMillis: Long,
    ) : ProviderFetchResult
}

/**
 * Abstraction for an independent orbital data provider.
 *
 * Each provider owns its endpoint, retrieval, format detection, parsing, validation, and HTTP cache metadata, keeping
 * provider-specific details out of the aggregation engine.
 */
interface OrbitalDataProvider {
    val config: OrbitalProviderConfig

    fun fetch(
        cachedEtag: String?,
        cachedLastModified: String?,
        nowMillis: Long,
    ): ProviderFetchResult
}

/** Standard HTTPS provider backed by [KepsDownloader], [KepsAutoParser]/[OmmJsonParser]/[TleTextParser], and [OrbitalElementValidator]. */
class HttpOrbitalDataProvider(
    override val config: OrbitalProviderConfig,
    private val downloader: KepsDownloader,
) : OrbitalDataProvider {

    override fun fetch(
        cachedEtag: String?,
        cachedLastModified: String?,
        nowMillis: Long,
    ): ProviderFetchResult {
        val response = try {
            downloader.downloadConditional(config.endpoint, cachedEtag, cachedLastModified)
        } catch (e: ResponseTooLargeException) {
            return ProviderFetchResult.Failed(
                outcome = DownloadOutcome.Permanent(e.message ?: "Response too large"),
                answered = true,
                attemptedAtMillis = nowMillis,
            )
        } catch (e: IOException) {
            return ProviderFetchResult.Failed(
                outcome = KepsDownloadPolicy.classifyNetworkFailure(e.message ?: e.javaClass.simpleName),
                answered = false,
                attemptedAtMillis = nowMillis,
            )
        }

        return when (val outcome = KepsDownloadPolicy.classify(response.status)) {
            DownloadOutcome.NotModified -> ProviderFetchResult.NotModified(
                etag = response.etag ?: cachedEtag,
                lastModified = response.lastModified ?: cachedLastModified,
                checkedAtMillis = nowMillis,
            )
            is DownloadOutcome.Transient -> ProviderFetchResult.Failed(
                outcome = outcome,
                answered = false,
                attemptedAtMillis = nowMillis,
            )
            is DownloadOutcome.Permanent -> ProviderFetchResult.Failed(
                outcome = outcome,
                answered = true,
                attemptedAtMillis = nowMillis,
            )
            DownloadOutcome.Success -> parseAndValidate(response, nowMillis)
        }
    }

    private fun parseAndValidate(response: DownloadResponse, nowMillis: Long): ProviderFetchResult {
        val parsed = try {
            when (config.format) {
                KepsFormat.OMM_JSON -> OmmJsonParser.parse(response.body)
                KepsFormat.TLE_TEXT -> TleTextParser.parse(response.body)
                KepsFormat.AUTO -> KepsAutoParser.parse(response.body)
            }
        } catch (e: InvalidKepsException) {
            val reason = e.message ?: "Not satellite data: ${response.body.trim().take(100)}"
            return ProviderFetchResult.Failed(
                outcome = KepsDownloadPolicy.classifyUnusableBody(reason),
                answered = true,
                attemptedAtMillis = nowMillis,
            )
        }

        val valid = ArrayList<OrbitalElements>(parsed.elements.size)
        val rejected = ArrayList<RejectedRecord>(parsed.rejected)
        for ((index, el) in parsed.elements.withIndex()) {
            when (val validation = OrbitalElementValidator.validate(el, nowMillis)) {
                ValidationOutcome.Valid -> valid.add(el)
                is ValidationOutcome.Rejected -> rejected.add(
                    RejectedRecord(
                        index = index,
                        catnum = el.catnum,
                        name = el.name,
                        reason = validation.reason,
                        isDeorbited = validation.isDeorbited,
                        isExpired = validation.isExpired,
                    )
                )
            }
        }

        if (valid.isEmpty()) {
            val reason = if (parsed.elements.isEmpty()) {
                "The response contained no satellites"
            } else {
                "No valid active satellites remained in the response"
            }
            return ProviderFetchResult.Failed(
                outcome = KepsDownloadPolicy.classifyUnusableBody(reason),
                answered = true,
                attemptedAtMillis = nowMillis,
            )
        }

        val detected = parsed.detectedFormat ?: when (config.format) {
            KepsFormat.OMM_JSON -> KepsFormat.OMM_JSON
            KepsFormat.TLE_TEXT -> KepsFormat.TLE_TEXT
            KepsFormat.AUTO -> KepsFormat.TLE_TEXT
        }
        return ProviderFetchResult.Updated(
            elements = valid,
            rejected = rejected,
            detectedFormat = detected,
            etag = response.etag,
            lastModified = response.lastModified,
            fetchedAtMillis = nowMillis,
            validatedAtMillis = nowMillis,
        )
    }
}

/** Default provider configurations for AmsatDroidFree (OscarWatch + AMSAT.org JSON GP). */
object DefaultProviders {
    const val DEFAULT_AMSAT_GP_URL = "https://newark192.amsat.org/gpdata/current/daily-bulletin.json"
    const val DEFAULT_OSCARWATCH_URL = "https://tle.oscarwatch.org/"

    fun oscarWatch(endpoint: String = DEFAULT_OSCARWATCH_URL): OrbitalProviderConfig = OrbitalProviderConfig(
        id = ProviderIds.OSCARWATCH,
        displayName = "OscarWatch",
        endpoint = endpoint,
        format = KepsFormat.AUTO,
    )

    fun amsatGp(endpoint: String = DEFAULT_AMSAT_GP_URL): OrbitalProviderConfig = OrbitalProviderConfig(
        id = ProviderIds.AMSAT_GP,
        displayName = "AMSAT.org JSON GP",
        endpoint = endpoint,
        format = KepsFormat.OMM_JSON,
    )

    fun defaults(
        amsatEndpoint: String = DEFAULT_AMSAT_GP_URL,
        oscarWatchEndpoint: String = DEFAULT_OSCARWATCH_URL,
    ): List<OrbitalProviderConfig> = listOf(
        oscarWatch(oscarWatchEndpoint),
        amsatGp(amsatEndpoint),
    )
}
