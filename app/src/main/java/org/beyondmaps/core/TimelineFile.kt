package org.beyondmaps.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.Reader
import java.io.Writer
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale

/** A line of public transport as it is signed: its name, and its colors. */
data class LineSign(val name: String, val color: Int? = null, val ink: Int? = null)

/** What the person, or a file they brought, says about a stretch of time: the name of the place, or how the trip was made. */
data class Remark(val from: Long, val to: Long, val at: LatLon? = null, val name: String? = null, val where: String? = null, val kind: Kind? = null, val travel: Travel? = null, val line: LineSign? = null)

/**
 * Histories of positions as files: Google Maps' Timeline (the phone's export of Android and of iOS, and the older
 * Takeout archives) and GPX. Read piece by piece: these files can hold ten years.
 */
object TimelineFile {
    class Batch(val marks: List<Mark>, val remarks: List<Remark>)

    /** Reads any of them, told apart by their content, and hands over what it holds bit by bit. */
    fun read(source: Reader, each: (Batch) -> Unit) {
        val reader = if (source.markSupported()) source else source.buffered(1 shl 16)
        reader.mark(64)
        var c = reader.read()
        while (c == 0xFEFF || c in 0..32) c = reader.read()
        reader.reset()
        when (c.toChar()) {
            '<' -> gpx(reader, each)
            '{', '[' -> google(reader, each)
            else -> throw IllegalArgumentException("neither JSON nor GPX")
        }
    }

    // ----- Google -----

    private val LISTS = setOf("semanticSegments", "rawSignals", "locations", "timelineObjects", "")

    private fun google(reader: Reader, each: (Batch) -> Unit) {
        val marks = ArrayList<Mark>()
        val remarks = ArrayList<Remark>()
        fun flush() {
            if (marks.isNotEmpty() || remarks.isNotEmpty()) each(Batch(marks.toList(), remarks.toList()))
            marks.clear()
            remarks.clear()
        }
        elements(reader, LISTS) { list, text ->
            val o = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return@elements
            when (list) {
                "locations" -> record(o)?.let { marks += it }
                "rawSignals" -> (o["position"] as? JsonObject)?.let { signal(it) }?.let { marks += it }
                "timelineObjects" -> takeout(o, marks, remarks)
                else -> segment(o, marks, remarks)
            }
            if (marks.size > 4_000) flush()
        }
        flush()
    }

