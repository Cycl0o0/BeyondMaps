package org.beyondmaps.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

private fun rad(degrees: Double) = degrees * PI / 180
private fun deg(radians: Double) = radians * 180 / PI

/** A square of the map at a zoom level, as the services number them. */
data class Tile(val z: Int, val x: Int, val y: Int) {
    override fun toString() = "$z/$x/$y"

    /** The ground it covers. */
    val bounds: Bounds get() {
        val n = (1 shl z).toDouble()
        val corner = Mercator.point(x / n, y / n)
        val other = Mercator.point((x + 1) / n, (y + 1) / n)
        return Bounds(other.lat, corner.lon, corner.lat, other.lon)
    }
}

/** Web Mercator (EPSG:3857), the projection of map tiles. */
object Mercator {
    private const val MAX_LATITUDE = 85.051_128_779_806_59
    private const val RADIUS = 6_378_137.0
    const val TILE_PX = 256.0

    /** Where a point is on the square world: 0..1 to the east, 0..1 to the south. */
    fun world(p: LatLon): Pair<Double, Double> {
        val lat = rad(p.lat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
        return (p.lon + 180) / 360 to 0.5 - ln(tan(PI / 4 + lat / 2)) / (2 * PI)
    }

    fun point(x: Double, y: Double): LatLon = LatLon(deg(atan(sinh(PI * (1 - 2 * y)))), x * 360 - 180)

    /** Easting and northing, in meters. */
    fun meters(p: LatLon): Pair<Double, Double> {
        val (x, y) = world(p)
        return (x - 0.5) * 2 * PI * RADIUS to (0.5 - y) * 2 * PI * RADIUS
    }

    /** Meters on the ground for one pixel of a 256-pixel tile. */
    fun metersPerPixel(lat: Double, zoom: Double): Double = 2 * PI * RADIUS * cos(rad(lat)) / (TILE_PX * 2.0.pow(zoom))

    fun tile(p: LatLon, z: Int): Tile {
        val (x, y) = world(p)
        val n = 1 shl z
        return Tile(z, (x * n).toInt().coerceIn(0, n - 1), (y * n).toInt().coerceIn(0, n - 1))
    }

    /** The tiles a way runs through, in its order, and those it comes within [aroundM] of: what is seen from it is there too. */
    fun along(line: List<LatLon>, z: Int, aroundM: Double): Set<Tile> {
        val out = LinkedHashSet<Tile>()
        fun see(p: LatLon) {
            val b = Geodesy.boundsAround(p, aroundM)
            out += tile(p, z)
            for (corner in listOf(LatLon(b.north, b.west), LatLon(b.north, b.east), LatLon(b.south, b.east), LatLon(b.south, b.west))) out += tile(corner, z)
        }
        line.firstOrNull()?.let(::see)
        for (i in 1 until line.size) {
            val steps = (Geodesy.quick(line[i - 1], line[i]) / aroundM).toInt() + 1
            for (k in 1..steps) see(Geodesy.between(line[i - 1], line[i], k.toDouble() / steps))
        }
        return out
    }

    /** The tiles of an area, from its north-west corner. */
    fun over(area: Bounds, z: Int): List<Tile> {
        val a = tile(LatLon(area.north, area.west), z)
        val b = tile(LatLon(area.south, area.east), z)
        return (a.y..b.y).flatMap { y -> (a.x..b.x).map { x -> Tile(z, x, y) } }
    }
}

/** A position on a grid in meters. */
data class Grid(val zone: String, val east: Double, val north: Double)

/** The grids of paper maps and surveyors. */
object Grids {
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563

    /** UTM on WGS 84, or null near the poles, which it leaves out. */
    fun utm(p: LatLon): Grid? {
        if (p.lat < -80 || p.lat > 84) return null
        var zone = floor((p.lon + 180) / 6).toInt().coerceIn(0, 59) + 1
        // Norway and Svalbard widen some zones.
        if (p.lat in 56.0..<64.0 && p.lon in 3.0..<12.0) zone = 32
        if (p.lat >= 72 && p.lon in 0.0..<42.0) zone = when { p.lon < 9 -> 31; p.lon < 21 -> 33; p.lon < 33 -> 35; else -> 37 }
        val n = F / (2 - F)
        val radius = A / (1 + n) * (1 + n * n / 4 + n.pow(4) / 64)
        val (a1, a2, a3) = Triple(n / 2 - 2 * n * n / 3 + 5 * n.pow(3) / 16, 13 * n * n / 48 - 3 * n.pow(3) / 5, 61 * n.pow(3) / 240)
        val k = 2 * sqrt(n) / (1 + n)
        val s = sin(rad(p.lat))
        val t = sinh(atanh(s) - k * atanh(k * s))
        val dl = rad(p.lon - (zone * 6 - 183))
        val xi = atan(t / cos(dl))
        val eta = atanh(sin(dl) / sqrt(1 + t * t))
        var e = eta
        var m = xi
        listOf(a1, a2, a3).forEachIndexed { i, a ->
            val j = 2.0 * (i + 1)
            e += a * cos(j * xi) * sinh(j * eta)
            m += a * sin(j * xi) * cosh(j * eta)
        }
        val band = "CDEFGHJKLMNPQRSTUVWXX"[floor((p.lat + 80) / 8).toInt().coerceIn(0, 20)]
        return Grid("$zone$band", 500_000 + 0.9996 * radius * e, (if (p.lat < 0) 10_000_000.0 else 0.0) + 0.9996 * radius * m)
    }

