package org.beyondmaps.core

import kotlin.math.hypot

/** What a thing on the map is to someone standing next to it. */
enum class Trait { LandUse, LandCover, Building, Road, Water, Waterway, Nature, Stop, Place, Airport, Locality }

/** Something at or near a point, as the map data of the services has it. */
data class Nearby(
    val trait: Trait,
    val name: String?,
    /** What kind of one it is, in the services' word: `living street`. */
    val kind: String?,
    /** Meters from the point; 0 when the point is in it. */
    val distance: Double,
    val by: Set<Service>,
    val heightM: Double? = null,
    /** Where it is, or where it comes nearest to the point. */
    val at: LatLon? = null,
) {
    val here: Boolean get() = distance < 1
}

/** Reads what is around a point in the vector tile under it, and puts the services' answers together. */
object Surroundings {
    /** How far around the point things are listed, in meters. */
    const val RADIUS_M = 60.0

    /** A locality is a point at its middle: the nearest within this distance is the one the point is likely in. */
    private const val LOCALITY_M = 1_000.0
    private const val MAX_NAME = 60

    private val HERE = setOf("landuse", "buildings", "water", "roads", "places", "pois")
    private val TOMTOM = setOf("land_cover", "land_use", "buildings", "water", "water_lines", "roads", "places", "carto_labels", "poi")
    private val ESRI = setOf(
        "Marine area", "Vegetation small scale", "Admin0 forest or park", "Admin1 forest or park", "Openspace or forest", "Park or farming", "Golf course", "Cemetery", "Zoo", "Beach",
        "Water area large scale", "Water area", "Building", "Water line large scale", "Water line", "Road/label", "City small scale", "City large scale", "Neighborhood",
        "Marine area/label", "Water area large scale/label", "Water area/label", "Water line large scale/label", "Water line/label", "Landform/label", "Airport/label",
    )

    fun layers(service: Service): Set<String> = when (service) {
        Service.Here -> HERE
        Service.TomTom -> TOMTOM
        Service.Esri -> ESRI
        Service.Mapbox -> emptySet()
    }

    private class Thing(val trait: Trait, val name: String?, val kind: String?, val height: Double? = null)

    /** What [tile] holds at and around [point], nearest first. */
    fun read(service: Service, tile: VectorTile, id: Tile, point: LatLon, language: String): List<Nearby> {
        val (wx, wy) = Mercator.world(point)
        val n = (1 shl id.z).toDouble()
        val fx = wx * n - id.x
        val fy = wy * n - id.y
        val wide = Mercator.metersPerPixel(point.lat, id.z.toDouble()) * Mercator.TILE_PX
        val out = ArrayList<Nearby>()
        for ((name, layer) in tile.layers) {
            val unit = wide / layer.extent
            val x = fx * layer.extent
            val y = fy * layer.extent
            for (f in layer.features) {
                val named = { label(service, f, language) }
                val thing = when (service) {
                    Service.Here -> here(name, f, named)
                    Service.TomTom -> tomtom(name, f, named)
                    Service.Esri -> esri(name, f, named)
                    Service.Mapbox -> null
                }?.takeIf { it.kind !in CLUTTER } ?: continue
                val (cx, cy) = nearest(f, x, y) ?: continue
                val distance = hypot(x - cx, y - cy) * unit
                if (distance > if (thing.trait == Trait.Locality) LOCALITY_M else RADIUS_M) continue
                out += Nearby(thing.trait, thing.name, thing.kind, distance, setOf(service), thing.height, Mercator.point((id.x + cx / layer.extent) / n, (id.y + cy / layer.extent) / n))
            }
        }
        return tidy(out)
    }

    /** The kinds of places the map shows from the tiles of HERE, TomTom and Esri: what one goes to, not what one passes. */
    val SHOWN = setOf(
        Kind.Food, Kind.Cafe, Kind.Bar, Kind.Bakery, Kind.Grocery, Kind.Shop, Kind.Pharmacy, Kind.Health, Kind.Fuel, Kind.Charging, Kind.Parking,
        Kind.Money, Kind.Hotel, Kind.Culture, Kind.Cinema, Kind.Park, Kind.Sport, Kind.Post,
    )

    /** Of health, what one goes to without an appointment: TomTom calls a practice, a person's name more than a place, a clinic. */
    private val HOSPITAL = listOf("hospital", "emergency")

    /** A name as short as a map's: what comes before a list of what the place does. */
    fun short(name: String): String {
        if (name.length <= 26) return name
        val cut = listOf(", ", " - ", " – ", " | ", " (").map { name.indexOf(it) }.filter { it >= 8 }.minOrNull()
        return cut?.let { name.take(it) } ?: name
    }

