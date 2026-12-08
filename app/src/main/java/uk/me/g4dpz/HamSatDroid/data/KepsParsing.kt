// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uk.me.g4dpz.HamSatDroid.domain.RejectedRecord
import uk.me.g4dpz.satellite.OrbitalElements
import uk.me.g4dpz.satellite.TLE
import java.time.LocalDate
import java.time.LocalTime

/** A keps download that is not a satellite list at all (for example a text error message). */
class InvalidKepsException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The satellites found in a keps file, how many individual records were skipped because they were malformed or
 * outside the range the prediction code supports, and diagnostic details for each rejected record.
 */
data class ParsedKeps(
    val elements: List<OrbitalElements>,
    val skipped: Int,
    val rejected: List<RejectedRecord> = emptyList(),
    val detectedFormat: KepsFormat? = null,
)

/**
 * Detects whether a bulletin is a JSON GP array or a 3LE/TLE text stream and parses it accordingly.
 *
 * Rejects empty bodies, HTML/XML error pages, JSON objects (such as error payloads), and plain-text error messages
 * with [InvalidKepsException].
 */
object KepsAutoParser {

    @Throws(InvalidKepsException::class)
    fun parse(text: String): ParsedKeps {
        val clean = text.removePrefix("\uFEFF").trim()
        if (clean.isEmpty()) {
            throw InvalidKepsException("Empty response")
        }
        if (clean.startsWith("[")) {
            return OmmJsonParser.parse(clean)
        }
        if (clean.startsWith("{") || clean.startsWith("<")) {
            throw InvalidKepsException("Not a JSON GP array or TLE set: ${clean.take(80)}")
        }
        val parsed = TleTextParser.parse(clean)
        if (parsed.elements.isEmpty() && parsed.skipped == 0) {
            throw InvalidKepsException("Not a JSON GP array or TLE set: ${clean.take(80)}")
        }
        return parsed
    }
}

/**
 * Reads OMM / GP JSON bulletins (AMSAT `daily-bulletin.json`, CelesTrak `gp.php?...&FORMAT=JSON`, OscarWatch JSON GP).
 *
 * The whole body must be a JSON array, otherwise [InvalidKepsException] is thrown. Within the array a bad record is
 * skipped and recorded in [ParsedKeps.rejected] rather than discarding the whole download. Numeric fields are accepted
 * as JSON numbers or numeric strings; unknown fields are ignored; catalogue numbers up to nine decimal digits are
 * supported.
 */
object OmmJsonParser {

    const val MAX_RECORDS = 20_000
    private val EPOCH = Regex("""^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(\.\d+)?(?:Z|[+-]00:00)?$""")

    @Throws(InvalidKepsException::class)
    fun parse(text: String): ParsedKeps {
        val trimmed = text.removePrefix("\uFEFF").trim()
        if (!trimmed.startsWith("[")) {
            throw InvalidKepsException("Not a JSON array: ${trimmed.take(80)}")
        }
        val array = try {
            JSONArray(trimmed)
        } catch (e: JSONException) {
            throw InvalidKepsException("Unreadable JSON: ${e.message}", e)
        }
        if (array.length() > MAX_RECORDS) {
            throw InvalidKepsException("Bulletin exceeds maximum record limit ($MAX_RECORDS): ${array.length()}")
        }
        val elements = ArrayList<OrbitalElements>(array.length())
        val rejected = ArrayList<RejectedRecord>()
        for (i in 0 until array.length()) {
            val record = array.optJSONObject(i)
            if (record == null) {
                rejected.add(RejectedRecord(index = i, reason = "Entry is not a JSON object"))
                continue
            }
            when (val outcome = toElements(record)) {
                is RecordOutcome.Ok -> elements.add(outcome.elements)
                is RecordOutcome.Err -> rejected.add(
                    RejectedRecord(
                        index = i,
                        catnum = outcome.catnum,
                        name = outcome.name,
                        reason = outcome.reason,
                    )
                )
            }
        }
        return ParsedKeps(elements, rejected.size, rejected, detectedFormat = KepsFormat.OMM_JSON)
    }

    private sealed interface RecordOutcome {
        data class Ok(val elements: OrbitalElements) : RecordOutcome
        data class Err(val catnum: Int?, val name: String?, val reason: String) : RecordOutcome
    }

