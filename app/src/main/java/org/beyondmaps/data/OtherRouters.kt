package org.beyondmaps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Maneuver
import org.beyondmaps.core.Polyline
import org.beyondmaps.core.Route
import org.beyondmaps.core.Router
import org.beyondmaps.core.Span
import org.beyondmaps.core.Step
import org.beyondmaps.core.StopVisit
import org.beyondmaps.core.Toll
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.calm
import org.beyondmaps.core.spans
import java.time.Instant

/** HERE Routing v8 and Public Transit v8: its routes beside the others', and the tolls and limits along a line of another. */
class HereRouting(private val http: Http, private val quota: Quota, private val key: String) {
    val available get() = key.isNotEmpty()

    private suspend fun ask(product: Product, request: okhttp3.Request): JsonElement {
        if (!available) throw ServiceException(Failure.NoKey, HerePlaces.NAME)
        quota.spend(product)
        return http.json(HerePlaces.NAME, request, key)
    }

    private fun query(request: RouteRequest): Map<String, String?> = mapOf(
        "transportMode" to when (request.mode) {
            TravelMode.Drive -> "car"
            TravelMode.Walk -> "pedestrian"
            TravelMode.Cycle -> "bicycle"
            TravelMode.Transit -> throw ServiceException(Failure.BadRequest, HerePlaces.NAME)
        },
        "origin" to request.origin.latLon(),
        "destination" to request.destination.latLon(),
        "departureTime" to (request.timing as? Timing.DepartAt)?.at?.toString(),
        "arrivalTime" to (request.timing as? Timing.ArriveBy)?.at?.toString(),
        "avoid[features]" to request.avoid.joinToString(",") {
            when (it) {
                Avoid.Tolls -> "tollRoad"
                Avoid.Motorways -> "controlledAccessHighway"
                Avoid.Ferries -> "ferry"
            }
        }.ifEmpty { null },
        "lang" to request.language,
        "units" to if (request.imperial) "imperial" else "metric",
        "apiKey" to key,
    )

    private fun url(request: RouteRequest, extra: Map<String, String?>): okhttp3.Request {
        val base = Http.get("https://router.hereapi.com/v8/routes", query(request) + extra)
        if (request.stops.size == 2) return base
        val via = base.url.newBuilder().apply { request.stops.drop(1).dropLast(1).forEach { addQueryParameter("via", it.latLon()) } }.build()
        return base.newBuilder().url(via).build()
    }

    suspend fun routes(request: RouteRequest): List<Route> = parse(
        // Only drives come with traffic, which HERE counts apart.
        ask(if (request.mode == TravelMode.Drive) Product.HereRoutes else Product.HereRoutesNoTraffic, url(request, mapOf(
            "return" to "polyline,summary,actions,instructions,turnByTurnActions,typicalDuration" + if (request.mode == TravelMode.Drive) ",tolls" else "",
            "spans" to if (request.mode == TravelMode.Drive) "maxSpeed" else null,
            "tolls[summaries]" to if (request.mode == TravelMode.Drive) "total" else null,
            "currency" to if (request.mode == TravelMode.Drive) "EUR" else null,
            "alternatives" to if (request.alternatives && request.stops.size == 2) "2" else null,
        ))),
        request.mode,
    )

    /** Its trips by public transport (Public Transit API v8), beside Transitous's. */
    suspend fun transit(request: RouteRequest, words: TransitWords): List<Route> {
        val time = when (val t = request.timing) {
            is Timing.DepartAt -> "departureTime" to t.at.toString()
            is Timing.ArriveBy -> "arrivalTime" to t.at.toString()
            Timing.Now -> null
        }
        val answer = ask(Product.HereTransit, Http.get("https://transit.router.hereapi.com/v8/routes", mapOf(
            "origin" to request.origin.latLon(), "destination" to request.destination.latLon(),
            "return" to "polyline,travelSummary,intermediate", "lang" to request.language, "alternatives" to "3", "apiKey" to key,
        ) + listOfNotNull(time)))
        return withContext(Dispatchers.Default) { transitRoutes(answer, words) }
    }

    /** The price of the tolls and the speed limits along a line another service computed. */
    suspend fun along(line: List<LatLon>): Pair<Toll?, List<Span<Double>>> {
        val trace = thin(line)
        val body = buildJsonObject {
            putJsonArray("trace") {
                trace.forEach { p ->
                    addJsonObject {
                        put("lat", p.lat)
                        put("lng", p.lon)
                    }
                }
            }
        }
        val answer = ask(Product.HereImport, Http.post("https://router.hereapi.com/v8/import", body, mapOf(
            "transportMode" to "car", "return" to "polyline,summary,tolls", "tolls[summaries]" to "total", "spans" to "maxSpeed", "currency" to "EUR", "apiKey" to key,
        )))
        val sections = answer["routes"][0]["sections"].list
        return toll(sections) to limits(sections, line)
    }

