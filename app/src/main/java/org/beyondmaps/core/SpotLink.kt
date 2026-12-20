package org.beyondmaps.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * A place or a way handed over as a page anyone can open (web/shared/spot.ts, web/CONTRACT.md "Places and ways"): what a
 * link to `/place/<id>` or `/route/<id>` carries after its `#`, which no server ever sees. JSON, compressed with raw
 * deflate, in base64url; the site's page reads it back, and checks every field of it.
 */
object SpotLink {
    private fun point(p: LatLon) = buildJsonArray { add(round(p.lat)); add(round(p.lon)) }
    private fun round(v: Double) = (v * 1e6).roundToLong() / 1e6

    fun place(name: String, at: LatLon, category: String? = null, address: String? = null, phone: String? = null, website: String? = null): JsonObject = buildJsonObject {
        put("v", 1)
        put("k", "place")
        put("n", name.take(120))
        category?.let { put("c", it.take(60)) }
        address?.takeIf { it != name }?.let { put("a", it.take(200)) }
        put("p", point(at))
        phone?.let { put("t", it.take(40)) }
        website?.let { put("w", it.take(300)) }
    }

    private fun hex(color: Int?) = color?.let { String.format(java.util.Locale.ROOT, "#%06x", it and 0xFFFFFF) }

    fun route(
        mode: TravelMode, from: Pair<String, LatLon>, to: Pair<String, LatLon>, durationS: Double, distanceM: Double, geometry: List<LatLon>,
        summary: String?, departure: Instant?, arrival: Instant?, legs: List<Leg>, quiet: Boolean,
    ): JsonObject = buildJsonObject {
        put("v", 1)
        put("k", "route")
        put("m", when (mode) { TravelMode.Drive -> "drive"; TravelMode.Transit -> "transit"; TravelMode.Walk -> "walk"; TravelMode.Cycle -> "cycle" })
        putJsonObject("f") { put("n", from.first.take(120)); put("p", point(from.second)) }
        putJsonObject("to") { put("n", to.first.take(120)); put("p", point(to.second)) }
        put("d", durationS.roundToLong())
        put("l", distanceM.roundToLong())
        put("g", line(simplify(geometry)))
        summary?.takeIf { it.isNotBlank() }?.let { put("s", it.take(120)) }
        if (departure != null && arrival != null) {
            put("dep", departure.toEpochMilli())
            put("arr", arrival.toEpochMilli())
        }
        if (legs.isNotEmpty()) putJsonArray("legs") {
            for (l in legs.take(30)) addJsonObject {
                put("m", l.mode)
                l.line?.let { put("l", it.take(16)) }
                hex(l.color)?.let { put("c", it) }
                hex(l.textColor)?.let { put("tc", it) }
                l.headsign?.let { put("h", it.take(80)) }
                put("f", l.from.name.take(80))
                put("t", l.to.name.take(80))
                put("dep", l.departure.toEpochMilli())
                put("arr", l.arrival.toEpochMilli())
            }
        }
        if (quiet) put("q", true)
    }

    /** Who sends it, as the site says it. */
    fun by(spot: JsonObject, name: String?): JsonObject = if (name.isNullOrBlank()) spot else JsonObject(spot + ("b" to JsonPrimitive(name.take(40))))

    /** The text after the `#`. */
    fun encode(spot: JsonObject): String {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(spot.toString().toByteArray(Charsets.UTF_8))
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    /** What the text after the `#` holds: as the page reads it, for the tests. */
    fun decode(text: String): JsonObject? = runCatching {
        val inflater = Inflater(true)
        inflater.setInput(Base64.getUrlDecoder().decode(text))
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buffer, 0, n)
            require(out.size() <= 64 * 1024)
        }
        inflater.end()
        Json.parseToJsonElement(out.toString(Charsets.UTF_8.name())) as? JsonObject
    }.getOrNull()

    /** Google's encoded polyline, precision 5. */
    fun line(points: List<LatLon>): String {
        val out = StringBuilder()
        var lat = 0L
        var lon = 0L
        fun write(delta: Long) {
            var v = if (delta < 0) (delta shl 1).inv() else delta shl 1
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
                v = v shr 5
            }
            out.append((v + 63).toInt().toChar())
        }
        for (p in points) {
            val la = (p.lat * 1e5).roundToLong()
            val lo = (p.lon * 1e5).roundToLong()
            write(la - lat)
            write(lo - lon)
            lat = la
            lon = lo
        }
        return out.toString()
    }

    /** The way with fewer points, as it is drawn (Ramer-Douglas-Peucker): within a few meters, and no more than a link may carry. */
    fun simplify(line: List<LatLon>, most: Int = 400): List<LatLon> {
        if (line.size <= 2) return line
        var tolerance = 3.0
        while (true) {
            val kept = rdp(line, tolerance)
            if (kept.size <= most || tolerance > 5_000) return kept
            tolerance *= 2
        }
    }

    private fun rdp(line: List<LatLon>, toleranceM: Double): List<LatLon> {
        val c = cos(Math.toRadians(line[0].lat))
        fun x(p: LatLon) = p.lon * 111_320 * c
        fun y(p: LatLon) = p.lat * 110_540
        val keep = BooleanArray(line.size).also { it[0] = true; it[line.size - 1] = true }
        val stack = ArrayDeque<Pair<Int, Int>>().apply { addLast(0 to line.size - 1) }
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            val ax = x(line[a])
            val ay = y(line[a])
            val dx = x(line[b]) - ax
            val dy = y(line[b]) - ay
            val length = hypot(dx, dy)
            var far = -1
            var farthest = toleranceM
            for (i in a + 1 until b) {
                val px = x(line[i]) - ax
                val py = y(line[i]) - ay
                val d = if (length == 0.0) hypot(px, py) else abs(px * dy - py * dx) / length
                if (d > farthest) {
                    far = i
                    farthest = d
                }
            }
            if (far >= 0) {
                keep[far] = true
                stack.addLast(a to far)
                stack.addLast(far to b)
            }
        }
        return line.filterIndexed { i, _ -> keep[i] }
    }
}