    /** The named places of [tile]: a business or a sight each, stops left to the map of Mapbox. */
    fun places(service: Service, tile: VectorTile, id: Tile, language: String): List<Place> {
        val names = when (service) {
            Service.Here -> listOf("pois")
            Service.TomTom -> listOf("poi")
            Service.Esri -> ESRI_PLACES.keys
            Service.Mapbox -> return emptyList()
        }
        val n = (1 shl id.z).toDouble()
        val out = ArrayList<Place>()
        for (layerName in names) {
            val layer = tile.layers[layerName] ?: continue
            for (f in layer.features) place(service, f, layerName, layer, id, n, language)?.let { out += it }
        }
        return out
    }

    /** One feature of a layer of places, when it is a place the map shows. */
    private fun place(service: Service, f: VectorTile.Feature, layerName: String, layer: VectorTile.Layer, id: Tile, n: Double, language: String): Place? {
        if (f.shape != VectorTile.Shape.Point) return null
        val words = when (service) {
            Service.Here -> listOfNotNull(f.text("kind"), f.text("kind_detail"))
            Service.TomTom -> listOfNotNull(f.text("category"), f.text("subcategory"))
            else -> listOfNotNull(f.text("category_labels"))
        }
        if (service == Service.Here && f.text("kind") in HERE_STOPS || service == Service.TomTom && f.text("group") == "transport") return null
        val kind = if (service == Service.Esri) esriKind(words.firstOrNull(), ESRI_PLACES[layerName]) else Kind.of(*words.toTypedArray())
        if (kind !in SHOWN || kind == Kind.Health && words.none { w -> HOSPITAL.any { it in w.lowercase() } }) return null
        val name = label(service, f, language) ?: return null
        val (x, y) = f.parts.firstOrNull()?.takeIf { it.size >= 2 } ?: return null
        val category = if (service == Service.Esri) words.firstOrNull()?.substringAfterLast('>') else words.firstOrNull()
        return Place(name, Mercator.point((id.x + x.toDouble() / layer.extent) / n, (id.y + y.toDouble() / layer.extent) / n), kind, service, category = word(category))
    }

    /** The layers of Esri's places (World_Places_v2, Foursquare's) of what one goes to, with what a place of each is when nothing more is said. */
    val ESRI_PLACES = mapOf(
        "Food and Drink place" to Kind.Food, "Shop or Service place" to null, "Lodging place" to Kind.Hotel, "Medical place" to null,
        "Arts and Entertainment place" to Kind.Culture, "Landmark place" to Kind.Culture, "Outdoors place" to Kind.Park, "Sport place" to Kind.Sport,
        "Religion place" to Kind.Worship, "Transportation place" to null, "POI Other place" to null,
    )

    /** What Foursquare's first word says when the rest says nothing: « Dining and Drinking > Bistro ». */
    private val ESRI_FAMILIES = mapOf(
        "dining and drinking" to Kind.Food, "retail" to Kind.Shop, "arts and entertainment" to Kind.Culture, "sports and recreation" to Kind.Sport,
        "health and medicine" to Kind.Health,
    )

    /**
     * The kind of one of Esri's places, from Foursquare's category, most precise last: « Retail > Food and Beverage Retail >
     * Supermarket ». The most precise word that says one wins; what sells in a place to eat stays one: « Dessert Shop ».
     */
    private fun esriKind(labels: String?, layer: Kind?): Kind {
        val levels = labels?.split('>')?.map { it.folded() }?.filter { it.isNotEmpty() }.orEmpty()
        val usual = ESRI_FAMILIES[levels.firstOrNull()]
        val said = levels.drop(1).asReversed().map { Kind.of(it) }.firstOrNull { it != Kind.Place }
        return when {
            said == null -> usual ?: layer ?: Kind.Place
            usual == Kind.Food && said !in setOf(Kind.Food, Kind.Cafe, Kind.Bar, Kind.Bakery) -> Kind.Food
            else -> said
        }
    }