    companion object {
        /** HERE takes long lines, but not endless ones: straight stretches need few points. */
        internal fun thin(line: List<LatLon>, max: Int = 3_000): List<LatLon> {
            if (line.size <= max) return line
            val step = line.size.toDouble() / (max - 1)
            return (0 until max - 1).map { line[(it * step).toInt()] } + line.last()
        }

        private fun toll(sections: List<JsonElement>): Toll? {
            val totals = sections.mapNotNull { it["summary"]["tolls"]["total"] }
            val amount = totals.sumOf { it["value"].num ?: 0.0 }
            return if (amount > 0) Toll(amount, totals.first()["currency"].str ?: "EUR") else null
        }

        /** HERE's limits, put on [line]: each stretch of it takes the limit of the nearest point of HERE's own line. */
        private fun limits(sections: List<JsonElement>, line: List<LatLon>): List<Span<Double>> {
            val points = ArrayList<LatLon>()
            val values = ArrayList<Double?>()
            for (section in sections) {
                val own = section["polyline"].str?.let { runCatching { Polyline.decodeFlexible(it) }.getOrNull() } ?: continue
                val spans = section["spans"].list
                spans.forEachIndexed { i, span ->
                    val from = span["offset"].int ?: 0
                    val to = spans.getOrNull(i + 1)["offset"].int ?: own.size
                    val limit = span["maxSpeed"].num?.let { it * 3.6 }
                    for (k in from until to.coerceAtMost(own.size)) {
                        points += own[k]
                        values += limit
                    }
                }
            }
            if (points.size < 2) return emptyList()
            var cursor = 0
            val onLine = (0 until line.size - 1).map { i ->
                val middle = Geodesy.between(line[i], line[i + 1], 0.5)
                // Both lines run the same way: the search goes on from the last match.
                var best = cursor
                var bestOff = Double.MAX_VALUE
                var k = cursor
                var ahead = 0.0
                while (k < points.size - 1 && ahead < 2_000) {
                    val off = Geodesy.project(middle, points[k], points[k + 1]).second
                    if (off < bestOff) {
                        bestOff = off
                        best = k
                    }
                    ahead += Geodesy.quick(points[k], points[k + 1])
                    k++
                }
                if (bestOff < 30) {
                    cursor = best
                    values[best]
                } else null
            }
            return spans(onLine).mapNotNull { s -> s.value?.let { Span(s.from, s.to, Math.round(it).toDouble()) } }
        }

        internal fun transitRoutes(answer: JsonElement, words: TransitWords): List<Route> = answer["routes"].list.mapNotNull { transitRoute(it, words) }
            .ifEmpty { throw ServiceException(Failure.NotFound, HerePlaces.NAME, answer["notices"][0]["title"].str) }

        private fun transitRoute(r: JsonElement, words: TransitWords): Route? {
            val sections = r["sections"].list
            val legs = sections.mapIndexed { i, s -> leg(s, i == 0, i == sections.lastIndex, words) ?: return null }
            // A walk alone is no trip by public transport.
            if (legs.none { !it.isWalk }) return null
            val line = ArrayList<LatLon>()
            val steps = ArrayList<Step>()
            var distance = 0.0
            for (leg in legs) {
                val length = leg.distanceM ?: Geodesy.length(leg.geometry)
                distance += length
                steps += Step(
                    instruction = if (leg.isWalk) words.walkTo(leg.to.name) else words.take(leg.line.orEmpty(), leg.headsign, leg.from.name),
                    maneuver = Maneuver(if (leg.isWalk) "walk" else "transit", leg.mode.lowercase(java.util.Locale.ROOT)),
                    distanceM = length,
                    durationS = leg.seconds,
                    at = leg.from.position,
                    travel = leg.mode.lowercase(java.util.Locale.ROOT),
                )
                line += if (line.isNotEmpty() && line.last() == leg.geometry.firstOrNull()) leg.geometry.drop(1) else leg.geometry
            }
            steps += Step(words.arriveAt(legs.last().to.name), Maneuver("arrive"), 0.0, 0.0, legs.last().to.position)
            val departure = legs.first().departure
            val arrival = legs.last().arrival
            return Route(
                mode = TravelMode.Transit,
                router = Router.Here,
                distanceM = distance,
                durationS = (arrival.epochSecond - departure.epochSecond).toDouble(),
                summary = legs.filter { !it.isWalk }.mapNotNull { it.line }.joinToString(" → "),
                geometry = line,
                steps = steps,
                legs = legs,
                departure = departure,
                arrival = arrival,
            )
        }

        /** HERE's modes in MOTIS's words, which the app knows. */
        private val MODES = mapOf(
            "pedestrian" to "WALK", "highSpeedTrain" to "HIGHSPEED_RAIL", "intercityTrain" to "LONG_DISTANCE", "interRegionalTrain" to "REGIONAL_FAST_RAIL",
            "regionalTrain" to "REGIONAL_RAIL", "cityTrain" to "SUBURBAN", "subway" to "SUBWAY", "monorail" to "SUBWAY", "lightRail" to "TRAM",
            "bus" to "BUS", "privateBus" to "BUS", "busRapid" to "BUS", "ferry" to "FERRY", "aerial" to "AERIAL_LIFT", "inclined" to "FUNICULAR", "flight" to "AIRPLANE",
        )

        private fun leg(s: JsonElement, first: Boolean, last: Boolean, words: TransitWords): Leg? {
            val transport = s["transport"]
            val mode = if (s["type"].str == "pedestrian") "WALK" else MODES[transport["mode"].str] ?: "BUS"
            val from = visit(s["departure"], if (first) words.start else null) ?: return null
            val to = visit(s["arrival"], if (last) words.destination else null) ?: return null
            val departure = from.time ?: return null
            val arrival = to.time ?: return null
            return Leg(
                mode = mode,
                line = transport["shortName"].str ?: transport["name"].str,
                headsign = transport["headsign"].str?.calm(),
                agency = s["agency"]["name"].str,
                from = from,
                to = to,
                departure = departure,
                arrival = arrival,
                scheduledDeparture = from.scheduled,
                realtime = s["departure"]["delay"].num != null,
                cancelled = false,
                stops = s["intermediateStops"].list.mapNotNull { visit(it["departure"], null) },
                distanceM = s["travelSummary"]["length"].num,
                color = Transitous.color(transport["color"].str),
                textColor = Transitous.color(transport["textColor"].str),
                geometry = s["polyline"].str?.let { runCatching { Polyline.decodeFlexible(it) }.getOrNull() }?.takeIf { it.size > 1 } ?: listOf(from.position, to.position),
                tripId = null,
            )
        }

        /** Where a ride or a walk starts or ends: a stop, or the start and the end of the trip, which HERE leaves unnamed. */
        private fun visit(e: JsonElement?, end: String?): StopVisit? {
            val place = e["place"]
            val time = instant(e["time"].str)
            return StopVisit(
                name = place["name"].str ?: end ?: return null,
                position = LatLon.of(place["location"]["lat"].num, place["location"]["lng"].num) ?: return null,
                stopId = place["id"].str,
                time = time,
                // A delay is given only with real-time data: the timetable's time is what is left without it.
                scheduled = e["delay"].num?.let { d -> time?.minusSeconds(d.toLong()) } ?: time,
                platform = place["platform"].str,
            )
        }

        internal fun parse(answer: JsonElement, mode: TravelMode): List<Route> = answer["routes"].list.mapNotNull { route(it, mode) }
            .ifEmpty { throw ServiceException(Failure.NotFound, HerePlaces.NAME, answer["notices"][0]["title"].str) }

        private fun route(r: JsonElement, mode: TravelMode): Route? {
            val sections = r["sections"].list
            val line = ArrayList<LatLon>()
            val steps = ArrayList<Step>()
            val limits = ArrayList<Span<Double>>()
            val roads = LinkedHashMap<String, Double>()
            sections.forEachIndexed { index, section ->
                val own = section["polyline"].str?.let { runCatching { Polyline.decodeFlexible(it) }.getOrNull() }.orEmpty()
                if (own.isEmpty()) return null
                val turns = section["turnByTurnActions"].list
                section["actions"].list.forEach { a ->
                    val action = a["action"].str ?: return@forEach
                    // The arrival of a section that is not the last is told by the next departure.
                    if (action == "arrive" && index < sections.lastIndex) return@forEach
                    val at = (a["offset"].int ?: 0).coerceIn(own.indices)
                    val length = a["length"].num ?: 0.0
                    val turn = turns.firstOrNull { it["offset"].int == a["offset"].int && it["action"].str == action }
                    val next = turn["nextRoad"]
                    steps += Step(
                        instruction = instruction(a["instruction"].str.orEmpty(), length),
                        maneuver = maneuver(action, a["direction"].str, a["severity"].str, a["exit"].int),
                        distanceM = length,
                        durationS = a["duration"].num ?: 0.0,
                        at = own[at],
                        road = listOfNotNull(next["number"][0]["value"].str, next["name"][0]["value"].str).joinToString(" ").ifEmpty { null },
                        sign = next["toward"].list.mapNotNull { it["value"].str }.take(2).joinToString(", ").ifEmpty { null },
                        bearingAfter = own.getOrNull(at + 1)?.let { Geodesy.bearing(own[at], it) },
                    )
                }
                turns.forEach { t ->
                    val road = t["nextRoad"]["number"][0]["value"].str ?: t["nextRoad"]["name"][0]["value"].str ?: return@forEach
                    roads[road] = (roads[road] ?: 0.0) + (t["length"].num ?: 0.0)
                }
                val base = if (line.isNotEmpty() && line.last() == own.first()) line.size - 1 else line.size
                val spans = section["spans"].list
                spans.forEachIndexed { i, s ->
                    val value = s["maxSpeed"].num?.let { Math.round(it * 3.6).toDouble() } ?: return@forEachIndexed
                    limits += Span(base + (s["offset"].int ?: 0), base + (spans.getOrNull(i + 1)["offset"].int ?: (own.size - 1)), value)
                }
                line += if (base == line.size) own else own.drop(1)
            }
            if (line.size < 2 || steps.isEmpty()) return null
            val toll = toll(sections)
            return Route(
                mode = mode,
                router = Router.Here,
                distanceM = sections.sumOf { it["summary"]["length"].num ?: 0.0 },
                durationS = sections.sumOf { it["summary"]["duration"].num ?: 0.0 },
                typicalS = sections.mapNotNull { it["summary"]["typicalDuration"].num }.takeIf { it.size == sections.size }?.sum(),
                summary = longest(roads),
                geometry = line,
                steps = steps,
                limits = limits,
                hasToll = toll != null,
                hasFerry = sections.any { it["transport"]["mode"].str == "ferry" },
                toll = toll,
                notices = sections.flatMap { it["notices"].list }.mapNotNull { it["title"].str }.distinct(),
            )
        }

        /** The two roads the most distance is covered on, in the order travelled. */
        internal fun longest(roads: Map<String, Double>): String {
            val kept = roads.entries.sortedByDescending { it.value }.take(2).map { it.key }.toSet()
            return roads.keys.filter { it in kept }.joinToString(", ")
        }

        /** HERE ends its instructions with how far to go ("… Go for 208 m."), which the app shows apart. */
        private fun instruction(text: String, length: Double): String {
            val cut = text.lastIndexOf(". ")
            return if (length > 0 && cut > 0 && text.substring(cut).any(Char::isDigit)) text.take(cut + 1) else text
        }

        private fun maneuver(action: String, direction: String?, severity: String?, exit: Int?): Maneuver {
            val side = direction?.takeIf { it == "left" || it == "right" }
            val turn = when {
                side == null -> "straight"
                severity == "light" -> "slight $side"
                severity == "heavy" -> "sharp $side"
                else -> side
            }
            val slight = side?.let { "slight $it" } ?: "straight"
            return when (action) {
                "depart" -> Maneuver("depart")
                "arrive" -> Maneuver("arrive")
                "turn" -> Maneuver("turn", turn)
                "uTurn" -> Maneuver("turn", "uturn")
                "keep" -> Maneuver("fork", slight)
                "ramp", "enterHighway" -> Maneuver("on ramp", slight)
                "exit" -> Maneuver("off ramp", slight)
                "roundaboutEnter", "roundaboutPass" -> Maneuver("roundabout", turn, exit)
                "roundaboutExit" -> Maneuver("exit roundabout", turn, exit)
                else -> Maneuver("continue", "straight")
            }
        }
    }
}