    private fun toElements(o: JSONObject): RecordOutcome {
        val bestEffortName = optNonNullString(o, "AMSAT_NAME")
            .ifEmpty { optNonNullString(o, "OBJECT_NAME") }
            .ifEmpty { optNonNullString(o, "OBJECT_ID") }
            .ifEmpty { null }
        var parsedCatnum: Int? = null
        return try {
            val catnumLong = requireWholeLong(o, "NORAD_CAT_ID")
            require(catnumLong in 1..OrbitalElements.MAX_CATNUM) {
                "NORAD_CAT_ID out of range (1..${OrbitalElements.MAX_CATNUM}): $catnumLong"
            }
            val catnum = catnumLong.toInt()
            parsedCatnum = catnum

            val theory = optNonNullString(o, "MEAN_ELEMENT_THEORY")
            if (theory.isNotEmpty()) {
                require(theory.equals("SGP4", ignoreCase = true)) {
                    "Unsupported MEAN_ELEMENT_THEORY: $theory"
                }
            }

            val epochText = requireNonNullString(o, "EPOCH")
            val (year, day) = parseEpoch(epochText)
            val objectId = optNonNullString(o, "OBJECT_ID")
            val name = bestEffortName ?: "CAT $catnum"
            val classification = optNonNullString(o, "CLASSIFICATION_TYPE").ifEmpty { "U" }

            val elements = OrbitalElements(
                name = name,
                catnum = catnum,
                epochYear = year,
                epochDay = day,
                meanMotion = requireDouble(o, "MEAN_MOTION"),
                eccentricity = requireDouble(o, "ECCENTRICITY"),
                inclination = requireDouble(o, "INCLINATION"),
                raan = requireDouble(o, "RA_OF_ASC_NODE"),
                argPerigee = requireDouble(o, "ARG_OF_PERICENTER"),
                meanAnomaly = requireDouble(o, "MEAN_ANOMALY"),
                bstar = optDouble(o, "BSTAR", 0.0),
                meanMotionDot = optDouble(o, "MEAN_MOTION_DOT", 0.0),
                meanMotionDdot = optDouble(o, "MEAN_MOTION_DDOT", 0.0),
                elementSetNo = optInt(o, "ELEMENT_SET_NO", 0),
                revAtEpoch = optInt(o, "REV_AT_EPOCH", 0),
                objectId = objectId,
                ephemerisType = optInt(o, "EPHEMERIS_TYPE", 0),
                classificationType = classification,
            )
            elements.validate()
            RecordOutcome.Ok(elements)
        } catch (e: JSONException) {
            RecordOutcome.Err(parsedCatnum, bestEffortName, e.message ?: "JSON error")
        } catch (e: IllegalArgumentException) {
            RecordOutcome.Err(parsedCatnum, bestEffortName, e.message ?: "Invalid value")
        } catch (e: java.time.DateTimeException) {
            RecordOutcome.Err(parsedCatnum, bestEffortName, e.message ?: "Invalid epoch date")
        }
    }

    private fun optNonNullString(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        val raw = o.opt(key) ?: return ""
        if (raw is JSONObject || raw is JSONArray) return ""
        return raw.toString().trim()
    }