    /**
     * The places Mapbox knows (streets-v8-lite, the tiles its Standard map is drawn from), with what decides whether and
     * where its map draws them: those of the other services that are the same are left to it.
     */
    fun mapboxPlaces(tile: VectorTile, id: Tile, language: String): List<MapboxPlace> {
        val layer = tile.layers["poi_label"] ?: return emptyList()
        val n = (1 shl id.z).toDouble()
        val out = ArrayList<MapboxPlace>()
        for (f in layer.features) {
            if (f.shape != VectorTile.Shape.Point) continue
            val (x, y) = f.parts.firstOrNull()?.takeIf { it.size >= 2 } ?: continue
            // What the map writes first (Standard: `name_en`, else `name`), then its other names.
            val names = listOfNotNull(f.text("name_en"), f.text("name"), f.text("name_$language")).mapNotNull(::name).distinct()
            if (names.isEmpty()) continue
            val at = Mercator.point((id.x + x.toDouble() / layer.extent) / n, (id.y + y.toDouble() / layer.extent) / n)
            out += MapboxPlace(names, at, f.number("filterrank")?.toInt() ?: 5, f.number("sizerank")?.toInt() ?: 16, f.text("class").orEmpty())
        }
        return out
    }

    /**
     * One list of what the services say: a thing several of them know is there once, with all of them behind it. Of the
     * localities and of the buildings without a name, only the nearest is kept.
     */
    fun merge(all: List<List<Nearby>>): List<Nearby> {
        val groups = LinkedHashMap<String, MutableList<Nearby>>()
        for (thing in all.flatten()) {
            val key = if (thing.name != null) "${family(thing.trait)}|${spelled(thing.name)}" else "${thing.trait}|${thing.kind?.takeIf { thing.trait != Trait.Building }}"
            groups.getOrPut(key) { ArrayList() } += thing
        }
        val merged = groups.values.map { same ->
            val nearest = same.minBy { it.distance }
            val heights = same.filter { it.distance <= nearest.distance + 3 }.mapNotNull { it.heightM }.sorted()
            nearest.copy(
                // Written out rather than abbreviated.
                name = same.mapNotNull { it.name }.maxByOrNull { n -> n.length - if ('.' in n) 100 else 0 },
                by = same.flatMap { it.by }.toSet(),
                // The word most services use; a word before none.
                kind = same.mapNotNull { it.kind }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
                heightM = heights.getOrNull(heights.size / 2),
                at = nearest.at ?: same.firstNotNullOfOrNull { it.at },
            )
        }
        return tidy(merged)
    }

    private fun tidy(list: List<Nearby>): List<Nearby> {
        val sorted = list.sortedWith(compareBy({ it.distance }, { it.trait }))
        val locality = sorted.firstOrNull { it.trait == Trait.Locality }
        val plain = sorted.filter { it.trait == Trait.Building && it.name == null }
        // A large building is drawn in parts: its height is that of the tallest one at the point.
        val building = plain.filter { it.distance <= plain.first().distance + 1 }.maxByOrNull { it.heightM ?: 0.0 }
        val seen = HashSet<List<Any?>>()
        // A building known by its name needs no second line for its walls.
        val known = sorted.any { it.trait == Trait.Building && it.name != null && building != null && it.distance <= building.distance + 1 }
        return sorted.filter { (it.trait != Trait.Locality || it === locality) && (it.trait != Trait.Building || it.name != null || it === building && !known) }
            .filter { seen.add(listOf(it.trait, it.name?.let(::spelled), it.kind.takeIf { _ -> it.name == null })) }
    }

    /** One service's water is another's natural feature. */
    private fun family(t: Trait): String = when (t) {
        Trait.Water, Trait.Waterway, Trait.Nature -> "water"
        Trait.LandUse, Trait.LandCover -> "land"
        Trait.Place, Trait.Stop, Trait.Airport, Trait.Building -> "place"
        else -> t.name
    }

    /** A name as it is compared: without accents, and with the abbreviations of street signs written out. */
    internal fun spelled(name: String): String = name.folded().split(' ').mapIndexed { i, w -> (if (i == 0) STREETS[w] else null) ?: SHORT[w] ?: w }.joinToString(" ")

    private val STREETS = mapOf("pl" to "place", "av" to "avenue", "ave" to "avenue", "bd" to "boulevard", "bld" to "boulevard", "blvd" to "boulevard", "boul" to "boulevard", "r" to "rue", "rte" to "route", "ch" to "chemin", "che" to "chemin", "all" to "allee", "al" to "allee", "crs" to "cours", "cr" to "cours", "imp" to "impasse", "sq" to "square", "q" to "quai", "pass" to "passage", "res" to "residence", "fbg" to "faubourg", "fg" to "faubourg", "esp" to "esplanade", "prom" to "promenade")
    private val SHORT = mapOf("st" to "saint", "ste" to "sainte", "dr" to "docteur", "gal" to "general", "mal" to "marechal", "pdt" to "president", "prof" to "professeur", "cdt" to "commandant", "col" to "colonel", "cap" to "capitaine")