/** TomTom's routes: its Routing API of before Orbis, which also goes on foot and by bike; by car, with the traffic of the moment. */
class TomTomRouting(private val http: Http, private val quota: Quota, private val key: String) {
    suspend fun routes(request: RouteRequest): List<Route> {
        if (key.isEmpty()) throw ServiceException(Failure.NoKey, TomTomPlaces.NAME)
        val mode = when (request.mode) {
            TravelMode.Drive -> "car"
            TravelMode.Walk -> "pedestrian"
            TravelMode.Cycle -> "bicycle"
            TravelMode.Transit -> throw ServiceException(Failure.BadRequest, TomTomPlaces.NAME)
        }
        quota.spend(Product.TomTomRoutes)
        val drive = request.mode == TravelMode.Drive
        val base = Http.get(
            "${TomTomPlaces.BASE}/routing/1/calculateRoute/${request.stops.joinToString(":") { it.latLon() }}/json",
            mapOf(
                "travelMode" to mode, "instructionsType" to "text", "language" to if (request.language.startsWith("fr")) "fr-FR" else "en-GB",
                "routeRepresentation" to "polyline", "maxAlternatives" to if (request.alternatives && request.stops.size == 2) "2" else null,
                "traffic" to drive.toString(), "computeTravelTimeFor" to if (drive) "all" else null,
                "departAt" to (request.timing as? Timing.DepartAt)?.at?.toString(),
                "arriveAt" to (request.timing as? Timing.ArriveBy)?.at?.toString(),
                // This API takes its key in the address, not in a header.
                "key" to key,
            ),
        )
        val url = base.url.newBuilder().apply {
            request.avoid.forEach { addQueryParameter("avoid", when (it) { Avoid.Tolls -> "tollRoads"; Avoid.Motorways -> "motorways"; Avoid.Ferries -> "ferries" }) }
            if (drive) listOf("tollRoad", "ferry").forEach { addQueryParameter("sectionType", it) }
        }.build()
        return parse(http.json(TomTomPlaces.NAME, base.newBuilder().url(url).build(), key), request.mode)
    }

