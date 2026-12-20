package org.beyondmaps.core

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** A WGS 84 position in decimal degrees. Make one from outside data with [of]. */
@Serializable
data class LatLon(val lat: Double, val lon: Double) {
    /** `51.507400, -0.127800`: the form [parse] reads, for copying. */
    fun decimal(): String = String.format(Locale.ROOT, "%.6f, %.6f", lat, lon)

    /** `51.507400,-0.127800`, as HERE, TomTom and Valhalla write positions. */
    fun latLon(): String = String.format(Locale.ROOT, "%.6f,%.6f", lat, lon)

    /** `-0.127800,51.507400`, as Mapbox and Esri write positions. */
    fun lonLat(): String = String.format(Locale.ROOT, "%.6f,%.6f", lon, lat)

    /** `51°30'26.6"N 0°07'40.1"W` */
    fun dms(): String {
        fun part(value: Double): String {
            // In tenths of arc-seconds, so that rounding never gives 60".
            val tenths = (value * 36_000).roundToLong()
            return String.format(Locale.ROOT, "%d°%02d'%04.1f\"", tenths / 36_000, tenths % 36_000 / 600, tenths % 600 / 10.0)
        }
        return part(abs(lat)) + (if (lat >= 0) "N " else "S ") + part(abs(lon)) + if (lon >= 0) "E" else "W"
    }

    companion object {
        /** A position, or null when the numbers are not one. */
        fun of(lat: Double?, lon: Double?): LatLon? {
            if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return null
            return if (lat in -90.0..90.0 && lon in -180.0..180.0) LatLon(lat, lon) else null
        }

        /** Reads `lat,lon`, `lat lon` or `lat, lon`, with optional hemisphere letters (`51.5074N 0.1278W`), and full Plus Codes. */
        fun parse(text: String): LatLon? {
            Grids.fromPlusCode(text)?.let { return it }
            val parts = text.trim().split(',', ';', ' ', '\t', '\n').filter { it.isNotEmpty() }
            if (parts.size != 2) return null
            return of(component(parts[0], 'N', 'S'), component(parts[1], 'E', 'W'))
        }

        private fun component(raw: String, positive: Char, negative: Char): Double? {
            val upper = raw.trim().trimEnd('°').uppercase(Locale.ROOT)
            val (number, sign) = when {
                upper.endsWith(positive) -> upper.dropLast(1).trimEnd('°') to 1.0
                upper.endsWith(negative) -> upper.dropLast(1).trimEnd('°') to -1.0
                else -> upper to 1.0
            }
            if (number.isEmpty() || number.any { !it.isDigit() && it !in ".+-" }) return null
            val value = number.toDoubleOrNull() ?: return null
            // "-44S" says two things at once.
            return if (sign < 0 && value < 0) null else value * sign
        }
    }
}

/** A rectangle on the map, in degrees. */
@Serializable
data class Bounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val center: LatLon get() = LatLon((south + north) / 2, (west + east) / 2)

    operator fun contains(p: LatLon): Boolean = p.lat in south..north && p.lon in west..east

    /** `west,south,east,north` */
    fun box(): String = String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", west, south, east, north)

    companion object {
        fun of(points: Iterable<LatLon>): Bounds? {
            var b: Bounds? = null
            for (p in points) {
                b = b?.let { Bounds(minOf(it.south, p.lat), minOf(it.west, p.lon), maxOf(it.north, p.lat), maxOf(it.east, p.lon)) }
                    ?: Bounds(p.lat, p.lon, p.lat, p.lon)
            }
            return b
        }
    }
}