    /** Street furniture says nothing of where one is. */
    internal val CLUTTER = setOf("information board", "guidepost", "board", "bench", "waste basket", "recycling", "vending machine", "street lamp", "bollard", "post box", "information", "tactile map")

    // ----- Distances, in the units of the tile -----

    /** The point of a feature nearest to ([x], [y]): the point itself inside an area. */
    private fun nearest(f: VectorTile.Feature, x: Double, y: Double): Pair<Double, Double>? {
        if (f.shape == VectorTile.Shape.Polygon && inside(f.parts, x, y)) return x to y
        var best: Pair<Double, Double>? = null
        var least = Double.POSITIVE_INFINITY
        fun keep(cx: Double, cy: Double) {
            val d = hypot(x - cx, y - cy)
            if (d < least) {
                least = d
                best = cx to cy
            }
        }
        for (part in f.parts) {
            if (part.size == 2) keep(part[0].toDouble(), part[1].toDouble())
            for (i in 0 until part.size - 3 step 2) {
                val (ax, ay) = part[i].toDouble() to part[i + 1].toDouble()
                val dx = part[i + 2] - ax
                val dy = part[i + 3] - ay
                val squared = dx * dx + dy * dy
                val t = if (squared == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / squared).coerceIn(0.0, 1.0)
                keep(ax + t * dx, ay + t * dy)
            }
        }
        return best
    }

    /** Even-odd rule, over all the rings: holes and several polygons included. */
    private fun inside(rings: List<IntArray>, x: Double, y: Double): Boolean {
        var odd = false
        for (r in rings) for (i in 0 until r.size - 3 step 2) {
            val (ax, ay) = r[i].toDouble() to r[i + 1].toDouble()
            val (bx, by) = r[i + 2].toDouble() to r[i + 3].toDouble()
            if ((ay > y) != (by > y) && x < (bx - ax) * (y - ay) / (by - ay) + ax) odd = !odd
        }
        return odd
    }

    // ----- What each service calls things -----

    private fun label(service: Service, f: VectorTile.Feature, language: String): String? = when (service) {
        Service.Here -> listOf("name:$language", "name")
        Service.Esri -> listOf("_name_$language", "_name_global", "_name", "_name_local")
        else -> listOf("name_$language", "name")
    }.firstNotNullOfOrNull { f.text(it) }?.let(::name)

    /** A name someone would use: identifiers of operators (`saintelune_parking_Arceau_20417`) are none. */
    internal fun name(text: String): String? {
        val t = text.replace(IDENTIFIER, "").split(Regex("\\s+")).joinToString(" ").trim()
        if (t.isEmpty() || '_' in t || t.none { it.isLetterOrDigit() }) return null
        return t.take(MAX_NAME)
    }

    /** What operators add to the name of a stand: `Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q`. */
    private val IDENTIFIER = Regex("[-_ ]+\\d{3,}[-_ ]+[A-Za-z]*\\d\\w{3,}$")

    /** `living_street` → `living street`. */
    internal fun word(kind: String?): String? = kind?.replace('_', ' ')?.replace('-', ' ')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    private fun here(layer: String, f: VectorTile.Feature, name: () -> String?): Thing? {
        val kind = f.text("kind")
        val detail = f.text("kind_detail")
        val shape = f.shape
        return when {
            // A zone of traffic rules is no use of the land.
            layer == "landuse" && shape == VectorTile.Shape.Polygon && kind != null && kind != "low_emission_zone" -> Thing(Trait.LandUse, name(), word(kind))
            layer == "water" && shape == VectorTile.Shape.Polygon -> Thing(Trait.Water, name(), null)
            layer == "water" && shape == VectorTile.Shape.Line -> Thing(Trait.Waterway, name(), word(kind))
            layer == "buildings" && shape == VectorTile.Shape.Polygon -> building(name(), detail, f.number("height"))
            layer == "roads" && shape == VectorTile.Shape.Line -> name()?.let { Thing(Trait.Road, it, word(detail ?: kind)) }
            layer == "places" && shape == VectorTile.Shape.Point -> name()?.let { Thing(Trait.Locality, it, word(detail ?: kind)) }
            layer == "pois" && shape == VectorTile.Shape.Point -> name()?.let { Thing(if (kind in HERE_STOPS) Trait.Stop else Trait.Place, it, word(kind)) }
            else -> null
        }
    }

    private val HERE_STOPS = setOf("station", "bus_stop", "tram_stop", "ferry_terminal", "subway_entrance")