    companion object {
        internal fun parse(answer: JsonElement, mode: TravelMode): List<Route> = answer["routes"].list.mapNotNull { route(it, mode) }
            .ifEmpty { throw ServiceException(Failure.NotFound, TomTomPlaces.NAME) }

        private fun route(r: JsonElement, mode: TravelMode): Route? {
            val line = ArrayList<LatLon>()
            for (leg in r["legs"].list) {
                val points = leg["points"].list.mapNotNull { LatLon.of(it["latitude"].num, it["longitude"].num) }
                line += if (line.isNotEmpty() && points.firstOrNull() == line.last()) points.drop(1) else points
            }
            if (line.size < 2) return null
            val summary = r["summary"]
            val length = summary["lengthInMeters"].num ?: Geodesy.length(line)
            val instructions = r["guidance"]["instructions"].list
            val roads = LinkedHashMap<String, Double>()
            val steps = instructions.mapIndexedNotNull { i, ins ->
                val next = instructions.getOrNull(i + 1)
                val index = ins["pointIndex"].int?.coerceIn(line.indices)
                val at = index?.let { line[it] } ?: LatLon.of(ins["point"]["latitude"].num, ins["point"]["longitude"].num) ?: return@mapIndexedNotNull null
                val from = ins["routeOffsetInMeters"].num ?: 0.0
                val distance = ((next?.get("routeOffsetInMeters").num ?: length) - from).coerceAtLeast(0.0)
                val seconds = ((next?.get("travelTimeInSeconds").num ?: summary["travelTimeInSeconds"].num ?: 0.0) - (ins["travelTimeInSeconds"].num ?: 0.0)).coerceAtLeast(0.0)
                ins["street"].str?.let { roads[it] = (roads[it] ?: 0.0) + distance }
                Step(
                    instruction = ins["message"].str.orEmpty(),
                    maneuver = maneuver(ins["maneuver"].str, ins["roundaboutExitNumber"].int),
                    distanceM = distance,
                    durationS = seconds,
                    at = at,
                    road = ins["street"].str,
                    sign = ins["signpostText"].str,
                    bearingAfter = index?.let { line.getOrNull(it + 1) }?.let { Geodesy.bearing(at, it) },
                )
            }
            if (steps.isEmpty()) return null
            val sections = r["sections"].list.mapNotNull { it["sectionType"].str }
            return Route(
                mode = mode,
                router = Router.TomTom,
                distanceM = length,
                durationS = summary["travelTimeInSeconds"].num ?: return null,
                typicalS = summary["historicTrafficTravelTimeInSeconds"].num,
                summary = HereRouting.longest(roads),
                geometry = line,
                steps = steps,
                hasToll = "TOLL_ROAD" in sections,
                hasFerry = "FERRY" in sections,
            )
        }

        /** TomTom's maneuvers in Mapbox's words. */
        private fun maneuver(code: String?, exit: Int?): Maneuver = when (code) {
            "DEPART" -> Maneuver("depart")
            "ARRIVE", "ARRIVE_LEFT", "ARRIVE_RIGHT", "WAYPOINT_LEFT", "WAYPOINT_RIGHT", "WAYPOINT_REACHED" -> Maneuver("arrive")
            "TURN_LEFT" -> Maneuver("turn", "left")
            "TURN_RIGHT" -> Maneuver("turn", "right")
            "BEAR_LEFT" -> Maneuver("turn", "slight left")
            "BEAR_RIGHT" -> Maneuver("turn", "slight right")
            "SHARP_LEFT" -> Maneuver("turn", "sharp left")
            "SHARP_RIGHT" -> Maneuver("turn", "sharp right")
            "KEEP_LEFT" -> Maneuver("fork", "slight left")
            "KEEP_RIGHT" -> Maneuver("fork", "slight right")
            "MAKE_UTURN", "TRY_MAKE_UTURN" -> Maneuver("turn", "uturn")
            "ENTER_MOTORWAY", "ENTER_FREEWAY", "ENTER_HIGHWAY", "ENTRANCE_RAMP" -> Maneuver("on ramp", "straight")
            "TAKE_EXIT", "MOTORWAY_EXIT_RIGHT" -> Maneuver("off ramp", "slight right")
            "MOTORWAY_EXIT_LEFT" -> Maneuver("off ramp", "slight left")
            "ROUNDABOUT_CROSS" -> Maneuver("roundabout", "straight", exit)
            "ROUNDABOUT_RIGHT" -> Maneuver("roundabout", "right", exit)
            "ROUNDABOUT_LEFT" -> Maneuver("roundabout", "left", exit)
            "ROUNDABOUT_BACK" -> Maneuver("roundabout", "uturn", exit)
            else -> Maneuver("continue", "straight")
        }
    }
}