    private fun requireNonNullString(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) throw IllegalArgumentException("Missing mandatory field: $key")
        val raw = o.get(key)
        if (raw !is String) throw IllegalArgumentException("Expected string for $key")
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Blank mandatory field: $key" }
        return trimmed
    }

    private fun requireDouble(o: JSONObject, key: String): Double {
        if (!o.has(key) || o.isNull(key)) throw IllegalArgumentException("Missing mandatory field: $key")
        return parseDoubleValue(o.get(key), key)
    }

    private fun optDouble(o: JSONObject, key: String, default: Double): Double {
        if (!o.has(key) || o.isNull(key)) return default
        val raw = o.get(key)
        if (raw is String && raw.isBlank()) return default
        return parseDoubleValue(raw, key)
    }

    private fun parseDoubleValue(raw: Any, key: String): Double = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull()
            ?: throw IllegalArgumentException("Non-numeric string for $key: $raw")
        else -> throw IllegalArgumentException("Expected number for $key")
    }

    private fun requireWholeLong(o: JSONObject, key: String): Long {
        if (!o.has(key) || o.isNull(key)) throw IllegalArgumentException("Missing mandatory field: $key")
        return parseWholeLongValue(o.get(key), key)
    }

    private fun optInt(o: JSONObject, key: String, default: Int): Int {
        if (!o.has(key) || o.isNull(key)) return default
        val raw = o.get(key)
        if (raw is String && raw.isBlank()) return default
        val value = parseWholeLongValue(raw, key)
        require(value in Int.MIN_VALUE..Int.MAX_VALUE) { "Integer out of range for $key: $value" }
        return value.toInt()
    }

    private fun parseWholeLongValue(raw: Any, key: String): Long = when (raw) {
        is Int -> raw.toLong()
        is Long -> raw
        is Number -> {
            val d = raw.toDouble()
            require(d.isFinite() && d == kotlin.math.truncate(d) && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
                "Expected integer for $key: $raw"
            }
            d.toLong()
        }
        is String -> raw.trim().toLongOrNull()
            ?: throw IllegalArgumentException("Expected integer string for $key: $raw")
        else -> throw IllegalArgumentException("Expected integer for $key")
    }

    /** Converts an ISO 8601 UTC epoch such as `2026-11-04T00:29:23.112096` to a year and a fractional day of year. */
    internal fun parseEpoch(text: String): Pair<Int, Double> {
        val m = EPOCH.matchEntire(text.trim()) ?: throw IllegalArgumentException("Bad epoch: $text")
        val (y, mo, d, h, mi, s) = m.destructured
        val date = LocalDate.of(y.toInt(), mo.toInt(), d.toInt())
        val fraction = m.groupValues[7].let { if (it.isEmpty()) 0.0 else it.toDouble() }
        val time = LocalTime.of(h.toInt(), mi.toInt(), s.toInt())
        val secondsOfDay = time.toSecondOfDay() + fraction
        return date.year to (date.dayOfYear + secondsOfDay / 86400.0)
    }
}

/**
 * Reads three-line element sets (name, line 1, line 2), as used by AMSAT's and OscarWatch's lists.
 *
 * Lines are matched by their leading "1 " and "2 ", so stray blank lines or text are skipped, and a record that the
 * library cannot parse is skipped and recorded in [ParsedKeps.rejected]. Supports classic 5-digit and Alpha-5
 * (100000–339999) catalogue numbers.
 */
object TleTextParser {

    fun parse(text: String): ParsedKeps {
        val lines = text.removePrefix("\uFEFF").lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.toList()
        val elements = ArrayList<OrbitalElements>()
        val rejected = ArrayList<RejectedRecord>()
        var i = 0
        var recordIndex = 0
        while (i + 2 < lines.size) {
            if (lines[i + 1].startsWith("1 ") && lines[i + 2].startsWith("2 ")) {
                if (recordIndex >= OmmJsonParser.MAX_RECORDS) {
                    throw InvalidKepsException("TLE bulletin exceeds maximum record limit (${OmmJsonParser.MAX_RECORDS})")
                }
                val name = lines[i].trim()
                val l1 = lines[i + 1]
                val l2 = lines[i + 2]
                val parsed = try {
                    val tle = TLE(arrayOf<String?>(lines[i], l1, l2))
                    val classification = l1.getOrNull(7)?.takeIf { !it.isWhitespace() }?.toString() ?: "U"
                    val rawDesignator = if (l1.length >= 17) l1.substring(9, 17).trim() else ""
                    val ephemeris = if (l1.length >= 63) l1[62].digitToIntOrNull() ?: 0 else 0
                    OrbitalElements.from(tle).copy(
                        objectId = formatCosparId(rawDesignator),
                        ephemerisType = ephemeris,
                        classificationType = classification,
                    ).also { it.validate() }
                } catch (e: RuntimeException) {
                    val catnum = runCatching { if (l1.length >= 7) TLE.parseCatalogueNumber(l1.substring(2, 7)) else null }.getOrNull()
                    rejected.add(
                        RejectedRecord(
                            index = recordIndex,
                            catnum = catnum,
                            name = name.ifEmpty { null },
                            reason = e.message ?: e.javaClass.simpleName,
                        )
                    )
                    null
                }
                if (parsed != null) elements.add(parsed)
                recordIndex++
                i += 3
            } else {
                i++
            }
        }
        return ParsedKeps(elements, rejected.size, rejected, detectedFormat = KepsFormat.TLE_TEXT)
    }

    /** Formats a TLE 8-char international designator such as `74089B` into `1974-089B`. */
    internal fun formatCosparId(raw: String): String {
        val s = raw.trim()
        if (s.length < 3) return s
        val yy = s.substring(0, 2).toIntOrNull() ?: return s
        val year = if (yy < 57) 2000 + yy else 1900 + yy
        return "$year-${s.substring(2)}"
    }
}
