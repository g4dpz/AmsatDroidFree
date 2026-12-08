// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** A server's answer: HTTP status, (size-limited) body text, and optional HTTP cache validators. */
data class DownloadResponse(
    val status: Int,
    val body: String,
    val etag: String? = null,
    val lastModified: String? = null,
)

/** The response body was larger than the app is willing to read. Not worth retrying. */
class ResponseTooLargeException(limit: Int) : IOException("Response larger than $limit bytes")

/** Fetches a URL. Implementations throw [IOException] for network-level failures. */
fun interface KepsDownloader {
    @Throws(IOException::class)
    fun download(url: String): DownloadResponse

    /**
     * Fetches [url], optionally sending `If-None-Match` and/or `If-Modified-Since` conditional headers.
     * Defaults to delegating to [download] so simple test fakes remain single-method lambdas.
     */
    @Throws(IOException::class)
    fun downloadConditional(
        url: String,
        ifNoneMatch: String? = null,
        ifModifiedSince: String? = null,
    ): DownloadResponse = download(url)
}

/**
 * Downloads over https only, without following redirects (Celestrak answers the retired `.com` host with HTTP 301,
 * and following it would double the number of requests), with timeouts, a size limit, HTTP cache validators
 * (`ETag`/`Last-Modified`/`304`), and a User-Agent that names the app so the server operator can tell who is asking.
 */
class HttpsKepsDownloader(
    private val userAgent: String,
    private val maxBytes: Int = MAX_RESPONSE_BYTES,
    private val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_READ_TIMEOUT_MILLIS,
) : KepsDownloader {

    @Throws(IOException::class)
    override fun download(url: String): DownloadResponse = downloadConditional(url, null, null)

    @Throws(IOException::class)
    override fun downloadConditional(
        url: String,
        ifNoneMatch: String?,
        ifModifiedSince: String?,
    ): DownloadResponse {
        require(url.startsWith("https://")) { "Only https downloads are allowed: $url" }
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", userAgent)
            if (!ifNoneMatch.isNullOrBlank()) {
                connection.setRequestProperty("If-None-Match", ifNoneMatch)
            }
            if (!ifModifiedSince.isNullOrBlank()) {
                connection.setRequestProperty("If-Modified-Since", ifModifiedSince)
            }
            val status = connection.responseCode
            val etag = connection.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
            val lastModified = connection.getHeaderField("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return DownloadResponse(status, "", etag ?: ifNoneMatch, lastModified ?: ifModifiedSince)
            }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            // Error bodies are only used for messages, so read just a little of them.
            val limit = if (status in 200..299) maxBytes else ERROR_BODY_BYTES
            val body = stream?.use { readLimited(it, limit, failIfLarger = status in 200..299) } ?: ""
            return DownloadResponse(status, body, etag, lastModified)
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: InputStream, limit: Int, failIfLarger: Boolean): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > limit) {
                if (failIfLarger) throw ResponseTooLargeException(limit)
                out.write(buffer, 0, limit - out.size())
                break
            }
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        /** Generous response size cap (4 MB) to handle multi-thousand-record GP bulletins without unbounded memory. */
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS = 10_000
        const val DEFAULT_READ_TIMEOUT_MILLIS = 30_000
        private const val ERROR_BODY_BYTES = 512

        /** e.g. `AmsatDroid/1.0.14 (Android 15; amateur radio satellite tracker)` */
        fun userAgent(appVersion: String, androidRelease: String): String =
            "AmsatDroid/$appVersion (Android $androidRelease; amateur radio satellite tracker)"
    }
}
