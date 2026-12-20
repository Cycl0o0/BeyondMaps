package org.beyondmaps.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Distances and bearings on the WGS 84 ellipsoid. */
object Geodesy {
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563
    private const val B = A * (1 - F)

    /** Meters per degree of latitude (mean Earth radius). */
    const val METERS_PER_DEGREE = 111_195.08

    /** Meters between two positions (Vincenty's inverse formula; a sphere where it does not converge). */
    fun distance(a: LatLon, b: LatLon): Double {
        if (a == b) return 0.0
        val l = rad(b.lon - a.lon)
        val u1 = atan((1 - F) * tan(rad(a.lat)))
        val u2 = atan((1 - F) * tan(rad(b.lat)))
        val (su1, cu1) = sin(u1) to cos(u1)
        val (su2, cu2) = sin(u2) to cos(u2)
        var lambda = l
        repeat(60) {
            val (sl, cl) = sin(lambda) to cos(lambda)
            val ss = hypot(cu2 * sl, cu1 * su2 - su1 * cu2 * cl)
            if (ss == 0.0) return 0.0
            val cs = su1 * su2 + cu1 * cu2 * cl
            val sigma = atan2(ss, cs)
            val sa = cu1 * cu2 * sl / ss
            val c2a = 1 - sa * sa
            val c2sm = if (c2a == 0.0) 0.0 else cs - 2 * su1 * su2 / c2a
            val c = F / 16 * c2a * (4 + F * (4 - 3 * c2a))
            val previous = lambda
            lambda = l + (1 - c) * F * sa * (sigma + c * ss * (c2sm + c * cs * (-1 + 2 * c2sm * c2sm)))
            if (abs(lambda - previous) < 1e-12) {
                val uu = c2a * (A * A - B * B) / (B * B)
                val aa = 1 + uu / 16384 * (4096 + uu * (-768 + uu * (320 - 175 * uu)))
                val bb = uu / 1024 * (256 + uu * (-128 + uu * (74 - 47 * uu)))
                val ds = bb * ss * (c2sm + bb / 4 * (cs * (-1 + 2 * c2sm * c2sm) - bb / 6 * c2sm * (-3 + 4 * ss * ss) * (-3 + 4 * c2sm * c2sm)))
                return B * aa * (sigma - ds)
            }
        }
        val h = sin(rad(b.lat - a.lat) / 2).let { it * it } + cos(rad(a.lat)) * cos(rad(b.lat)) * sin(l / 2).let { it * it }
        return 2 * 6_371_008.8 * asin(sqrt(h))
    }

    /** Initial bearing from [a] to [b], in degrees clockwise from north, in 0..<360. */
    fun bearing(a: LatLon, b: LatLon): Double {
        val (p1, p2, dl) = Triple(rad(a.lat), rad(b.lat), rad(b.lon - a.lon))
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (atan2(y, x) * 180 / PI + 360) % 360
    }

    /** The position reached from [from] after [meters] on [bearing]. */
    fun destination(from: LatLon, bearing: Double, meters: Double): LatLon {
        val d = meters / 6_371_008.8
        val (p, l, t) = Triple(rad(from.lat), rad(from.lon), rad(bearing))
        val p2 = asin(sin(p) * cos(d) + cos(p) * sin(d) * cos(t))
        val l2 = l + atan2(sin(t) * sin(d) * cos(p), cos(d) - sin(p) * sin(p2))
        return LatLon(p2 * 180 / PI, ((l2 * 180 / PI) + 540) % 360 - 180)
    }

    /** The box holding the circle of [radiusM] around [center]. */
    fun boundsAround(center: LatLon, radiusM: Double): Bounds {
        val dLat = radiusM / METERS_PER_DEGREE
        val dLon = radiusM / (METERS_PER_DEGREE * cos(rad(center.lat)).coerceAtLeast(0.01))
        return Bounds(
            (center.lat - dLat).coerceAtLeast(-90.0), (center.lon - dLon).coerceAtLeast(-180.0),
            (center.lat + dLat).coerceAtMost(90.0), (center.lon + dLon).coerceAtMost(180.0),
        )
    }

    /** Length of a line. */
    fun length(points: List<LatLon>): Double {
        var sum = 0.0
        for (i in 1 until points.size) sum += quick(points[i - 1], points[i])
        return sum
    }

    /** Meters between two near positions, on a plane: for lines of thousands of points. */
    fun quick(a: LatLon, b: LatLon): Double =
        hypot((b.lon - a.lon) * cos(rad((a.lat + b.lat) / 2)), b.lat - a.lat) * METERS_PER_DEGREE

    /** The nearest point of segment [a]–[b] to [p]: how far along it (0..1), and how far from it in meters. */
    fun project(p: LatLon, a: LatLon, b: LatLon): Pair<Double, Double> {
        val k = cos(rad(a.lat))
        val bx = (b.lon - a.lon) * k * METERS_PER_DEGREE
        val by = (b.lat - a.lat) * METERS_PER_DEGREE
        val px = (p.lon - a.lon) * k * METERS_PER_DEGREE
        val py = (p.lat - a.lat) * METERS_PER_DEGREE
        val len2 = bx * bx + by * by
        val t = if (len2 < 1e-12) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return t to hypot(px - t * bx, py - t * by)
    }

    fun between(a: LatLon, b: LatLon, t: Double): LatLon = LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)

    private fun rad(degrees: Double) = degrees * PI / 180
}