    private fun tomtom(layer: String, f: VectorTile.Feature, name: () -> String?): Thing? {
        val category = f.text("category")
        val sub = f.text("subcategory")
        val shape = f.shape
        return when {
            layer == "land_use" && shape == VectorTile.Shape.Polygon -> (f.text("primary_tag")?.substringAfter(':', "")?.takeIf { it.isNotEmpty() } ?: category)?.let { Thing(Trait.LandUse, name(), word(it)) }
            layer == "land_cover" && shape == VectorTile.Shape.Polygon && category != null -> Thing(Trait.LandCover, name(), word(category))
            layer == "water" && shape == VectorTile.Shape.Polygon -> Thing(Trait.Water, name(), null)
            layer == "water_lines" && shape == VectorTile.Shape.Line -> Thing(Trait.Waterway, name(), word(category))
            layer == "buildings" && shape == VectorTile.Shape.Polygon -> building(name(), sub, f.number("height"))
            layer == "roads" && shape == VectorTile.Shape.Line -> name()?.let { Thing(Trait.Road, it, word(sub ?: category)) }
            layer == "places" && shape == VectorTile.Shape.Point -> name()?.let { Thing(Trait.Locality, it, word(sub ?: category)) }
            layer == "carto_labels" && shape == VectorTile.Shape.Point -> name()?.let { Thing(Trait.Nature, it, null) }
            layer == "poi" && shape == VectorTile.Shape.Point -> name()?.let {
                val stop = f.text("group") == "transport" && listOf("station", "stop", "terminal").any { w -> w in category.orEmpty() }
                Thing(if (stop) Trait.Stop else Trait.Place, it, word(category))
            }
            else -> null
        }
    }

    /** Esri's layers are named after what they hold; numbers tell the kinds apart. */
    private fun esri(layer: String, f: VectorTile.Feature, name: () -> String?): Thing? {
        val symbol = f.number("_symbol")?.toInt()
        val shape = f.shape
        if (shape == VectorTile.Shape.Polygon) return when (layer) {
            "Park or farming" -> Thing(Trait.LandUse, null, "park or farming")
            "Openspace or forest" -> Thing(Trait.LandUse, null, "open space or forest")
            "Admin0 forest or park", "Admin1 forest or park" -> Thing(Trait.LandUse, null, "forest or park")
            "Golf course", "Cemetery", "Zoo", "Beach" -> Thing(Trait.LandUse, null, layer.lowercase())
            "Vegetation small scale" -> Thing(Trait.LandCover, null, "vegetation")
            "Water area" -> when (symbol) {
                1 -> Thing(Trait.LandCover, null, "playa")
                2 -> Thing(Trait.LandCover, null, "ice")
                3 -> Thing(Trait.LandCover, null, "swamp")
                else -> Thing(Trait.Water, null, null)
            }
            "Marine area", "Water area large scale" -> Thing(Trait.Water, null, null)
            "Building" -> Thing(Trait.Building, null, null)
            else -> null
        }
        return when (layer) {
            // The names of roads are lines of their own, by class.
            "Road/label" -> ESRI_ROADS[f.number("_label_class")?.toInt()]?.let { kind -> name()?.let { Thing(Trait.Road, it, kind) } }
            "Water line/label", "Water line large scale/label" -> name()?.let { Thing(Trait.Waterway, it, null) }
            "Water line", "Water line large scale" -> Thing(Trait.Waterway, null, null)
            "City small scale", "City large scale" -> name()?.let { Thing(Trait.Locality, it, "city") }
            "Neighborhood" -> name()?.let { Thing(Trait.Locality, it, "neighbourhood") }
            "Marine area/label", "Water area large scale/label", "Water area/label", "Landform/label" -> name()?.let { Thing(Trait.Nature, it, null) }
            "Airport/label" -> name()?.let { Thing(Trait.Airport, it, null) }
            else -> null
        }
    }

    private val ESRI_ROADS = mapOf(0 to "motorway", 1 to "motorway", 75 to "motorway", 2 to "major road", 3 to "major road", 4 to "minor road", 5 to "minor road", 6 to "pedestrian")

    private fun building(name: String?, kind: String?, height: Double?): Thing =
        Thing(Trait.Building, name, word(kind)?.takeIf { !it.startsWith("building") && it != "yes" }, height?.takeIf { it > 0 && it < 1_000 })
}

/** A place on Mapbox's map, as its tiles give it. */
data class MapboxPlace(
    /** Its names, the one its map writes first. */
    val names: List<String>,
    val position: LatLon,
    /** How important it is, the most first (`filterrank`); how large its name is written (`sizerank`); its class. */
    val rank: Int,
    val size: Int,
    val group: String,
) {
    val name: String get() = names.first()
}
