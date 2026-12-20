package org.beyondmaps.link

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToLong

/** Lines for the watch: written as Google's polylines, and thinned to what its small map can show. */
object Lines {
    fun encode(points: List<Spot>, precision: Int = 6): String {
        val factor = 10.0.pow(precision)
        val out = StringBuilder(points.size * 8)
        var lat = 0L
        var lon = 0L
        fun put(value: Long) {
            var v = if (value < 0) (value shl 1).inv() else value shl 1
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
                v = v shr 5
            }
            out.append((v.toInt() + 63).toChar())
        }
        for (p in points) {
            val a = (p.lat * factor).roundToLong()
            val o = (p.lon * factor).roundToLong()
            put(a - lat)
            put(o - lon)
            lat = a
            lon = o
        }
        return out.toString()
    }

    /** Reads as far as the text makes sense. */
    fun decode(text: String, precision: Int = 6): List<Spot> {
        val factor = 10.0.pow(precision)
        val out = ArrayList<Spot>(text.length / 6)
        var i = 0
        var lat = 0L
        var lon = 0L
        fun next(): Long? {
            var result = 0L
            var shift = 0
            while (true) {
                if (i >= text.length || shift > 60) return null
                val b = text[i++].code - 63
                if (b !in 0..63) return null
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) return if (result and 1L == 1L) (result shr 1).inv() else result shr 1
            }
        }
        while (i < text.length) {
            lat += next() ?: break
            lon += next() ?: break
            out += Spot(lat / factor, lon / factor)
        }
        return out
    }

    /** Douglas and Peucker's: the points that keep the line within [toleranceM] of what it was. */
    fun simplify(points: List<Spot>, toleranceM: Double): List<Spot> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        // Meters on a plane tangent to the middle of the line: good to a few centimeters over a city.
        val mid = points[points.size / 2]
        val ky = 111_320.0
        val kx = ky * cos(mid.lat * PI / 180)
        val xs = DoubleArray(points.size) { points[it].lon * kx }
        val ys = DoubleArray(points.size) { points[it].lat * ky }
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var worst = -1
            var far = toleranceM
            for (k in a + 1 until b) {
                val d = offset(xs[k], ys[k], xs[a], ys[a], xs[b], ys[b])
                if (d > far) {
                    far = d
                    worst = k
                }
            }
            if (worst >= 0) {
                keep[worst] = true
                stack.addLast(a to worst)
                stack.addLast(worst to b)
            }
        }
        return points.filterIndexed { k, _ -> keep[k] }
    }

    /** At most [most] points: the tolerance grows until the line fits. */
    fun fit(points: List<Spot>, most: Int, startM: Double = 2.0): List<Spot> {
        var tolerance = startM
        var out = simplify(points, tolerance)
        while (out.size > most && tolerance < 5_000) {
            tolerance *= 2
            out = simplify(points, tolerance)
        }
        return out
    }

    private fun offset(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val length = dx * dx + dy * dy
        if (length == 0.0) return hypot(x - ax, y - ay)
        val t = (((x - ax) * dx + (y - ay) * dy) / length).coerceIn(0.0, 1.0)
        return hypot(x - (ax + t * dx), y - (ay + t * dy))
    }
}
