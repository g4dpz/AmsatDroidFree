// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.satellite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min

/**
 * The footprint circle against coordinates written by the code on master before the flat-array rewrite (6b29d30), from
 * `SatPos.rangeCircle` as it was then. This is the independent check on the trigonometry: `rangeCircle` is now built
 * from the same calculation as `rangeCircleFlat`, so comparing those two with each other (as `MapProjectionTest` does)
 * checks the projection and the indexing, not the maths. The file holds every 15 degrees of azimuth and the awkward ones
 * (1, 2, 89, 91, 179, 181, 269, 271, 358, 359) at an ordinary, a southern, two polar and a geostationary position.
 */
class RangeCircleGoldenTest {
    /**
     * Degrees. Latitudes match to 1e-9, but at azimuth 180 for Sydney and the geostationary point `num / den` is
     * exactly 1.0, where `SatPos` picks between `longitude - acos(...)` and plain `longitude` by the last bit of
     * `sin` and `cos`, which differs between CPUs. The two answers are 8.5e-7 degrees apart; 1e-5 is about 1 m.
     */
    private val LON_TOLERANCE = 1e-5

    private data class Row(val lat: Double, val lon: Double, val altitude: Double, val azimuth: Int, val expLat: Double, val expLon: Double)

    private val rows: List<Row> by lazy {
        javaClass.classLoader!!.getResourceAsStream("rangecircle_golden.txt")!!.bufferedReader().use { it.readLines() }.filterNot { it.startsWith("#") || it.isBlank() }.map { line ->
            val p = line.trim().split(' ')
            Row(p[0].toDouble(), p[1].toDouble(), p[2].toDouble(), p[3].toInt(), p[4].toDouble(), p[5].toDouble())
        }
    }

    private fun lonGap(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return min(d, 360.0 - d)
    }

    @Test
    fun theFootprintMatchesWhatMasterWroteBeforeTheRewrite() {
        assertTrue("golden rows read", rows.size > 150)
        val grouped = rows.groupBy { Triple(it.lat, it.lon, it.altitude) }
        for ((pos, list) in grouped) {
            val pair = SatPos().apply {
                latitude = Math.toRadians(pos.first); longitude = Math.toRadians(pos.second); altitude = pos.third
            }
            val boxed = pair.rangeCircle
            val flat = pair.rangeCircleFlat()
            for (r in list) {
                val where = "at ${pos.first}, ${pos.second}, ${pos.third} km, azimuth ${r.azimuth}"
                assertEquals("rangeCircle latitude $where", r.expLat, boxed[r.azimuth][0], 1e-9)
                assertEquals("rangeCircle longitude $where", 0.0, lonGap(r.expLon, boxed[r.azimuth][1]), LON_TOLERANCE)
                assertEquals("rangeCircleFlat latitude $where", r.expLat, flat[2 * r.azimuth], 1e-9)
                assertEquals("rangeCircleFlat longitude $where", 0.0, lonGap(r.expLon, flat[2 * r.azimuth + 1]), LON_TOLERANCE)
            }
        }
    }
}
