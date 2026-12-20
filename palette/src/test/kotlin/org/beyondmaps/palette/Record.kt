package org.beyondmaps.palette

import java.io.File

private fun Shades.asMap(): Map<String, Any?> = linkedMapOf(
    "card" to card, "fill" to fill, "line" to line, "text" to text, "soft" to soft, "tint" to tint, "action" to action, "onAction" to onAction,
    "mark" to mark, "black" to black, "go" to go, "onGo" to onGo, "onBlack" to onBlack, "other" to other, "onOther" to onOther, "open" to open, "closed" to closed, "late" to late, "deep" to deep, "absent" to absent, "stripes" to stripes,
    "map" to linkedMapOf(
        "land" to map.land, "water" to map.water, "roads" to map.roads, "motorways" to map.motorways, "trunks" to map.trunks,
        "chosen" to map.chosen, "chosenBuilding" to map.chosenBuilding, "puck" to map.puck,
        "route" to map.route, "routeEdge" to map.routeEdge, "otherRoute" to map.otherRoute, "otherEdge" to map.otherEdge,
        "reach" to map.reach, "reachEdge" to map.reachEdge, "inside" to map.inside, "insideText" to map.insideText,
        "label" to map.label, "quiet" to map.quiet, "halo" to map.halo, "gap" to map.gap, "closed" to map.closed, "network" to map.network,
        "night" to map.night?.let {
            linkedMapOf(
                "greenspace" to it.greenspace, "commercial" to it.commercial, "education" to it.education, "medical" to it.medical,
                "industrial" to it.industrial, "buildings" to it.buildings, "flat" to it.flat,
                "ambient" to it.ambient, "sun" to it.sun, "fog" to it.fog, "haze" to it.haze, "space" to it.space,
            )
        },
    ),
)

private fun json(value: Any?, depth: Int = 0): String {
    val pad = "\t".repeat(depth + 1)
    val end = "\n" + "\t".repeat(depth)
    return when (value) {
        null -> "null"
        is Int -> "\"${hex(value)}\""
        is String -> "\"$value\""
        is Map<*, *> -> value.entries.joinToString(",\n", "{\n", "$end}") { (k, v) -> "$pad\"$k\": ${json(v, depth + 1)}" }
        // A list of colors reads better on one line.
        is List<*> -> if (value.any { it is Map<*, *> }) value.joinToString(",\n", "[\n", "$end]") { pad + json(it, depth + 1) } else value.joinToString(", ", "[", "]") { json(it) }
        else -> error("nothing here writes ${value::class}")
    }
}

/** Every color of every theme: what palettes.json holds. The tests hold the code to it, and the web is made from it. */
fun record(): String = json(
    linkedMapOf(
        "note" to "Written by ./gradlew :palette:record from Palettes.kt. Do not change it here.",
        "default" to Palettes.default.id,
        "palettes" to Palettes.all.map {
            linkedMapOf("id" to it.id, "accent" to it.accent, "signal" to it.signal, "flag" to it.flag, "ring" to it.ring, "light" to it.day.asMap(), "dark" to it.night.asMap())
        },
    ),
) + "\n"

fun main(args: Array<String>) {
    File(args[0]).writeText(record())
}