/** Esri's routes (World Route): by car with the traffic of the moment, and on foot. It has none by bike. */
class EsriRouting(private val http: Http, private val quota: Quota, private val key: String) {
    suspend fun routes(request: RouteRequest): List<Route> {
        if (key.isEmpty()) throw ServiceException(Failure.NoKey, EsriPlaces.NAME)
        // Its roads to avoid come with those of its way of travelling, which would have to be given whole: it is left out.
        if (request.mode == TravelMode.Cycle || request.mode == TravelMode.Transit || request.avoid.isNotEmpty()) throw ServiceException(Failure.BadRequest, EsriPlaces.NAME)
        quota.spend(Product.EsriRoutes)
        val french = request.language.startsWith("fr")
        // A site is given the points alone: it writes them out as Esri takes them, with its way of walking
        // (web/src/rules.ts). Written whole in an address, what guards a site may take them for an attack and stop them.
        val through = key == Doors.KEY
        val stops = if (through) request.stops.joinToString(";") { it.lonLat() } else buildJsonObject {
            putJsonArray("features") {
                request.stops.forEachIndexed { i, p ->
                    addJsonObject {
                        putJsonObject("geometry") { put("x", p.lon); put("y", p.lat) }
                        // Named, or its directions say "Location 2".
                        putJsonObject("attributes") {
                            put("Name", when (i) {
                                0 -> if (french) "votre départ" else "your start"
                                request.stops.lastIndex -> if (french) "votre destination" else "your destination"
                                else -> if (french) "l'étape $i" else "stop $i"
                            })
                        }
                    }
                }
            }
        }.toString()
        val start = when (val t = request.timing) {
            is Timing.DepartAt -> "${t.at.toEpochMilli()}"
            else -> "now"
        }
        val answer = http.esri(key, "https://route-api.arcgis.com/arcgis/rest/services/World/Route/NAServer/Route_World/solve", mapOf(
            "f" to "json", "stops" to stops, "returnDirections" to "true", "returnRoutes" to "true", "returnStops" to "false",
            "outputLines" to "esriNAOutputLineTrueShape", "outSR" to "4326", "directionsLanguage" to if (french) "fr" else "en",
            "directionsLengthUnits" to "esriNAUKilometers", "directionsOutputType" to "esriDOTComplete", "startTime" to start,
            "travelMode" to if (request.mode != TravelMode.Walk) null else if (through) "walk" else WALKING,
        ))
        return parse(answer, request.mode)
    }

