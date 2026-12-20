package org.beyondmaps.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

data class Waypoint(val name: String, val position: LatLon, val created: Long? = null)

/** Favorites as files: a JSON of their own (`favorites.json`), GPX and GeoJSON. */
object Exchange {
    /** Reads any of the three, told apart by their content. */
    fun read(text: String): List<Waypoint> {
        val t = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (t.startsWith("<")) return gpx(t)
        val root = runCatching { Json.parseToJsonElement(t) }.getOrNull() as? JsonObject ?: throw IllegalArgumentException("not a GPX, GeoJSON or favorites file")
        return if ("favorites" in root) json(root) else buildList { geoJson(root, null) }
    }

    /** `favorites.json`: a name, a position and when it was kept. */
    private fun json(root: JsonObject): List<Waypoint> = (root["favorites"] as? JsonArray).orEmpty().mapNotNull { item ->
        val o = item as? JsonObject ?: return@mapNotNull null
        val at = o["position"] as? JsonObject ?: return@mapNotNull null
        val position = LatLon.of(at["lat"].number(), at["lon"].number()) ?: return@mapNotNull null
        Waypoint(o["name"].text() ?: position.decimal(), position, o["created"]?.jsonPrimitive?.longOrNull)
    }

    fun writeJson(points: List<Waypoint>): String = PRETTY.encodeToString(JsonElement.serializer(), buildJsonObject {
        put("version", 1)
        putJsonArray("favorites") {
            for (p in points) add(buildJsonObject {
                put("name", p.name)
                putJsonObject("position") {
                    put("lat", p.position.lat)
                    put("lon", p.position.lon)
                }
                put("created", p.created ?: 0)
            })
        }
    }) + "\n"

    private fun MutableList<Waypoint>.geoJson(node: JsonObject, name: String?) {
        fun point(e: JsonElement?): LatLon? = (e as? JsonArray)?.let { LatLon.of(it.getOrNull(1).number(), it.getOrNull(0).number()) }
        when (node["type"].text()) {
            "FeatureCollection" -> (node["features"] as? JsonArray).orEmpty().forEach { (it as? JsonObject)?.let { f -> geoJson(f, null) } }
            "Feature" -> {
                val properties = node["properties"] as? JsonObject
                val title = listOf("name", "title", "Name").firstNotNullOfOrNull { properties?.get(it).text() }
                (node["geometry"] as? JsonObject)?.let { geoJson(it, title) }
            }
            "Point" -> point(node["coordinates"])?.let { add(Waypoint(name ?: it.decimal(), it)) }
            "MultiPoint" -> (node["coordinates"] as? JsonArray).orEmpty().mapNotNull(::point).forEach { add(Waypoint(name ?: it.decimal(), it)) }
            "GeometryCollection" -> (node["geometries"] as? JsonArray).orEmpty().forEach { (it as? JsonObject)?.let { g -> geoJson(g, name) } }
        }
    }

    fun writeGeoJson(points: List<Waypoint>): String = PRETTY.encodeToString(JsonElement.serializer(), buildJsonObject {
        put("type", "FeatureCollection")
        put("features", buildJsonArray {
            for (p in points) add(buildJsonObject {
                put("type", "Feature")
                putJsonObject("properties") { put("name", p.name) }
                putJsonObject("geometry") {
                    put("type", "Point")
                    putJsonArray("coordinates") {
                        add(p.position.lon)
                        add(p.position.lat)
                    }
                }
            })
        })
    }) + "\n"

    private fun gpx(text: String): List<Waypoint> {
        // No document type: nothing is fetched or expanded while reading.
        require(!text.contains("<!DOCTYPE", ignoreCase = true)) { "GPX files with a document type are refused" }
        val root = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(ByteArrayInputStream(text.toByteArray())).documentElement
        require(root.localName == "gpx") { "not a GPX file" }
        val out = ArrayList<Waypoint>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val e = children.item(i) as? Element ?: continue
            if (e.localName != "wpt") continue
            val at = LatLon.of(e.getAttribute("lat").trim().toDoubleOrNull(), e.getAttribute("lon").trim().toDoubleOrNull()) ?: continue
            var name: String? = null
            for (j in 0 until e.childNodes.length) (e.childNodes.item(j) as? Element)?.let { if (it.localName == "name") name = it.textContent.clean() }
            out += Waypoint(name ?: at.decimal(), at)
        }
        return out
    }

    fun writeGpx(points: List<Waypoint>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"BeyondMaps\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (p in points) append("  <wpt lat=\"${p.position.lat}\" lon=\"${p.position.lon}\">\n    <name>${escape(p.name)}</name>\n  </wpt>\n")
        append("</gpx>\n")
    }

    internal fun escape(text: String) = text.filterNot { it.isISOControl() }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun JsonElement?.text(): String? = (this as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.clean()
    private fun JsonElement?.number(): Double? = (this as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull

    private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }
}
