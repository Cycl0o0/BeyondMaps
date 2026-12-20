package org.beyondmaps.core

import kotlin.math.pow

/** The two line encodings the routing services use. */
object Polyline {
    private const val FLEXIBLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val MAX_POINTS = 2_000_000

    /** Google's algorithm, used by Mapbox (6 decimals), Valhalla (6) and MOTIS. Reads as far as the text makes sense. */
    fun decode(text: String, precision: Int): List<LatLon> {
        val factor = 10.0.pow(precision.coerceIn(0, 9))
        val out = ArrayList<LatLon>(text.length / 4)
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
            LatLon.of(lat / factor, lon / factor)?.let(out::add)
        }
        return out
    }

    /** HERE's flexible polyline. A third dimension (altitude…) is read and dropped. */
    fun decodeFlexible(text: String): List<LatLon> {
        var i = 0
        fun next(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                require(i < text.length) { "line ends inside a number" }
                val bits = FLEXIBLE.indexOf(text[i++])
                require(bits >= 0) { "not a flexible polyline" }
                require(shift <= 60) { "number too large" }
                value = value or ((bits and 0x1f).toLong() shl shift)
                if (bits and 0x20 == 0) return value
                shift += 5
            }
        }
        fun signed() = next().let { if (it and 1L == 1L) (it shr 1).inv() else it shr 1 }
        require(text.isNotEmpty() && next() == 1L) { "unsupported polyline version" }
        val header = next()
        val scale = 10.0.pow((header and 15).toInt())
        val third = (header shr 4) and 7 != 0L
        val out = ArrayList<LatLon>(text.length / 4)
        var lat = 0L
        var lon = 0L
        while (i < text.length) {
            lat += signed()
            lon += signed()
            if (third) signed()
            out += requireNotNull(LatLon.of(lat / scale, lon / scale)) { "coordinates outside the world" }
            require(out.size <= MAX_POINTS) { "line too long" }
        }
        return out
    }
}
