// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.json.JSONArray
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
        val array = JSONArray()
        for (e in keps.elements) array.put(encode(e))
        return JSONObject()
            .put("schema", SCHEMA)
            .put("source", keps.source)
            .put("fetchedAtMillis", keps.fetchedAtMillis)
            .put("elements", array)
            .toString()
    }

    /**
     * Reads only `fetchedAtMillis` from a stored keps file (checking `schema == 1`), skipping the `elements` array
     * entirely so a "too soon" check does not decode or validate hundreds of satellites. Returns null if the file is
     * corrupt, uses another schema, or has a non-positive timestamp.
     */
    fun decodeFetchedAtMillis(text: String): Long? {
        var i = skipWhitespace(text, 0)
        if (i >= text.length || text[i] != '{') return null
        i++
        var schema: Int? = null
        var fetchedAt: Long? = null
        while (i < text.length) {
            i = skipWhitespace(text, i)
            if (i >= text.length) return null
            if (text[i] == '}') break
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
                    val end = findPrimitiveEnd(text, i)
                    schema = text.substring(i, end).toIntOrNull() ?: return null
                    if (schema != SCHEMA) return null
                    i = end
                }
                "fetchedAtMillis" -> {
                    val end = findPrimitiveEnd(text, i)
                    fetchedAt = text.substring(i, end).toLongOrNull() ?: return null
                    i = end
                }
                else -> {
                    i = skipValue(text, i)
                    if (i < 0) return null
                }
            }
            if (schema == SCHEMA && fetchedAt != null) return fetchedAt.takeIf { it > 0 }
            i = skipWhitespace(text, i)
            if (i >= text.length) return null
            when (text[i]) {
                ',' -> i++
                '}' -> break
                else -> return null
            }
        }
        return if (schema == SCHEMA) fetchedAt?.takeIf { it > 0 } else null
    }

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && s[i] <= ' ') i++
        return i
    }

    private fun findStringEnd(s: String, quoteStart: Int): Int {
        var i = quoteStart + 1
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i += 2
                '"' -> return i
                else -> i++
            }
        }
        return -1
    }

    private fun findPrimitiveEnd(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (c == ',' || c == '}' || c == ']' || c <= ' ') break
            i++
        }
        return i
    }

    private fun skipValue(s: String, start: Int): Int {
        if (start >= s.length) return -1
        return when (s[start]) {
            '"' -> {
                val end = findStringEnd(s, start)
                if (end < 0) -1 else end + 1
            }
            '{', '[' -> {
                var depth = 0
                var i = start
                while (i < s.length) {
                    when (s[i]) {
                        '"' -> {
                            val end = findStringEnd(s, i)
                            if (end < 0) return -1
                            i = end + 1
                        }
                        '{', '[' -> { depth++; i++ }
                        '}', ']' -> {
                            depth--
                            i++
                            if (depth == 0) return i
                        }
                        else -> i++
                    }
                }
                -1
            }
            else -> findPrimitiveEnd(s, start)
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

    private fun encode(e: OrbitalElements) = JSONObject()
        .put("name", e.name)
        .put("catnum", e.catnum)
        .put("epochYear", e.epochYear)
        .put("epochDay", e.epochDay)
        .put("meanMotion", e.meanMotion)
        .put("eccentricity", e.eccentricity)
        .put("inclination", e.inclination)
        .put("raan", e.raan)
        .put("argPerigee", e.argPerigee)
        .put("meanAnomaly", e.meanAnomaly)
        .put("bstar", e.bstar)
        .put("meanMotionDot", e.meanMotionDot)
        .put("meanMotionDdot", e.meanMotionDdot)
        .put("elementSetNo", e.elementSetNo)
        .put("revAtEpoch", e.revAtEpoch)

    private fun decodeElement(o: JSONObject): OrbitalElements? = try {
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
        ).also { it.validate() }
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
