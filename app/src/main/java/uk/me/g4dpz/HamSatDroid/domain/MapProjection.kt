// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import uk.me.g4dpz.satellite.AbstractSatellite
import uk.me.g4dpz.satellite.GroundStationPosition
import uk.me.g4dpz.satellite.SatPos
import uk.me.g4dpz.satellite.Satellite
import java.time.Instant
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A point on the Earth. [longitudeDeg] is east-positive and may be given as -180..180 or as 0..360 (the prediction
 * code reports 0..360).
 */
data class GeoPoint(val latitudeDeg: Double, val longitudeDeg: Double)

/** A ground-track sample tagged with its timestamp, so a live track can slide forward instead of recalculating all points. */
data class TimedGeoPoint(val timeMillis: Long, val point: GeoPoint)

/**
 * One piece of the world picture and where it goes on the map, in whole pixels: [srcWidth] columns of the picture from
 * [srcX] are drawn into [dstWidth] columns of the map from [dstX].
 */
data class PicturePiece(val srcX: Int, val srcWidth: Int, val dstX: Int, val dstWidth: Int)

/**
 * Maps latitude and longitude onto the flat world map, a plate carree picture with the date line at the left and right
 * edges, longitude 0 in the middle and north at the top. These are the formulas of the original map view.
 */
object MapProjection {

    private fun normalise(longitudeDeg: Double): Double = ((longitudeDeg % 360.0) + 360.0) % 360.0

    /**
     * Horizontal position in a map [mapWidth] units wide, with [centreDeg] (a longitude, default 0) in the middle. The
     * map wraps round: the longitude [centreDeg] + 180 is at the right edge, and the picture is turned about so that
     * what falls off one edge appears at the other. With the default centre this is the original projection.
     */
    fun x(longitudeDeg: Double, mapWidth: Double, centreDeg: Double = 0.0): Double {
        val lon = normalise(longitudeDeg - centreDeg)
        // 0..180 is the eastern half (right of the middle), the rest is the western half (left of the middle)
        val shifted = if (lon <= 180.0) lon + 180.0 else lon - 180.0
        return shifted * (mapWidth / 360.0)
    }

    /**
     * How to draw the world picture, [pictureWidth] pixels wide with longitude -180 at its left edge, onto a map
     * [mapWidth] pixels wide with [centreDeg] in the middle. The map's left edge is the longitude [centreDeg] - 180,
     * which is some way along the picture, so the picture is drawn in two pieces: from that point to its right edge,
     * then from its left edge up to that point. With a centre of 0 (or 360, -360) that point is the left edge and the
     * result is the one piece the original map drew.
     *
     * The split on the map comes from the exact longitude (so the picture lines up with [x] to within half a pixel);
     * the split in the picture is rounded to a picture pixel. The pieces share the split, so there is no gap or overlap.
     * A piece that would be less than one map pixel wide is left out; the other piece then fills the map.
     */
    fun picturePieces(centreDeg: Double, pictureWidth: Int, mapWidth: Int): List<PicturePiece> {
        require(pictureWidth > 0 && mapWidth > 0) { "sizes must be positive" }
        val fromLeft = normalise(centreDeg) / 360.0 // how far along the picture the map's left edge is
        val srcSplit = (fromLeft * pictureWidth).roundToInt() % pictureWidth
        if (srcSplit == 0) return listOf(PicturePiece(0, pictureWidth, 0, mapWidth))
        val dstSplit = ((1.0 - fromLeft) * mapWidth).roundToInt().coerceIn(0, mapWidth)
        return listOf(
            PicturePiece(srcSplit, pictureWidth - srcSplit, 0, dstSplit),
            PicturePiece(0, srcSplit, dstSplit, mapWidth - dstSplit),
        ).filter { it.srcWidth > 0 && it.dstWidth > 0 }
    }

    /** Vertical position (0 at the north pole) in a map [mapHeight] units high. */
    fun y(latitudeDeg: Double, mapHeight: Double): Double = (90.0 - latitudeDeg) * (mapHeight / 180.0)

    /**
     * The points as lines drawn on the map, as x,y pairs. A line is broken wherever it would jump across the map
     * (the track crossing the date line), so no line is drawn across the whole picture. As in the original, y is
     * rounded to a whole unit.
     *
     * The original decided "jump" as more than 180 units whatever the map's width, which only suited a map 360 units
     * wide; here a jump is more than half the map's width, the same thing at every size.
     *
     * The app draws with [tracePolylinesFlat]; this stays, unused by the app, as the plain version the flat path is
     * checked against in `MapProjectionTest`. Do not "optimise" it.
     */
    fun polylines(
        points: List<GeoPoint>,
        mapWidth: Double,
        mapHeight: Double,
        centreDeg: Double = 0.0,
    ): List<FloatArray> {
        val lines = ArrayList<FloatArray>()
        var current = ArrayList<Float>()
        var oldX = 0f
        for ((i, p) in points.withIndex()) {
            val px = x(p.longitudeDeg, mapWidth, centreDeg).toFloat()
            val py = y(p.latitudeDeg, mapHeight).roundToInt().toFloat()
            if (i == 0 || abs(px - oldX) > mapWidth / 2.0) {
                if (current.size >= 2) lines.add(current.toFloatArray())
                current = ArrayList()
            }
            current.add(px)
            current.add(py)
            oldX = px
        }
        if (current.size >= 2) lines.add(current.toFloatArray())
        return lines
    }

