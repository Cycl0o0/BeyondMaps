package org.beyondmaps.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/** What a building has inside, floor by floor, as OpenStreetMap maps it (Simple Indoor Tagging). */
data class IndoorPlan(val shapes: List<IndoorShape>, /** Its floors, the lowest first: `-1`, `0`, `1`… */ val levels: List<String>) {
    val isEmpty: Boolean get() = shapes.isEmpty()
}

/** One thing of a floor: a room, a corridor, a wall, a door, or a named place in it. */
data class IndoorShape(
    val kind: Part,
    val name: String?,
    /** The floors it is on. */
    val levels: List<String>,
    /** Rings for a room, a corridor or a floor; one line for a wall; one point for a door or a place. */
    val rings: List<List<LatLon>>,
    /** What a named place is, for its icon. */
    val what: Kind? = null,
) {
    enum class Part { Floor, Room, Corridor, Area, Wall, Door, Place }

    val at: LatLon get() = rings.first().let { r -> if (r.size == 1) r[0] else LatLon(r.sumOf { it.lat } / r.size, r.sumOf { it.lon } / r.size) }
}

object Indoor {
    /** The floors a `level` tag names: `0;1`, `-1;0;2`, `0-2`; `0.0` is `0`. */
    fun levels(tag: String?): List<String> = tag.orEmpty().split(';').flatMap { part ->
        val p = part.trim()
        val range = Regex("""^(-?\d+)-(-?\d+)$""").find(p)
        if (range != null) {
            val (a, b) = range.destructured
            (a.toInt()..b.toInt()).map { it.toString() }
        } else listOfNotNull(p.takeIf { it.isNotEmpty() }?.let { it.toDoubleOrNull()?.let(::level) ?: it })
    }.distinct()

    private fun level(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else v.toString()

    /** The order of floors: by height, those that are not numbers last. */
    fun sorted(levels: Collection<String>): List<String> = levels.distinct().sortedWith(compareBy({ it.toDoubleOrNull() == null }, { it.toDoubleOrNull() ?: 0.0 }, { it }))

    /** The plan in an answer of Overpass (`out geom tags`). */
    fun parse(answer: JsonElement): IndoorPlan {
        val shapes = (answer as? JsonObject)?.get("elements")?.let { it as? JsonArray }.orEmpty().mapNotNull { e -> shape(e as? JsonObject ?: return@mapNotNull null) }
        return IndoorPlan(shapes, sorted(shapes.flatMap { it.levels }))
    }

    private fun JsonObject.text(key: String): String? = (get("tags") as? JsonObject)?.get(key)?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun points(geometry: JsonElement?): List<LatLon> = (geometry as? JsonArray).orEmpty().mapNotNull { p ->
        val o = p as? JsonObject ?: return@mapNotNull null
        LatLon.of(o["lat"]?.jsonPrimitive?.doubleOrNull, o["lon"]?.jsonPrimitive?.doubleOrNull)
    }

    private fun shape(e: JsonObject): IndoorShape? {
        val levels = levels(e.text("level"))
        if (levels.isEmpty()) return null
        val indoor = e.text("indoor")
        val name = e.text("name") ?: e.text("ref")?.takeIf { indoor == "room" }
        val type = e["type"]?.jsonPrimitive?.contentOrNull
        val what = Kind.of(e.text("shop"), e.text("amenity"), e.text("railway"), e.text("public_transport")).takeIf { it != Kind.Place }
        return when (type) {
            "node" -> {
                val at = LatLon.of(e["lat"]?.jsonPrimitive?.doubleOrNull, e["lon"]?.jsonPrimitive?.doubleOrNull) ?: return null
                when {
                    indoor == "door" || e.text("door") != null -> IndoorShape(IndoorShape.Part.Door, null, levels, listOf(listOf(at)))
                    name != null -> IndoorShape(IndoorShape.Part.Place, name, levels, listOf(listOf(at)), what)
                    else -> null
                }
            }
            "way" -> {
                val line = points(e["geometry"])
                if (line.size < 2) return null
                val part = when (indoor) {
                    "room" -> IndoorShape.Part.Room
                    "corridor" -> IndoorShape.Part.Corridor
                    "area" -> IndoorShape.Part.Area
                    "level" -> IndoorShape.Part.Floor
                    "wall" -> IndoorShape.Part.Wall
                    // A named place drawn as an outline, without saying what kind of indoor space it is.
                    else -> if (name != null) IndoorShape.Part.Place else return null
                }
                if (part == IndoorShape.Part.Place) return IndoorShape(part, name, levels, listOf(listOf(LatLon(line.sumOf { it.lat } / line.size, line.sumOf { it.lon } / line.size))), what)
                if (part != IndoorShape.Part.Wall && line.first() != line.last()) return null
                IndoorShape(part, name.takeIf { part != IndoorShape.Part.Wall }, levels, listOf(line), what)
            }
            "relation" -> {
                // The outer rings of a room drawn as a multipolygon.
                val rings = (e["members"] as? JsonArray).orEmpty().mapNotNull { m ->
                    val o = m as? JsonObject ?: return@mapNotNull null
                    if (o["role"]?.jsonPrimitive?.contentOrNull != "outer") return@mapNotNull null
                    points(o["geometry"]).takeIf { it.size >= 4 && it.first() == it.last() }
                }
                if (rings.isEmpty()) return null
                val part = when (indoor) {
                    "room" -> IndoorShape.Part.Room
                    "corridor" -> IndoorShape.Part.Corridor
                    else -> IndoorShape.Part.Area
                }
                IndoorShape(part, name, levels, rings, what)
            }
            else -> null
        }
    }
}
