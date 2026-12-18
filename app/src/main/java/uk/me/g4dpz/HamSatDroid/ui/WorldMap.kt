// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.domain.GeoPoint
import uk.me.g4dpz.HamSatDroid.domain.MapProjection
import kotlin.math.max
import kotlin.math.roundToInt

/** The width of the picture in pixels, used to scale the satellite and home icons with the map. */
private const val WORLD_PICTURE_WIDTH = 1280f

/**
 * The world map with the satellite's ground track (yellow), the area it can see (red), the home location and the
 * satellite itself. The picture is 2:1, so the map keeps that shape at any width.
 *
 * The track and footprint are drawn over a photograph, so in the light and dark themes they keep fixed colours. In
 * red night the photograph and icons are filtered to dim red, the track is drawn bright and thick, and the footprint
 * bright and dashed (see [ChartColors.RedNight]).
 *
 * Static layers (the ground track path, map pieces, home position, strokes) are built when the track, size, centre or
 * colours change. [footprintLatLon] and [satellite] are read at draw time so 1-second position updates redraw without
 * recomposing or rebuilding the track path.
 */
@Composable
fun WorldMap(
    track: List<GeoPoint>?,
    footprintLatLon: () -> DoubleArray?,
    satellite: () -> GeoPoint?,
    home: GeoPoint?,
    modifier: Modifier = Modifier,
    /** The longitude in the middle of the map; 0 is the original map, anything else wraps the picture round. */
    centreLongitudeDeg: Double = 0.0,
) {
    val world = ImageBitmap.imageResource(R.drawable.world)
    val satelliteIcon = ImageBitmap.imageResource(R.drawable.saticon)
    val homeIcon = ImageBitmap.imageResource(R.drawable.home)
    val density = LocalDensity.current.density
    val description = stringResource(R.string.map_description)
    val colors = chartColors()

    Box(
        modifier = modifier.fillMaxWidth().aspectRatio(2f).semantics { contentDescription = description }
            .drawWithCache {
                val w = size.width
                val h = size.height
                val wD = w.toDouble()
                val hD = h.toDouble()
                val strokeWidth = 2f * density
                val iconScale = max(w / WORLD_PICTURE_WIDTH, density * 0.75f)

                fun fillTrackPath(path: Path, points: List<GeoPoint>?) {
                    path.rewind()
                    if (points != null) {
                        MapProjection.tracePolylines(
                            points, wD, hD, centreLongitudeDeg,
                            onMove = path::moveTo, onLine = path::lineTo,
                        )
                    }
                }

                fun fillFootprintPath(path: Path, latLonDeg: DoubleArray?) {
                    path.rewind()
                    if (latLonDeg != null) {
                        MapProjection.tracePolylinesFlat(
                            latLonDeg, wD, hD, centreLongitudeDeg,
                            onMove = path::moveTo, onLine = path::lineTo,
                        )
                    }
                }

                val trackPath = Path().also { fillTrackPath(it, track) }
                val footprintPath = Path()
                var lastFootprint: DoubleArray? = null
                val homeAt = home?.let {
                    Pair(
                        MapProjection.x(it.longitudeDeg, wD, centreLongitudeDeg),
                        MapProjection.y(it.latitudeDeg, hD),
                    )
                }
                // The picture has longitude -180 at its left edge; with another centre it is drawn in two pieces.
                val mapWidthPx = w.roundToInt()
                val mapHeightPx = h.roundToInt()
                val pieces = MapProjection.picturePieces(centreLongitudeDeg, world.width, mapWidthPx)
                val trackStroke = Stroke(
                    width = strokeWidth * colors.trackWidthScale, cap = StrokeCap.Round, join = StrokeJoin.Round,
                )
                val footprintStroke = Stroke(
                    width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round,
                    pathEffect = if (colors.footprintDashed) {
                        PathEffect.dashPathEffect(floatArrayOf(6f * density, 4f * density))
                    } else {
                        null
                    },
                )
                val filter = colors.mapImageFilter

                fun DrawScope.icon(image: ImageBitmap, x: Double, y: Double) {
                    val iw = max(1, (image.width * iconScale).roundToInt())
                    val ih = max(1, (image.height * iconScale).roundToInt())
                    drawImage(
                        image,
                        srcSize = IntSize(image.width, image.height),
                        dstOffset = IntOffset((x - iw / 2.0).roundToInt(), (y - ih / 2.0).roundToInt()),
                        dstSize = IntSize(iw, ih),
                        colorFilter = colors.mapIconFilter,
                        filterQuality = FilterQuality.Medium,
                    )
                }

                onDrawBehind {
                    val currentFootprint = footprintLatLon()
                    if (currentFootprint !== lastFootprint) {
                        lastFootprint = currentFootprint
                        fillFootprintPath(footprintPath, currentFootprint)
                    }
                    for (piece in pieces) {
                        drawImage(
                            world,
                            srcOffset = IntOffset(piece.srcX, 0),
                            srcSize = IntSize(piece.srcWidth, world.height),
                            dstOffset = IntOffset(piece.dstX, 0),
                            dstSize = IntSize(piece.dstWidth, mapHeightPx),
                            colorFilter = filter,
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                    drawPath(trackPath, colors.mapTrack, style = trackStroke)
                    drawPath(footprintPath, colors.mapFootprint, style = footprintStroke)
                    homeAt?.let { icon(homeIcon, it.first, it.second) }
                    satellite()?.let { sat ->
                        icon(
                            satelliteIcon,
                            MapProjection.x(sat.longitudeDeg, wD, centreLongitudeDeg),
                            MapProjection.y(sat.latitudeDeg, hD),
                        )
                    }
                }
            },
    )
}