    companion object {
        /** Its way of walking, as `retrieveTravelModes` gives it: it is only taken whole. */
        private const val WALKING = """{"attributeParameterValues":[{"attributeName":"WalkTime","parameterName":"Walking Speed (km/h)","value":5},{"attributeName":"Avoid Private Roads","parameterName":"Restriction Usage","value":"AVOID_MEDIUM"},{"attributeName":"Avoid Roads Unsuitable for Pedestrians","parameterName":"Restriction Usage","value":"AVOID_HIGH"},{"attributeName":"Preferred for Pedestrians","parameterName":"Restriction Usage","value":"PREFER_LOW"},{"attributeName":"Walking","parameterName":"Restriction Usage","value":"PROHIBITED"}],"description":"Follows paths and roads that allow pedestrian traffic and finds solutions that optimize travel time. The walking speed is set to 5 kilometers per hour.","distanceAttributeName":"Kilometers","id":"caFAgoThrvUpkFBW","impedanceAttributeName":"WalkTime","name":"Walking Time","restrictionAttributeNames":["Avoid Private Roads","Avoid Roads Unsuitable for Pedestrians","Preferred for Pedestrians","Walking"],"simplificationTolerance":2,"simplificationToleranceUnits":"esriMeters","timeAttributeName":"WalkTime","type":"WALK","useHierarchy":true,"uturnAtJunctions":"esriNFSBAllowBacktrack"}"""

        internal fun parse(answer: JsonElement, mode: TravelMode): List<Route> {
            val feature = answer["routes"]["features"][0]
            val line = feature["geometry"]["paths"].list.flatMap { path -> path.list.mapNotNull { LatLon.of(it[1].num, it[0].num) } }
                .fold(ArrayList<LatLon>()) { all, p -> if (all.lastOrNull() != p) all += p; all }
            if (line.size < 2) throw ServiceException(Failure.NotFound, EsriPlaces.NAME, answer["error"]["message"].str)
            val attributes = feature["attributes"]
            val minutes = attributes["Total_TravelTime"].num?.takeIf { it > 0 } ?: attributes["Total_WalkTime"].num ?: throw ServiceException(Failure.NotFound, EsriPlaces.NAME)
            // Each direction starts where the length of those before it ends, along the line.
            val along = DoubleArray(line.size)
            for (i in 1 until line.size) along[i] = along[i - 1] + Geodesy.quick(line[i - 1], line[i])
            var done = 0.0
            var cursor = 0
            val roads = LinkedHashMap<String, Double>()
            val features = answer["directions"][0]["features"].list
            val steps = features.mapIndexedNotNull { i, f ->
                val a = f["attributes"]
                val type = a["maneuverType"].str
                val meters = (a["length"].num ?: 0.0) * 1000
                while (cursor < line.lastIndex && along[cursor + 1] <= done) cursor++
                val at = line[cursor]
                done += meters
                // Its first direction only says where it starts; the next one says which way to go.
                if (type == "esriDMTDepart" && meters == 0.0 && i < features.lastIndex) return@mapIndexedNotNull null
                val text = a["text"].str.orEmpty()
                ROAD.find(text)?.groupValues?.get(1)?.trim()?.let { roads[it] = (roads[it] ?: 0.0) + meters }
                Step(
                    instruction = text,
                    maneuver = if (i == 1 && features.first()["attributes"]["maneuverType"].str == "esriDMTDepart") Maneuver("depart") else maneuver(type),
                    distanceM = meters,
                    durationS = (a["time"].num ?: 0.0) * 60,
                    at = at,
                    bearingAfter = line.getOrNull(cursor + 1)?.let { Geodesy.bearing(at, it) },
                )
            }
            return listOf(
                Route(
                    mode = mode,
                    router = Router.Esri,
                    distanceM = (attributes["Total_Kilometers"].num ?: 0.0) * 1000,
                    durationS = minutes * 60,
                    summary = HereRouting.longest(roads),
                    geometry = line,
                    steps = steps,
                    hasFerry = features.any { it["attributes"]["maneuverType"].str == "esriDMTFerry" },
                ),
            )
        }

        /** The road a direction leads onto: « … sur Rue de la Gare », « … onto Main Street ». */
        private val ROAD = Regex("""(?:\bsur|\bonto|\bon) ((?:[^ ,]+ ?){1,6}?)(?:$|,| pour | to | toward| vers )""")

        /** Esri's maneuvers in Mapbox's words. */
        private fun maneuver(type: String?): Maneuver = when (type) {
            "esriDMTDepart" -> Maneuver("depart")
            "esriDMTStop" -> Maneuver("arrive")
            "esriDMTTurnLeft", "esriDMTTurnLeftLeft", "esriDMTTurnLeftRight" -> Maneuver("turn", "left")
            "esriDMTTurnRight", "esriDMTTurnRightRight", "esriDMTTurnRightLeft" -> Maneuver("turn", "right")
            "esriDMTBearLeft" -> Maneuver("turn", "slight left")
            "esriDMTBearRight" -> Maneuver("turn", "slight right")
            "esriDMTSharpLeft" -> Maneuver("turn", "sharp left")
            "esriDMTSharpRight" -> Maneuver("turn", "sharp right")
            "esriDMTUTurn" -> Maneuver("turn", "uturn")
            "esriDMTForkLeft" -> Maneuver("fork", "slight left")
            "esriDMTForkRight" -> Maneuver("fork", "slight right")
            "esriDMTForkCenter" -> Maneuver("fork", "straight")
            "esriDMTRoundabout" -> Maneuver("roundabout", "straight")
            "esriDMTHighwayMerge" -> Maneuver("merge", "slight left")
            "esriDMTHighwayExit", "esriDMTRampRight" -> Maneuver("off ramp", "slight right")
            "esriDMTRampLeft" -> Maneuver("off ramp", "slight left")
            else -> Maneuver("continue", "straight")
        }
    }
}