    /**
     * Streams the same move/line sequence as [polylines] without allocating intermediate float lists or arrays.
     */
    inline fun tracePolylines(
        points: List<GeoPoint>,
        mapWidth: Double,
        mapHeight: Double,
        centreDeg: Double = 0.0,
        onMove: (Float, Float) -> Unit,
        onLine: (Float, Float) -> Unit,
    ) {
        val halfWidth = mapWidth / 2.0
        var oldX = 0f
        for (i in points.indices) {
            val p = points[i]
            val px = x(p.longitudeDeg, mapWidth, centreDeg).toFloat()
            val py = y(p.latitudeDeg, mapHeight).roundToInt().toFloat()
            if (i == 0 || abs(px - oldX) > halfWidth) onMove(px, py) else onLine(px, py)
            oldX = px
        }
    }

    /**
     * Streams move/line operations from a flat `[lat0, lon0, lat1, lon1, ...]` array (such as `SatPos.rangeCircleFlat()`)
     * directly into a Canvas [Path] without allocating per-point `GeoPoint` or polyline arrays.
     */
    inline fun tracePolylinesFlat(
        latLonDeg: DoubleArray,
        mapWidth: Double,
        mapHeight: Double,
        centreDeg: Double = 0.0,
        onMove: (Float, Float) -> Unit,
        onLine: (Float, Float) -> Unit,
    ) {
        val halfWidth = mapWidth / 2.0
        var oldX = 0f
        val count = latLonDeg.size / 2
        for (i in 0 until count) {
            val px = x(latLonDeg[2 * i + 1], mapWidth, centreDeg).toFloat()
            val py = y(latLonDeg[2 * i], mapHeight).roundToInt().toFloat()
            if (i == 0 || abs(px - oldX) > halfWidth) onMove(px, py) else onLine(px, py)
            oldX = px
        }
    }

    /**
     * Where the ground track of [satellite] goes from [from] for [minutes] minutes, one point every [stepSeconds].
     * Use a ground station of your own for this call: the prediction code writes into it.
     */
    fun groundTrack(
        satellite: Satellite,
        station: GroundStationPosition,
        from: Instant,
        minutes: Int,
        stepSeconds: Int = 30,
    ): List<GeoPoint> {
        val start = from.toEpochMilli()
        val end = start + minutes * 60_000L
        val stepMs = stepSeconds * 1000L
        val expected = if (stepMs > 0 && end > start) ((end - start + stepMs - 1) / stepMs).toInt() else 0
        val out = ArrayList<GeoPoint>(expected)
        val scratch = SatPos()
        var t = start
        while (t < end) {
            out.add(subPointAt(satellite, station, t, scratch))
            t += stepMs
        }
        return out
    }

    /**
     * Advances a timed ground track to cover `[fromMillis, fromMillis + minutes)`, reusing points already in [existing]
     * and propagating only the new tail. Falls back to a full calculation when [existing] is empty or has no overlap.
     */
    fun slideGroundTrack(
        existing: List<TimedGeoPoint>,
        satellite: Satellite,
        station: GroundStationPosition,
        fromMillis: Long,
        minutes: Int,
        stepSeconds: Int = 30,
    ): List<TimedGeoPoint> {
        val end = fromMillis + minutes * 60_000L
        val stepMs = stepSeconds * 1000L
        if (stepMs <= 0 || end <= fromMillis) return emptyList()
        val expected = ((end - fromMillis + stepMs - 1) / stepMs).toInt()
        val scratch = SatPos()
        val out = ArrayList<TimedGeoPoint>(expected)
        // Only reuse cached samples when the requested start sits inside [existing.first, existing.last]: a backward
        // wall-clock jump (fromMillis < existing.first) recalculates from fromMillis so leading samples aren't lost.
        // For unaligned refreshes (e.g. cached at 0, 30s, 60s and refreshed at 30.001s), retain the cached sample
        // immediately before fromMillis (within one step) so the leading segment behind the live marker isn't dropped.
        if (existing.isNotEmpty() && existing.first().timeMillis <= fromMillis && existing.last().timeMillis >= fromMillis) {
            var leadIdx = -1
            for (idx in existing.indices) {
                if (existing[idx].timeMillis <= fromMillis) leadIdx = idx else break
            }
            if (leadIdx >= 0 && fromMillis - existing[leadIdx].timeMillis < stepMs) {
                for (idx in leadIdx until existing.size) {
                    val sample = existing[idx]
                    if (sample.timeMillis < end) out.add(sample) else break
                }
            }
        }
        var t = if (out.isEmpty()) fromMillis else out.last().timeMillis + stepMs
        while (t < end) {
            out.add(TimedGeoPoint(t, subPointAt(satellite, station, t, scratch)))
            t += stepMs
        }
        return out
    }

    private fun subPointAt(
        satellite: Satellite,
        station: GroundStationPosition,
        timeMillis: Long,
        scratch: SatPos,
    ): GeoPoint {
        val pos = if (satellite is AbstractSatellite) {
            satellite.calculateGroundTrackAt(timeMillis, scratch)
        } else {
            satellite.getPosition(station, Date(timeMillis))
        }
        return GeoPoint(Math.toDegrees(pos.latitude), Math.toDegrees(pos.longitude))
    }

    /**
     * The edge of the area from which the satellite can be seen, from `SatPos.rangeCircle` (rows of lat, lon in degrees).
     *
     * The app draws with [tracePolylinesFlat] and `SatPos.rangeCircleFlat()`, which build no objects per point. This and
     * [polylines] stay, unused by the app, as the plain version that `MapProjectionTest` checks the flat path against
     * point for point (the projection and the indexing; the footprint's own maths is pinned by `RangeCircleGoldenTest`).
     * Do not "optimise" them: that would remove that check.
     */
    fun footprint(rangeCircle: Array<DoubleArray>): List<GeoPoint> = rangeCircle.map { GeoPoint(it[0], it[1]) }
}