    /**
     * Finds the arrays named [names] at the top of a JSON document (an array at the very top is named "") and gives the
     * text of each object in them.
     */
    internal fun elements(reader: Reader, names: Set<String>, each: (String, String) -> Unit) {
        val buffer = CharArray(1 shl 16)
        var depth = 0
        var quoted = false
        var escaped = false
        val word = StringBuilder()
        var key = ""
        var list: String? = null
        val item = StringBuilder()
        // The depth of the objects being collected: 1 in an array at the top, 2 in an array of the top object.
        var inner = 0
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) break
            for (i in 0 until n) {
                val c = buffer[i]
                val collecting = list != null && depth > inner
                if (collecting) item.append(c)
                if (quoted) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') quoted = false
                    if (!collecting && quoted && depth <= 1) word.append(c)
                    continue
                }
                when (c) {
                    '"' -> {
                        quoted = true
                        if (!collecting && depth <= 1) word.setLength(0)
                    }
                    ':' -> if (depth == 1 && !collecting) key = word.toString()
                    '{', '[' -> {
                        if (c == '[' && list == null && (depth == 0 || depth == 1)) {
                            val name = if (depth == 0) "" else key
                            if (name in names) {
                                list = name
                                inner = depth + 1
                            }
                        } else if (c == '{' && list != null && depth == inner) {
                            item.setLength(0)
                            item.append(c)
                        }
                        depth++
                    }
                    '}', ']' -> {
                        depth--
                        val name = list
                        if (name != null) {
                            if (c == '}' && depth == inner) each(name, item.toString()) else if (c == ']' && depth == inner - 1) list = null
                        }
                    }
                }
            }
        }
        if (depth != 0) throw IllegalArgumentException("the file is cut short")
    }

    private fun JsonElement?.o(key: String): JsonElement? = (this as? JsonObject)?.get(key)
    private val JsonElement?.s: String? get() = (this as? JsonPrimitive)?.contentOrNull
    private val JsonElement?.d: Double? get() = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
    private val JsonElement?.all: List<JsonElement> get() = (this as? JsonArray).orEmpty()

    private fun time(e: JsonElement?): Long? = e.s?.let { t -> runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull() ?: t.toLongOrNull() }

    /** `51.5074°, -0.1278°`, `geo:51.5074,-0.1278`. */
    private fun point(e: JsonElement?): LatLon? {
        val parts = (e.s ?: e.o("latLng").s ?: e.o("LatLng").s ?: return null).removePrefix("geo:").replace("°", "").split(',')
        return LatLon.of(parts.getOrNull(0)?.trim()?.toDoubleOrNull(), parts.getOrNull(1)?.trim()?.toDoubleOrNull())
    }

    private fun e7(e: JsonElement?, lat: String = "latitudeE7", lon: String = "longitudeE7"): LatLon? = LatLon.of(e.o(lat).d?.div(1e7), e.o(lon).d?.div(1e7))

    /** One line of an old archive's `Records.json`. */
    private fun record(o: JsonObject): Mark? {
        val at = e7(o) ?: return null
        return Mark(time(o["timestamp"]) ?: time(o["timestampMs"]) ?: return null, at, o["accuracy"].d?.toFloat(), o["altitude"].d?.toFloat(), o["velocity"].d?.toFloat())
    }

    private fun signal(p: JsonObject): Mark? {
        val time = time(p["timestamp"]) ?: return null
        val at = point(p["LatLng"] ?: p["latLng"]) ?: return null
        return Mark(time, at, p["accuracyMeters"].d?.toFloat(), p["altitudeMeters"].d?.toFloat(), p["speedMetersPerSecond"].d?.toFloat())
    }

    private fun visit(from: Long, to: Long, at: LatLon, name: String?, where: String?, marks: MutableList<Mark>, remarks: MutableList<Remark>) {
        if (to <= from) return
        marks += Mark(from, at, 15f)
        // A position now and then: the visit stays whole next to what else was recorded.
        var t = from + 10 * 60_000
        while (t < to - 5 * 60_000) {
            marks += Mark(t, at, 15f)
            t += 30 * 60_000
        }
        marks += Mark(to, at, 15f)
        if (name.clean() != null) remarks += Remark(from, to, at, name.clean(), where.clean())
    }

    /** A segment of the phone's export, as Android (`latLng` objects) or iOS (`geo:` texts) writes it. */
    private fun segment(o: JsonObject, marks: MutableList<Mark>, remarks: MutableList<Remark>) {
        val from = time(o["startTime"]) ?: return
        val to = time(o["endTime"]) ?: return
        o["visit"]?.let { v -> point(v.o("topCandidate").o("placeLocation"))?.let { visit(from, to, it, null, null, marks, remarks) } }
        o["activity"]?.let { a ->
            point(a.o("start"))?.let { marks += Mark(from, it, 20f) }
            point(a.o("end"))?.let { marks += Mark(to, it, 20f) }
            travel(a.o("topCandidate").o("type").s)?.let { remarks += Remark(from, to, travel = it) }
        }
        for (p in o["timelinePath"].all) {
            val at = point(p.o("point")) ?: continue
            val t = time(p.o("time")) ?: p.o("durationMinutesOffsetFromStartTime").d?.let { from + (it * 60_000).toLong() } ?: continue
            marks += Mark(t, at, 20f)
        }
    }

    /** An entry of an old archive's monthly files, which hold the names of places. */
    private fun takeout(o: JsonObject, marks: MutableList<Mark>, remarks: MutableList<Remark>) {
        fun span(e: JsonElement?): Pair<Long, Long>? {
            val d = e.o("duration")
            return (time(d.o("startTimestamp")) ?: time(d.o("startTimestampMs")) ?: return null) to (time(d.o("endTimestamp")) ?: time(d.o("endTimestampMs")) ?: return null)
        }
        o["placeVisit"]?.let { v ->
            val (from, to) = span(v) ?: return
            val place = v.o("location")
            e7(place)?.let { visit(from, to, it, place.o("name").s, place.o("address").s?.replace('\n', ' '), marks, remarks) }
        }
        o["activitySegment"]?.let { a ->
            val (from, to) = span(a) ?: return
            e7(a.o("startLocation"))?.let { marks += Mark(from, it, 20f) }
            val raw = a.o("simplifiedRawPath").o("points").all
            for (p in raw) marks += Mark(time(p.o("timestamp")) ?: time(p.o("timestampMs")) ?: continue, e7(p, "latE7", "lngE7") ?: continue, p.o("accuracyMeters").d?.toFloat())
            if (raw.isEmpty()) {
                // The way without its times: spread evenly.
                val way = a.o("waypointPath").o("waypoints").all.mapNotNull { e7(it, "latE7", "lngE7") }
                way.forEachIndexed { i, p -> marks += Mark(from + (to - from) * (i + 1) / (way.size + 1), p, 30f) }
            }
            e7(a.o("endLocation"))?.let { marks += Mark(to, it, 20f) }
            travel(a.o("activityType").s)?.let { remarks += Remark(from, to, travel = it) }
        }
    }

    private fun travel(type: String?): Travel? = when (type?.uppercase(Locale.ROOT)?.replace(' ', '_')) {
        "WALKING", "ON_FOOT", "HIKING" -> Travel.Walk
        "RUNNING" -> Travel.Run
        "CYCLING", "ON_BICYCLE" -> Travel.Cycle
        "IN_PASSENGER_VEHICLE", "IN_VEHICLE", "IN_ROAD_VEHICLE", "MOTORCYCLING", "IN_TAXI" -> Travel.Drive
        "IN_BUS", "IN_TRAM", "IN_SUBWAY", "IN_TRAIN", "IN_RAIL_VEHICLE", "IN_FERRY", "IN_CABLECAR", "IN_FUNICULAR", "IN_GONDOLA_LIFT" -> Travel.Transit
        "FLYING" -> Travel.Plane
        else -> null
    }

    // ----- GPX -----

    private val POINT = Regex("<(?:\\w+:)?(trkpt|rtept|wpt)\\s([^>]*?)(/>|>(.*?)</(?:\\w+:)?\\1>)", RegexOption.DOT_MATCHES_ALL)
    private val ATTRIBUTE = Regex("(lat|lon)\\s*=\\s*[\"']([^\"']+)[\"']")
    private val TIME = Regex("<(?:\\w+:)?time>\\s*([^<]+?)\\s*<")
    private val HEIGHT = Regex("<(?:\\w+:)?ele>\\s*([^<]+?)\\s*<")
    private val NAME = Regex("<(?:\\w+:)?name>\\s*(?:<!\\[CDATA\\[)?([^<\\]]+)")
    private val UNTIL = Regex("<(?:\\w+:)?until>\\s*([^<]+?)\\s*<")
    private val TRAVEL = Regex("<(?:\\w+:)?travel>\\s*([^<]+?)\\s*<")

    /** Recorded points with their times; waypoints with a beginning and an end are visits with a name. */
    private fun gpx(reader: Reader, each: (Batch) -> Unit) {
        val text = reader.readText()
        require(!text.contains("<!DOCTYPE", ignoreCase = true)) { "GPX files with a document type are refused" }
        require("<gpx" in text || ":gpx" in text) { "not a GPX file" }
        val marks = ArrayList<Mark>()
        val remarks = ArrayList<Remark>()
        for (m in POINT.findAll(text)) {
            val (kind, attributes, _, body) = m.destructured
            val where = ATTRIBUTE.findAll(attributes).associate { it.groupValues[1] to it.groupValues[2].toDoubleOrNull() }
            val at = LatLon.of(where["lat"], where["lon"]) ?: continue
            val time = TIME.find(body)?.let { runCatching { OffsetDateTime.parse(it.groupValues[1]).toInstant().toEpochMilli() }.getOrNull() } ?: continue
            if (kind == "wpt") {
                val until = UNTIL.find(body)?.let { runCatching { Instant.parse(it.groupValues[1]).toEpochMilli() }.getOrNull() } ?: continue
                val travel = TRAVEL.find(body)?.let { t -> Travel.entries.firstOrNull { it.name == t.groupValues[1] } }
                remarks += Remark(time, until, at, NAME.find(body)?.groupValues?.get(1)?.unescaped().clean().takeIf { travel == null }, travel = travel)
            } else marks += Mark(time, at, altitudeM = HEIGHT.find(body)?.groupValues?.get(1)?.toFloatOrNull())
        }
        marks.chunked(4_000).forEach { each(Batch(it, emptyList())) }
        if (remarks.isNotEmpty()) each(Batch(emptyList(), remarks))
    }

    private fun String.unescaped() = replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** Writes a history as GPX: one track a day, and the named places with when one was there. */
    class GpxWriter(private val out: Writer) : AutoCloseable {
        private var open = false

        init {
            out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"BeyondMaps\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:beyond=\"urn:beyondmaps\">\n")
        }

        /** Waypoints come before the tracks in a GPX file. */
        fun remark(r: Remark, at: LatLon) {
            check(!open)
            out.write(String.format(Locale.ROOT, "  <wpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time>", at.lat, at.lon, Instant.ofEpochMilli(r.from)))
            r.name?.let { out.write("<name>${Exchange.escape(it)}</name>") }
            out.write("<extensions><beyond:until>${Instant.ofEpochMilli(r.to)}</beyond:until>${r.travel?.let { "<beyond:travel>$it</beyond:travel>" } ?: ""}</extensions></wpt>\n")
        }

        fun track(name: String, marks: List<Mark>) {
            open = true
            out.write("  <trk><name>${Exchange.escape(name)}</name><trkseg>\n")
            for (m in marks) {
                out.write(String.format(Locale.ROOT, "    <trkpt lat=\"%.6f\" lon=\"%.6f\">", m.at.lat, m.at.lon))
                m.altitudeM?.let { out.write(String.format(Locale.ROOT, "<ele>%.1f</ele>", it)) }
                out.write("<time>${Instant.ofEpochMilli(m.time)}</time></trkpt>\n")
            }
            out.write("  </trkseg></trk>\n")
        }

        override fun close() {
            out.write("</gpx>\n")
            out.flush()
        }
    }
}