    /** Lambert-93 (EPSG:2154), the grid of French maps; null outside metropolitan France. */
    fun lambert93(p: LatLon): Grid? {
        if (p.lat !in 41.0..51.6 || p.lon !in -5.8..10.2) return null
        val n = 0.725_607_765_0
        val c = 11_754_255.426
        val e = 0.081_819_191_042_816
        val s = sin(rad(p.lat))
        val r = c * exp(-n * (atanh(s) - e * atanh(e * s)))
        val g = n * rad(p.lon - 3)
        return Grid("L93", 700_000 + r * sin(g), 12_655_612.050 - r * cos(g))
    }

    private const val CODE = "23456789CFGHJMPQRVWX"

    /** The Plus Code of a point: a square of about 14 m. */
    fun plusCode(p: LatLon): String {
        // In steps of 1/8000 of a degree, so that rounding never moves a digit.
        var lat = floor((p.lat.coerceIn(-90.0, 90.0) + 90) * 8_000 + 1e-6).toLong().coerceAtMost(180L * 8_000 - 1)
        var lon = floor((p.lon + 180) * 8_000 + 1e-6).toLong().mod(360L * 8_000)
        val digits = CharArray(10)
        for (i in 4 downTo 0) {
            digits[2 * i] = CODE[(lat % 20).toInt()]
            digits[2 * i + 1] = CODE[(lon % 20).toInt()]
            lat /= 20
            lon /= 20
        }
        return String(digits, 0, 8) + "+" + String(digits, 8, 2)
    }

    /** The middle of the square a full Plus Code names; null for a short one, which needs a town. */
    fun fromPlusCode(code: String): LatLon? {
        val digits = code.trim().uppercase().filter { it != '+' }
        if (code.trim().indexOf('+') != 8 || digits.length < 10 || digits.any { it !in CODE }) return null
        var lat = -90.0
        var lon = -180.0
        var size = 20.0
        for (i in 0 until 10 step 2) {
            lat += CODE.indexOf(digits[i]) * size
            lon += CODE.indexOf(digits[i + 1]) * size
            size /= 20
        }
        // The last step left `size` at one twentieth of the square.
        return LatLon.of(lat + size * 10, lon + size * 10)
    }
}

/** `380 412 E  4 965 733 N`, in groups of three figures. */
fun Grid.written(): String = "${grouped(east)}\u00A0E  ${grouped(north)}\u00A0N"

private fun grouped(meters: Double): String {
    val whole = meters.roundToLong()
    return (if (whole < 0) "−" else "") + abs(whole).toString().reversed().chunked(3).joinToString("\u202F").reversed()
}

/** When the sun rises and sets. */
object Sun {
    data class Day(val rise: Instant?, val set: Instant?, /** It stays up all day: neither time exists. */ val alwaysUp: Boolean)

    fun on(date: LocalDate, at: LatLon): Day {
        // NOAA's solar equations, good to about a minute outside the polar circles.
        val noon = date.atTime(12, 0).toInstant(ZoneOffset.UTC).epochSecond / 86_400.0 - at.lon / 360
        val century = (noon + 2_440_587.5 - 2_451_545) / 36_525
        val mean = rad((280.46646 + century * (36_000.76983 + century * 0.0003032)) % 360)
        val anomaly = rad(357.52911 + century * (35_999.05029 - 0.0001537 * century))
        val eccentricity = 0.016708634 - century * (0.000042037 + 0.0000001267 * century)
        val center = sin(anomaly) * (1.914602 - century * (0.004817 + 0.000014 * century)) + sin(2 * anomaly) * (0.019993 - 0.000101 * century) + sin(3 * anomaly) * 0.000289
        val apparent = rad(deg(mean) + center - 0.00569 - 0.00478 * sin(rad(125.04 - 1934.136 * century)))
        val tilt = rad(23.439291 - 0.0130042 * century + 0.00256 * cos(rad(125.04 - 1934.136 * century)))
        val declination = asin(sin(tilt) * sin(apparent))
        val y = tan(tilt / 2).pow(2)
        val equation = 4 * deg(y * sin(2 * mean) - 2 * eccentricity * sin(anomaly) + 4 * eccentricity * y * sin(anomaly) * cos(2 * mean) - 0.5 * y * y * sin(4 * mean) - 1.25 * eccentricity * eccentricity * sin(2 * anomaly))
        val cosine = cos(rad(90.833)) / (cos(rad(at.lat)) * cos(declination)) - tan(rad(at.lat)) * tan(declination)
        if (cosine < -1) return Day(null, null, true)
        if (cosine > 1) return Day(null, null, false)
        val half = 4 * deg(acos(cosine))
        val midday = date.atStartOfDay(ZoneOffset.UTC).toEpochSecond() + (720 - 4 * at.lon - equation) * 60
        return Day(Instant.ofEpochSecond((midday - half * 60).roundToLong()), Instant.ofEpochSecond((midday + half * 60).roundToLong()), false)
    }
}

/** Distance in a plane, for the units of a tile. */
internal fun apart(ax: Double, ay: Double, bx: Double, by: Double): Double = hypot(ax - bx, ay - by)
