// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import uk.me.g4dpz.satellite.SatPassTime
import java.io.IOException
import java.util.Date

/** One saved pass together with the satellite it belongs to (in schema 2 a list may mix several satellites). */
data class StoredPass(
    val catnum: Int,
    val satName: String,
    val pass: SatPassTime,
)

/**
 * The last calculated pass list, kept so it can be shown again after the app restarts. The passes are held once, in
 * [entries], each with its satellite; [passes] is derived from them, so the two cannot disagree.
 */
data class StoredPasses(
    val catnum: Int,
    val satName: String,
    /** When the calculation was done. */
    val computedAtMillis: Long,
    /** How many hours ahead were asked for (0 means "next pass only"). */
    val hoursAhead: Int,
    /** Whether the list belongs to One satellite mode or My satellites (merged) mode. */
    val mode: PassesMode,
    /** Each pass with the satellite it belongs to. */
    val entries: List<StoredPass>,
) {
    /** A One satellite list: every pass belongs to [catnum]. */
    constructor(catnum: Int, satName: String, computedAtMillis: Long, hoursAhead: Int, passes: List<SatPassTime>) :
        this(catnum, satName, computedAtMillis, hoursAhead, PassesMode.ONE, passes.map { StoredPass(catnum, satName, it) })

    val passes: List<SatPassTime> get() = entries.map { it.pass }

    companion object {
        fun merged(computedAtMillis: Long, hoursAhead: Int, entries: List<StoredPass>) = StoredPasses(
            catnum = 0,
            satName = "",
            computedAtMillis = computedAtMillis,
            hoursAhead = hoursAhead,
            mode = PassesMode.MINE,
            entries = entries,
        )
    }
}

/**
 * Stores the last pass list as JSON in `passes.json`. This replaces the Java-serialized `prefs.bin` of earlier
 * versions. Reading never throws: a missing, corrupt or wrong-schema file gives null and the app starts with an empty
 * list. Writes are atomic.
 *
 * Schema 2 adds `mode` (`ONE` or `MINE`) and per-pass `catnum`/`satName`. Schema 1 files (written by 2.4.0 and
 * earlier) are still read as [PassesMode.ONE].
 */
class PassStore(private val files: FileStore) {

    @Throws(IOException::class)
    fun save(stored: StoredPasses) {
        files.writeTextAtomic(FILE, encode(stored))
    }

    fun load(): StoredPasses? = files.readTextOrNull(FILE)?.let(::decode)

    fun clear() {
        files.delete(FILE)
    }

    internal fun encode(s: StoredPasses): String {
        val array = JSONArray()
        for (entry in s.entries) {
            val p = entry.pass
            array.put(
                JSONObject()
                    .put("catnum", entry.catnum)
                    .put("satName", entry.satName)
                    .put("start", p.startTime.time)
                    .put("end", p.endTime.time)
                    .put("tca", p.tca.time)
                    .put("pole", p.polePassed ?: JSONObject.NULL)
                    .put("aos", p.aosAzimuth)
                    .put("los", p.losAzimuth)
                    .put("maxEl", p.maxEl)
            )
        }
        return JSONObject()
            .put("schema", SCHEMA)
            .put("mode", s.mode.name)
            .put("catnum", s.catnum)
            .put("satName", s.satName)
            .put("computedAtMillis", s.computedAtMillis)
            .put("hoursAhead", s.hoursAhead)
            .put("passes", array)
            .toString()
    }

    internal fun decode(text: String): StoredPasses? = try {
        val root = JSONObject(text)
        when (root.getInt("schema")) {
            SCHEMA_V1 -> decodeV1(root)
            SCHEMA -> decodeV2(root)
            else -> null
        }
    } catch (e: JSONException) {
        null
    }

    private fun decodeV1(root: JSONObject): StoredPasses {
        val catnum = root.getInt("catnum")
        val satName = root.getString("satName")
        val array = root.getJSONArray("passes")
        val entries = ArrayList<StoredPass>(array.length())
        for (i in 0 until array.length()) {
            decodePass(array.getJSONObject(i))?.let { entries.add(StoredPass(catnum, satName, it)) }
        }
        return StoredPasses(
            catnum = catnum,
            satName = satName,
            computedAtMillis = root.getLong("computedAtMillis"),
            hoursAhead = root.getInt("hoursAhead"),
            mode = PassesMode.ONE,
            entries = entries,
        )
    }

    private fun decodeV2(root: JSONObject): StoredPasses? {
        val mode = PassesMode.entries.firstOrNull { it.name == root.getString("mode") } ?: return null
        val catnum = root.optInt("catnum", 0)
        val satName = root.optString("satName", "")
        val array = root.getJSONArray("passes")
        val entries = ArrayList<StoredPass>(array.length())
        for (i in 0 until array.length()) {
            // A damaged entry makes the whole file unusable, as every other check here does: a shorter list shown
            // as if complete would be worse than starting empty
            val obj = array.getJSONObject(i)
            val pass = decodePass(obj) ?: return null
            entries.add(StoredPass(obj.getInt("catnum"), obj.getString("satName"), pass))
        }
        return StoredPasses(
            catnum = catnum,
            satName = satName,
            computedAtMillis = root.getLong("computedAtMillis"),
            hoursAhead = root.getInt("hoursAhead"),
            mode = mode,
            entries = entries,
        )
    }

    private fun decodePass(o: JSONObject): SatPassTime? = try {
        val start = o.getLong("start")
        val end = o.getLong("end")
        require(end >= start)
        SatPassTime(
            Date(start), Date(end), Date(o.getLong("tca")),
            if (o.isNull("pole")) null else o.getString("pole"),
            o.getInt("aos"), o.getInt("los"), o.getDouble("maxEl"),
        )
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        const val FILE = "passes.json"
        private const val SCHEMA_V1 = 1
        private const val SCHEMA = 2
    }
}
