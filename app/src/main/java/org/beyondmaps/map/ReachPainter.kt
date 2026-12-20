package org.beyondmaps.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Mercator
import org.beyondmaps.data.Reach
import org.beyondmaps.palette.Shades
import kotlin.math.max

/**
 * Paints how far one gets as one picture, the nearer bands over the farther ones. By public transport it is what one
 * walks around each stop with the time left: thousands of discs, which drawn one by one would darken one another.
 */
object ReachPainter {
    private const val WALK = 1.25
    private const val MAX_WALK_M = 900.0
    private const val SIZE = 1_600

    /** The streets have to be read through it. */
    const val OPACITY = 0.66f
    private const val OTHER_NIGHT = 0xFF26293A.toInt()

    /**
     * The colors of the bands as they come out on the map, for its legend: over the ground, and at night in the light of
     * Mapbox Standard, which dims them a little.
     */
    fun shown(shades: Shades, standard: Boolean): List<Int> {
        // The other maps have a night of their own, darker and bluer.
        val ground = if (shades.dark && !standard) OTHER_NIGHT else shades.map.land
        val light = if (shades.dark && standard) 0.84f else 1f
        return shades.map.reach.map { c -> (16 downTo 0 step 8).fold(0xFF) { out, at -> out shl 8 or (((c shr at and 0xFF) * OPACITY + (ground shr at and 0xFF) * (1 - OPACITY)) * light).toInt() } }
    }

    fun paint(r: Reach, shades: Shades): Pair<Bitmap, Bounds> {
        // Trains go far: what is beyond a region is left to the list.
        val near = r.stops.filter { Geodesy.quick(it.at, r.from) < 60_000 }
        val margin = if (r.areas.isEmpty()) MAX_WALK_M * 1.1 else 50.0
        val all = Bounds.of(near.map { it.at } + r.areas.flatten().flatten() + r.from)!!
        val corner = Geodesy.boundsAround(LatLon(all.south, all.west), margin)
        val other = Geodesy.boundsAround(LatLon(all.north, all.east), margin)
        val (west, north) = Mercator.world(LatLon(other.north, corner.west))
        val (east, south) = Mercator.world(LatLon(corner.south, other.east))
        // Square, as the world is in this projection: a circle stays one.
        val side = max(east - west, south - north)
        val scale = SIZE / side
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun x(p: Pair<Double, Double>) = ((p.first - west) * scale).toFloat()
        fun y(p: Pair<Double, Double>) = ((p.second - north) * scale).toFloat()
        for (band in r.bands.indices.reversed()) {
            paint.color = shades.map.reach[band]
            r.areas.getOrNull(band)?.let { rings ->
                // Holes are rings too: what is inside an odd number of them is reached.
                val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
                for (ring in rings) {
                    ring.forEachIndexed { i, at -> Mercator.world(at).let { if (i == 0) path.moveTo(x(it), y(it)) else path.lineTo(x(it), y(it)) } }
                    path.close()
                }
                canvas.drawPath(path, paint)
                return@let
            }
            if (r.areas.isNotEmpty()) continue
            fun disc(at: LatLon, seconds: Double) {
                if (seconds <= 0) return
                val meters = (seconds * WALK).coerceAtMost(MAX_WALK_M)
                val pixels = meters / (Mercator.metersPerPixel(at.lat, 0.0) * Mercator.TILE_PX) * scale
                Mercator.world(at).let { canvas.drawCircle(x(it), y(it), pixels.toFloat().coerceAtLeast(1.5f), paint) }
            }
            val limit = r.bands[band] * 60.0
            for (s in near) disc(s.at, limit - s.minutes * 60)
            disc(r.from, limit)
        }
        val top = Mercator.point(west, north)
        val bottom = Mercator.point(west + side, north + side)
        return bitmap to Bounds(bottom.lat, top.lon, top.lat, bottom.lon)
    }
}
