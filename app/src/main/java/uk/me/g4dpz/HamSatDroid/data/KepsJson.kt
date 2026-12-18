// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.json.JSONException
import org.json.JSONObject
import uk.me.g4dpz.satellite.OrbitalElements

/** The satellites held in `keps.json`, with where and when they came from. */
data class StoredKeps(
    /** A [KepsSource] key, or [BUNDLED] for the elements shipped inside the app. */
    val source: String,
    /** When the elements were downloaded (0 for the bundled set). */
    val fetchedAtMillis: Long,
    val elements: List<OrbitalElements>,
) {
    companion object {
        const val BUNDLED = "BUNDLED"
    }
}

/**
 * The on-disk format of `keps.json`:
 * `{"schema":1,"source":"...","fetchedAtMillis":123,"elements":[{...}, ...]}`.
 *
 * It holds [OrbitalElements] rather than TLE text because TLE lines cannot hold catalogue numbers above 99999.
 */
object KepsJson {
    private const val SCHEMA = 1

    fun encode(keps: StoredKeps): String {
        val sb = StringBuilder(64 + keps.elements.size * 280)
        sb.append("{\"schema\":").append(SCHEMA)
        sb.append(",\"source\":")
        appendJsonString(sb, keps.source)
        sb.append(",\"fetchedAtMillis\":").append(keps.fetchedAtMillis)
        sb.append(",\"elements\":[")
        for (i in keps.elements.indices) {
            if (i > 0) sb.append(',')
            appendElementJson(sb, keps.elements[i])
        }
        sb.append("]}")
        return sb.toString()
    }

    /**
     * Reads only `fetchedAtMillis` from a stored keps file (validating the complete JSON structure, `schema == 1`,
     * a string `source`, and an `elements` array), without constructing or validating any [OrbitalElements] objects.
     * Returns null if the file is truncated, corrupt, uses another schema, or has a non-positive timestamp.
     */
    fun decodeFetchedAtMillis(text: String): Long? {
        var i = skipWhitespace(text, 0)
        if (i >= text.length || text[i] != '{') return null
        i++
        var schema: Int? = null
        var fetchedAt: Long? = null
        var hasSource = false
        var hasElements = false
        var expectField = false
        while (i < text.length) {
            i = skipWhitespace(text, i)
            if (i >= text.length) return null
            if (text[i] == '}') {
                if (expectField) return null // trailing comma
                i++
                break
            }
            if (text[i] != '"') return null
            val keyEnd = findStringEnd(text, i)
            if (keyEnd < 0) return null
            val key = text.substring(i + 1, keyEnd)
            i = skipWhitespace(text, keyEnd + 1)
            if (i >= text.length || text[i] != ':') return null
            i = skipWhitespace(text, i + 1)
            if (i >= text.length) return null

            when (key) {
                "schema" -> {
                    val end = skipNumber(text, i)
                    if (end < 0) return null
                    schema = text.substring(i, end).toIntOrNull() ?: return null
                    if (schema != SCHEMA) return null
                    i = end
                }
                "fetchedAtMillis" -> {
                    val end = skipNumber(text, i)
                    if (end < 0) return null
                    fetchedAt = text.substring(i, end).toLongOrNull() ?: return null
                    i = end
                }
                "source" -> {
                    if (text[i] != '"') return null
                    val end = findStringEnd(text, i)
                    if (end < 0) return null
                    hasSource = true
                    i = end + 1
                }
                "elements" -> {
                    if (text[i] != '[') return null
                    i = skipArray(text, i, depth = 1)
                    if (i < 0) return null
                    hasElements = true
                }
                else -> {
                    i = skipValue(text, i, depth = 1)
                    if (i < 0) return null
                }
            }
            i = skipWhitespace(text, i)
            if (i >= text.length) return null
            when (text[i]) {
                ',' -> {
                    i++
                    expectField = true
                }
                '}' -> {
                    i++
                    expectField = false
                    break
                }
                else -> return null
            }
        }
        // Must have reached the closing '}' with no trailing non-whitespace tokens.
        if (expectField || skipWhitespace(text, i) != text.length) return null
        return if (schema == SCHEMA && hasSource && hasElements) fetchedAt?.takeIf { it > 0 } else null
    }