/** Valhalla, on OpenStreetMap data and without a key: the last resort, on a community server asked sparingly. */
class ValhallaRouting(private val http: Http, private val quota: Quota) {
    private val pace = Pace(2_000)

    suspend fun routes(request: RouteRequest): List<Route> {
        val costing = when (request.mode) {
            TravelMode.Drive -> "auto"
            TravelMode.Walk -> "pedestrian"
            TravelMode.Cycle -> "bicycle"
            TravelMode.Transit -> throw ServiceException(Failure.BadRequest, NAME)
        }
        val body = buildJsonObject {
            putJsonArray("locations") {
                request.stops.forEach { p -> addJsonObject { put("lat", p.lat); put("lon", p.lon) } }
            }
            put("costing", costing)
            // Quiet: as far from the roads as Valhalla goes, a little away from the hills and from bad surfaces.
            if (request.mode == TravelMode.Cycle && request.quiet) putJsonObject("costing_options") {
                putJsonObject("bicycle") {
                    put("bicycle_type", "Hybrid")
                    put("use_roads", 0.05)
                    put("use_living_streets", 0.9)
                    put("use_hills", 0.4)
                    put("avoid_bad_surfaces", 0.4)
                }
            }
            if (request.mode == TravelMode.Drive && request.avoid.isNotEmpty()) putJsonObject("costing_options") {
                putJsonObject("auto") {
                    if (Avoid.Tolls in request.avoid) put("use_tolls", 0)
                    if (Avoid.Motorways in request.avoid) put("use_highways", 0)
                    if (Avoid.Ferries in request.avoid) put("use_ferry", 0)
                }
            }
            put("units", if (request.imperial) "miles" else "kilometers")
            put("language", request.language)
            if (request.alternatives && !request.quiet && request.stops.size == 2) put("alternates", 2)
        }
        pace.wait()
        quota.spend(Product.Valhalla)
        val answer = try {
            http.json(NAME, Http.post("https://valhalla1.openstreetmap.de/route", body, headers = mapOf("X-Client-Id" to "beyondmaps")))
        } catch (e: ServiceException) {
            // No road near a point, or no way between them, comes as a refused request.
            throw if (e.failure == Failure.BadRequest) ServiceException(Failure.NotFound, NAME, e.message) else e
        }
        return parse(answer, request.mode).map { it.copy(quiet = request.quiet) }
    }

