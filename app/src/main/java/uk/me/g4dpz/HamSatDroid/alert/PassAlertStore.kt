// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.alert

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uk.me.g4dpz.HamSatDroid.data.FileStore
import java.io.IOException

/**
 * The pass alerts the user has set, kept as JSON in `alerts.json` through [FileStore]. Reading never throws: a
 * missing, corrupt or wrong-schema file gives an empty list. Writes are atomic. It only stores; scheduling the
 * alarms is `PassAlertScheduler`'s job.
 *
 * Writes ([add], [remove], [pruneEnded]) throw [IOException] when the file cannot be written (storage full, for
 * example). Kotlin does not make callers handle it, so every caller at a boundary (a click handler, a broadcast
 * receiver) must catch it: an uncaught IOException there ends the process.
 */
class PassAlertStore(private val files: FileStore) {

    private val lock = Any()
    private var cachedAlerts: List<PassAlert>? = null
    private var cachedLastModified: Long? = null

    fun all(): List<PassAlert> = synchronized(lock) { readAllLocked() }

    private fun readAllLocked(): List<PassAlert> {
        val modified = files.lastModified(FILE)
        val cached = cachedAlerts
        if (cached != null && modified == cachedLastModified) return cached
        val decoded = files.readTextOrNull(FILE)?.let(::decode) ?: emptyList()
        cachedAlerts = decoded
        cachedLastModified = modified
        return decoded
    }

    fun contains(id: Int): Boolean = all().any { it.id == id }

    /**
     * The stored alerts for the pass of [catnum] running from [aosMillis] to [losMillis]. Usually none or one, but a
     * device that set an alert from both screens before passes were matched by overlap can hold two for one pass.
     */
    fun findAll(catnum: Int, aosMillis: Long, losMillis: Long): List<PassAlert> =
        all().filter { it.isSamePass(catnum, aosMillis, losMillis) }

    /**
     * Stores [alert]. Any alert already stored for the same pass (see [PassAlert.isSamePass]) is replaced, so a pass
     * predicted again a few seconds different does not get a second alert.
     *
     * @return the alerts that were replaced; their alarms and notifications are registered under their own ids, so
     *   the caller should cancel them
     */
    @Throws(IOException::class)
    fun add(alert: PassAlert): List<PassAlert> = synchronized(lock) {
        val (replaced, kept) = readAllLocked().partition { it.id == alert.id || it.isSamePass(alert) }
        writeLocked(kept + alert)
        replaced.filterNot { it == alert }
    }

    @Throws(IOException::class)
    fun remove(id: Int) = removeAll(setOf(id))

    /** Removes every alert whose id is in [ids], in one write. */
    @Throws(IOException::class)
    fun removeAll(ids: Set<Int>) = synchronized(lock) {
        val all = readAllLocked()
        val remaining = all.filterNot { it.id in ids }
        if (remaining.size != all.size) writeLocked(remaining)
    }

    /** Drops alerts whose pass has ended, and returns what was removed (so the caller can cancel their alarms). */
    @Throws(IOException::class)
    fun pruneEnded(nowMillis: Long): List<PassAlert> = synchronized(lock) {
        val all = readAllLocked()
        val (ended, keep) = all.partition { it.hasEnded(nowMillis) }
        if (ended.isNotEmpty()) writeLocked(keep)
        ended
    }

    @Throws(IOException::class)
    private fun writeLocked(alerts: List<PassAlert>) {
        files.writeTextAtomic(FILE, encode(alerts))
        cachedAlerts = alerts
        cachedLastModified = files.lastModified(FILE)
    }

    internal fun encode(alerts: List<PassAlert>): String {
        val array = JSONArray()
        for (a in alerts) {
            array.put(
                JSONObject()
                    .put("catnum", a.catnum).put("satName", a.satName)
                    .put("aos", a.aosMillis).put("los", a.losMillis)
                    .put("maxEl", a.maxElDeg).put("aosAz", a.aosAz).put("losAz", a.losAz)
            )
        }
        return JSONObject().put("schema", SCHEMA).put("alerts", array).toString()
    }

    private fun decode(text: String): List<PassAlert>? = try {
        val root = JSONObject(text)
        if (root.optInt("schema") != SCHEMA) return null
        val array = root.getJSONArray("alerts")
        buildList {
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                add(
                    PassAlert(
                        catnum = o.getInt("catnum"), satName = o.getString("satName"),
                        aosMillis = o.getLong("aos"), losMillis = o.getLong("los"),
                        maxElDeg = o.getDouble("maxEl"), aosAz = o.getInt("aosAz"), losAz = o.getInt("losAz"),
                    )
                )
            }
        }
    } catch (e: JSONException) {
        null
    }

    private companion object {
        const val FILE = "alerts.json"
        const val SCHEMA = 1
    }
}