    private const val MAX_JSON_DEPTH = 32

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        return i
    }

    private fun findStringEnd(s: String, quoteStart: Int): Int {
        var i = quoteStart + 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' -> {
                    if (i + 1 >= s.length) return -1
                    i += 2
                }
                c == '"' -> return i
                c < ' ' -> return -1
                else -> i++
            }
        }
        return -1
    }

    private fun skipNumber(s: String, start: Int): Int {
        var i = start
        if (i < s.length && s[i] == '-') i++
        val digitsStart = i
        while (i < s.length && s[i] in '0'..'9') i++
        if (i == digitsStart) return -1
        if (i < s.length && s[i] == '.') {
            i++
            val fracStart = i
            while (i < s.length && s[i] in '0'..'9') i++
            if (i == fracStart) return -1
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
            i++
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            val expStart = i
            while (i < s.length && s[i] in '0'..'9') i++
            if (i == expStart) return -1
        }
        return i
    }

    private fun skipValue(s: String, start: Int, depth: Int): Int {
        if (start >= s.length || depth > MAX_JSON_DEPTH) return -1
        return when (s[start]) {
            '"' -> findStringEnd(s, start).let { if (it < 0) -1 else it + 1 }
            '{' -> skipObject(s, start, depth + 1)
            '[' -> skipArray(s, start, depth + 1)
            't' -> if (s.startsWith("true", start)) start + 4 else -1
            'f' -> if (s.startsWith("false", start)) start + 5 else -1
            'n' -> if (s.startsWith("null", start)) start + 4 else -1
            else -> skipNumber(s, start)
        }
    }

    private fun skipObject(s: String, start: Int, depth: Int): Int {
        if (depth > MAX_JSON_DEPTH) return -1
        var i = skipWhitespace(s, start + 1)
        if (i >= s.length) return -1
        if (s[i] == '}') return i + 1
        while (true) {
            if (i >= s.length || s[i] != '"') return -1
            val keyEnd = findStringEnd(s, i)
            if (keyEnd < 0) return -1
            i = skipWhitespace(s, keyEnd + 1)
            if (i >= s.length || s[i] != ':') return -1
            i = skipWhitespace(s, i + 1)
            i = skipValue(s, i, depth)
            if (i < 0) return -1
            i = skipWhitespace(s, i)
            if (i >= s.length) return -1
            when (s[i]) {
                ',' -> i = skipWhitespace(s, i + 1)
                '}' -> return i + 1
                else -> return -1
            }
        }
    }

    private fun skipArray(s: String, start: Int, depth: Int): Int {
        if (depth > MAX_JSON_DEPTH) return -1
        var i = skipWhitespace(s, start + 1)
        if (i >= s.length) return -1
        if (s[i] == ']') return i + 1
        while (true) {
            i = skipValue(s, i, depth)
            if (i < 0) return -1
            i = skipWhitespace(s, i)
            if (i >= s.length) return -1
            when (s[i]) {
                ',' -> i = skipWhitespace(s, i + 1)
                ']' -> return i + 1
                else -> return -1
            }
        }
    }

    /** Returns null if the text is not a valid `keps.json` of the current schema. Individual bad records are dropped. */
    fun decode(text: String): StoredKeps? = try {
        val root = JSONObject(text)
        if (root.getInt("schema") != SCHEMA) {
            null
        } else {
            val array = root.getJSONArray("elements")
            val elements = ArrayList<OrbitalElements>(array.length())
            for (i in 0 until array.length()) decodeElement(array.getJSONObject(i))?.let(elements::add)
            StoredKeps(root.getString("source"), root.getLong("fetchedAtMillis"), elements)
        }
    } catch (e: JSONException) {
        null
    }

    private val HEX_DIGITS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    internal fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (i in value.indices) {
            val c = value[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> {
                    val code = c.code
                    sb.append("\\u00").append(HEX_DIGITS[code ushr 4]).append(HEX_DIGITS[code and 0xF])
                }
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    internal fun appendNullableJsonString(sb: StringBuilder, value: String?) {
        if (value == null) sb.append("null") else appendJsonString(sb, value)
    }

    internal fun appendNullableLong(sb: StringBuilder, value: Long?) {
        if (value == null) sb.append("null") else sb.append(value)
    }

    internal fun appendFiniteDouble(sb: StringBuilder, value: Double) {
        if (!value.isFinite()) throw JSONException("Forbidden numeric value: $value")
        sb.append(value)
    }

    internal fun appendElementJson(sb: StringBuilder, e: OrbitalElements) {
        sb.append("{\"name\":")
        appendJsonString(sb, e.name)
        sb.append(",\"catnum\":").append(e.catnum)
        sb.append(",\"epochYear\":").append(e.epochYear)
        sb.append(",\"epochDay\":")
        appendFiniteDouble(sb, e.epochDay)
        sb.append(",\"meanMotion\":")
        appendFiniteDouble(sb, e.meanMotion)
        sb.append(",\"eccentricity\":")
        appendFiniteDouble(sb, e.eccentricity)
        sb.append(",\"inclination\":")
        appendFiniteDouble(sb, e.inclination)
        sb.append(",\"raan\":")
        appendFiniteDouble(sb, e.raan)
        sb.append(",\"argPerigee\":")
        appendFiniteDouble(sb, e.argPerigee)
        sb.append(",\"meanAnomaly\":")
        appendFiniteDouble(sb, e.meanAnomaly)
        sb.append(",\"bstar\":")
        appendFiniteDouble(sb, e.bstar)
        sb.append(",\"meanMotionDot\":")
        appendFiniteDouble(sb, e.meanMotionDot)
        sb.append(",\"meanMotionDdot\":")
        appendFiniteDouble(sb, e.meanMotionDdot)
        sb.append(",\"elementSetNo\":").append(e.elementSetNo)
        sb.append(",\"revAtEpoch\":").append(e.revAtEpoch)
        sb.append(",\"objectId\":")
        appendJsonString(sb, e.objectId)
        sb.append(",\"ephemerisType\":").append(e.ephemerisType)
        sb.append(",\"classificationType\":")
        appendJsonString(sb, e.classificationType)
        sb.append('}')
    }

    internal fun decodeElement(o: JSONObject): OrbitalElements? = try {
        OrbitalElements(
            name = o.getString("name"),
            catnum = o.getInt("catnum"),
            epochYear = o.getInt("epochYear"),
            epochDay = o.getDouble("epochDay"),
            meanMotion = o.getDouble("meanMotion"),
            eccentricity = o.getDouble("eccentricity"),
            inclination = o.getDouble("inclination"),
            raan = o.getDouble("raan"),
            argPerigee = o.getDouble("argPerigee"),
            meanAnomaly = o.getDouble("meanAnomaly"),
            bstar = o.getDouble("bstar"),
            meanMotionDot = o.getDouble("meanMotionDot"),
            meanMotionDdot = o.getDouble("meanMotionDdot"),
            elementSetNo = o.getInt("elementSetNo"),
            revAtEpoch = o.getInt("revAtEpoch"),
            objectId = o.optString("objectId", ""),
            ephemerisType = o.optInt("ephemerisType", 0),
            classificationType = o.optString("classificationType", "U"),
        ).also { it.validate() }
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