    companion object {
        const val NAME = "Valhalla"

        internal fun parse(answer: JsonElement, mode: TravelMode): List<Route> =
            (listOf(answer["trip"]) + answer["alternates"].list.map { it["trip"] }).mapNotNull { route(it, mode) }
                .ifEmpty { throw ServiceException(Failure.BadAnswer, NAME) }

        private fun route(trip: JsonElement?, mode: TravelMode): Route? {
            val unit = if (trip["units"].str == "miles") 1_609.344 else 1_000.0
            val line = ArrayList<LatLon>()
            val steps = ArrayList<Step>()
            val roads = LinkedHashMap<String, Double>()
            for (leg in trip["legs"].list) {
                val own = Polyline.decode(leg["shape"].str ?: return null, 6)
                if (own.isEmpty()) return null
                for (m in leg["maneuvers"].list) {
                    val length = (m["length"].num ?: 0.0) * unit
                    val road = m["street_names"][0].str
                    if (road != null) roads[road] = (roads[road] ?: 0.0) + length
                    steps += Step(
                        instruction = m["instruction"].str.orEmpty(),
                        maneuver = maneuver(m["type"].int ?: 0, m["roundabout_exit_count"].int),
                        distanceM = length,
                        durationS = m["time"].num ?: 0.0,
                        at = own[(m["begin_shape_index"].int ?: 0).coerceIn(own.indices)],
                        road = road,
                        sign = m["sign"]["exit_toward_elements"].list.mapNotNull { it["text"].str }.take(2).joinToString(", ").ifEmpty { null },
                        bearingAfter = m["bearing_after"].num,
                        travel = if (m["type"].int in setOf(28, 29)) "ferry" else null,
                    )
                }
                line += if (line.isNotEmpty() && line.last() == own.first()) own.drop(1) else own
            }
            if (line.size < 2 || steps.isEmpty()) return null
            return Route(
                mode = mode,
                router = Router.Valhalla,
                distanceM = (trip["summary"]["length"].num ?: return null) * unit,
                durationS = trip["summary"]["time"].num ?: return null,
                summary = HereRouting.longest(roads),
                geometry = line,
                steps = steps,
                hasToll = trip["summary"]["has_toll"].bool,
                hasFerry = trip["summary"]["has_ferry"].bool,
            )
        }

        private fun maneuver(type: Int, exit: Int?): Maneuver = when (type) {
            1, 2, 3 -> Maneuver("depart")
            4, 5, 6 -> Maneuver("arrive")
            9 -> Maneuver("turn", "slight right")
            10 -> Maneuver("turn", "right")
            11 -> Maneuver("turn", "sharp right")
            12, 13 -> Maneuver("turn", "uturn")
            14 -> Maneuver("turn", "sharp left")
            15 -> Maneuver("turn", "left")
            16 -> Maneuver("turn", "slight left")
            17 -> Maneuver("on ramp", "straight")
            18 -> Maneuver("on ramp", "slight right")
            19 -> Maneuver("on ramp", "slight left")
            20 -> Maneuver("off ramp", "slight right")
            21 -> Maneuver("off ramp", "slight left")
            23 -> Maneuver("fork", "slight right")
            24 -> Maneuver("fork", "slight left")
            25 -> Maneuver("merge", "straight")
            37 -> Maneuver("merge", "slight right")
            38 -> Maneuver("merge", "slight left")
            26 -> Maneuver("roundabout", "straight", exit)
            27 -> Maneuver("exit roundabout", "straight", exit)
            else -> Maneuver("continue", "straight")
        }
    }
}

/** When a route leaves, for showing a time of arrival. */
fun RouteRequest.departure(now: Instant): Instant = (timing as? Timing.DepartAt)?.at ?: now
