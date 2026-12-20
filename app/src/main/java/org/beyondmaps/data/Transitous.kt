package org.beyondmaps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.beyondmaps.core.Alert
import org.beyondmaps.core.Alerts
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Departure
import org.beyondmaps.core.Fleet
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Maneuver
import org.beyondmaps.core.Moving
import org.beyondmaps.core.Operator
import org.beyondmaps.core.Polyline
import org.beyondmaps.core.Rental
import org.beyondmaps.core.Rentals
import org.beyondmaps.core.Ride
import org.beyondmaps.core.Route
import org.beyondmaps.core.Router
import org.beyondmaps.core.Step
import org.beyondmaps.core.StopVisit
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.calm
import org.beyondmaps.core.folded
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

/** A stop and the lines' vehicles that serve it. */
data class Stop(val name: String, val position: LatLon, val id: String, val modes: List<String>, val importance: Double)

/** The sentences of a public transport trip, in the person's language. */
interface TransitWords {
    fun walkTo(place: String): String
    fun take(line: String, towards: String?, from: String): String
    fun arriveAt(place: String): String
    val start: String
    val destination: String
}

/**
 * Transitous (MOTIS 2): timetables and real-time data of public transport around the world, run by volunteers. Asked
 * only for what the person wants to see, a second apart.
 */
class Transitous(private val http: Http, private val quota: Quota, private val words: () -> TransitWords, private val language: () -> String) {
    private val pace = Pace(1_000)

    private suspend fun get(path: String, query: Map<String, String?>): JsonElement {
        pace.wait()
        quota.spend(Product.Transitous)
        return http.json(NAME, Http.get("https://api.transitous.org/api/$path", query + ("language" to language())))
    }

    suspend fun plan(request: RouteRequest): List<Route> {
        val answer = get("v6/plan", mapOf(
            "fromPlace" to request.origin.latLon(), "toPlace" to request.destination.latLon(), "numItineraries" to "6",
            "time" to when (val t = request.timing) {
                is Timing.DepartAt -> t.at.motis()
                is Timing.ArriveBy -> t.at.motis()
                Timing.Now -> null
            },
            "arriveBy" to if (request.timing is Timing.ArriveBy) "true" else null,
            // Up to 20 minutes on foot at each end: stations are often farther than the default.
            "maxPreTransitTime" to "1200", "maxPostTransitTime" to "1200",
        ))
        return withContext(Dispatchers.Default) { itineraries(answer, words()) }
    }

    /** The next departures around a point, or of a stop and those beside it. */
    suspend fun departures(around: LatLon, radiusM: Int, count: Int): List<Departure> =
        read(get("v6/stoptimes", mapOf("center" to around.latLon(), "radius" to "$radiusM", "n" to "$count")))

    suspend fun departures(stopId: String, count: Int, from: Instant? = null): List<Departure> =
        read(get("v6/stoptimes", mapOf("stopId" to stopId, "radius" to "150", "n" to "$count", "time" to from?.motis())))

    private suspend fun read(answer: JsonElement): List<Departure> = withContext(Dispatchers.Default) { departures(answer) }

    /** The stops in an area, the busiest first; a stop known to several operators once. */
    suspend fun stops(area: Bounds): List<Stop> = stops(get("v1/map/stops", mapOf(
        "min" to String.format(Locale.ROOT, "%.5f,%.5f", area.south, area.west), "max" to String.format(Locale.ROOT, "%.5f,%.5f", area.north, area.east),
    )))

    /** The shared bikes, scooters and cars in an area, from the operators' own feeds. */
    suspend fun rentals(area: Bounds): List<Rental> = rentals(get("v1/rentals", mapOf(
        "min" to String.format(Locale.ROOT, "%.5f,%.5f", area.south, area.west), "max" to String.format(Locale.ROOT, "%.5f,%.5f", area.north, area.east), "withZones" to "false",
    )))

    suspend fun rentals(around: LatLon, radiusM: Int): List<Rental> = rentals(get("v1/rentals", mapOf("point" to around.latLon(), "radius" to "$radiusM", "withZones" to "false")))

    private suspend fun rentals(answer: JsonElement): List<Rental> = withContext(Dispatchers.Default) { Companion.rentals(answer) }

    /** Every stop one can be at within [minutes], leaving now. */
    suspend fun reachable(from: LatLon, minutes: Int): List<Reached> = reached(get("v1/one-to-all", mapOf("one" to from.latLon(), "maxTravelTime" to "$minutes", "time" to Instant.now().motis())))

    /** Every stop of one vehicle's run. */
    suspend fun trip(id: String): Leg? = get("v6/trip", mapOf("tripId" to id)).let { answer -> withContext(Dispatchers.Default) { answer["legs"].list.firstNotNullOfOrNull { leg(it, words(), Messages()) } } }

    /**
     * The vehicles in [area] between [from] and [until], as the bits of their runs between two stops: the map moves them on
     * from these, and asks again only from time to time.
     */
    suspend fun vehicles(area: Bounds, zoom: Double, from: Instant, until: Instant): List<Moving> {
        val answer = get("v6/map/trips", mapOf(
            "zoom" to String.format(Locale.ROOT, "%.1f", zoom), "min" to "${area.south},${area.west}", "max" to "${area.north},${area.east}",
            "startTime" to from.motis(), "endTime" to until.motis(), "precision" to "5",
        ))
        return withContext(Dispatchers.Default) { moving(answer, area) }
    }

    companion object {
        const val NAME = "Transitous"

        /** A moment as MOTIS reads it: to the second. Given millionths of a second, it reads another day altogether. */
        internal fun Instant.motis(): String = truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
        const val SOURCES = "https://transitous.org/sources/"

        /** Reads each message once: the vehicles of a line all carry the same ones. */
        internal class Messages {
            private val read = HashMap<Pair<String?, String?>, Alert?>()

            fun of(vararg from: JsonElement?): List<Alert> = from.flatMap { it["alerts"].list }.mapNotNull { a ->
                val title = a["headerText"].let { (it as? JsonPrimitive)?.contentOrNull }
                val text = a["descriptionText"].let { (it as? JsonPrimitive)?.contentOrNull }
                read.getOrPut(title to text) {
                    val head = Alerts.title(title.orEmpty())
                    // Some pages begin with their own title.
                    val lines = Alerts.plain(text.orEmpty()).lines().dropWhile { it.isBlank() || head.isNotEmpty() && Alerts.title(it) == head }
                    if (head.isEmpty() && lines.isEmpty()) null
                    else Alert(
                        title = head.ifEmpty { lines.first() },
                        text = (if (head.isEmpty()) lines.drop(1) else lines).joinToString("\n"),
                        effect = a["effect"].str, cause = a["cause"].str,
                        periods = a["impactPeriod"].list.ifEmpty { a["communicationPeriod"].list }.map { Alert.Period(instant(it["start"].str), instant(it["end"].str)) },
                        url = a["url"].str?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                    )
                }
            }.distinct()
        }

        internal fun itineraries(answer: JsonElement, words: TransitWords): List<Route> = Messages().let { messages ->
            answer["itineraries"].list.mapNotNull { route(it, words, messages) }.distinctBy { r -> r.legs.filter { !it.isWalk }.map { listOf(it.line, it.departure) } to r.arrival }
        }

        private fun route(i: JsonElement, words: TransitWords, messages: Messages): Route? {
            val legs = i["legs"].list.map { leg(it, words, messages) ?: return null }
            if (legs.isEmpty()) return null
            val line = ArrayList<LatLon>()
            val steps = ArrayList<Step>()
            var distance = 0.0
            for (leg in legs) {
                val length = leg.distanceM ?: Geodesy.length(leg.geometry)
                distance += length
                steps += Step(
                    instruction = if (leg.isWalk) words.walkTo(leg.to.name) else words.take(leg.line.orEmpty(), leg.headsign, leg.from.name),
                    maneuver = Maneuver(if (leg.isWalk) "walk" else "transit", leg.mode.lowercase(Locale.ROOT)),
                    distanceM = length,
                    durationS = leg.seconds,
                    at = leg.from.position,
                    travel = leg.mode.lowercase(Locale.ROOT),
                )
                line += if (line.isNotEmpty() && line.last() == leg.geometry.firstOrNull()) leg.geometry.drop(1) else leg.geometry
            }
            steps += Step(words.arriveAt(legs.last().to.name), Maneuver("arrive"), 0.0, 0.0, legs.last().to.position)
            return Route(
                mode = TravelMode.Transit,
                router = Router.Transitous,
                distanceM = distance,
                durationS = i["duration"].num ?: return null,
                summary = legs.filter { !it.isWalk }.mapNotNull { it.line }.joinToString(" → "),
                geometry = line,
                steps = steps,
                legs = legs,
                departure = legs.first().departure,
                arrival = legs.last().arrival,
            )
        }

        internal fun leg(l: JsonElement, words: TransitWords, messages: Messages = Messages()): Leg? {
            val mode = l["mode"].str ?: return null
            val from = visit(l["from"], false, words) ?: return null
            val to = visit(l["to"], true, words) ?: return null
            val departure = instant(l["startTime"].str) ?: return null
            val arrival = instant(l["endTime"].str) ?: return null
            val stops = l["intermediateStops"].list.mapNotNull { visit(it, false, words) }
            return Leg(
                mode = mode,
                line = line(l),
                headsign = l["headsign"].str?.calm(),
                agency = l["agencyName"].str,
                from = from,
                to = to,
                departure = departure,
                arrival = arrival,
                scheduledDeparture = instant(l["scheduledStartTime"].str),
                realtime = l["realTime"].bool,
                cancelled = l["cancelled"].bool,
                stops = stops,
                distanceM = l["distance"].num,
                color = color(l["routeColor"].str),
                textColor = color(l["routeTextColor"].str),
                geometry = l["legGeometry"].let { g -> g["points"].str?.let { Polyline.decode(it, g["precision"].int ?: 6) } }?.takeIf { it.size > 1 } ?: listOf(from.position, to.position),
                tripId = l["tripId"].str,
                told = Alerts.sort(messages.of(l, l["from"], l["to"]), Alerts.Ride(listOf(from.name, to.name) + stops.map { it.name }, l["headsign"].str, departure, arrival)),
            )
        }

        private fun visit(p: JsonElement?, arriving: Boolean, words: TransitWords): StopVisit? {
            val (time, scheduled) = if (arriving) "arrival" to "scheduledArrival" else "departure" to "scheduledDeparture"
            return StopVisit(
                name = when (val name = p["name"].str) {
                    null, "START" -> words.start
                    "END" -> words.destination
                    else -> name
                },
                position = LatLon.of(p["lat"].num, p["lon"].num) ?: return null,
                stopId = p["parentId"].str ?: p["stopId"].str,
                time = instant(p[time].str ?: p["arrival"].str),
                scheduled = instant(p[scheduled].str ?: p["scheduledArrival"].str),
                platform = p["track"].str ?: p["scheduledTrack"].str,
            )
        }

        /** The bits of runs of [answer] whose way passes in [area]: those of coaches from far away go by it without stopping. */
        internal fun moving(answer: JsonElement, area: Bounds): List<Moving> {
            val dy = (area.north - area.south) * 0.1
            val dx = (area.east - area.west) * 0.1
            val wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
            return answer.list.mapNotNull { s ->
                val trip = s["trips"][0]
                val id = trip["tripId"].str ?: return@mapNotNull null
                val path = s["polyline"].str?.let { runCatching { Polyline.decode(it, 5) }.getOrNull() }.orEmpty()
                if (path.isEmpty() || path.none { it in wide }) return@mapNotNull null
                val departure = instant(s["departure"].str) ?: return@mapNotNull null
                val arrival = instant(s["arrival"].str) ?: return@mapNotNull null
                fun stop(p: JsonElement?, time: Instant, scheduled: Instant?) = StopVisit(
                    name = p["name"].str ?: "", position = LatLon.of(p["lat"].num, p["lon"].num) ?: path.first(), stopId = p["parentId"].str ?: p["stopId"].str,
                    time = time, scheduled = scheduled,
                )
                Moving(
                    tripId = id,
                    line = trip["displayName"].str ?: trip["routeShortName"].str,
                    mode = s["mode"].str ?: "BUS",
                    color = color(s["routeColor"].str),
                    textColor = color(s["routeTextColor"].str),
                    from = stop(s["from"], departure, instant(s["scheduledDeparture"].str)),
                    to = stop(s["to"], arrival, instant(s["scheduledArrival"].str)),
                    departure = departure,
                    arrival = arrival,
                    realtime = s["realTime"].bool,
                    path = path,
                )
            }
        }

        private fun line(e: JsonElement): String? = e["routeShortName"].str ?: e["displayName"].str ?: e["routeLongName"].str

        /** `d5007f` as an opaque color; black and white, which feeds use for "none", are kept as given. */
        internal fun color(hex: String?): Int? = hex?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }

        internal fun departures(answer: JsonElement): List<Departure> {
            val messages = Messages()
            val all = answer["stopTimes"].list.mapNotNull { s ->
                val place = s["place"]
                Departure(
                    stop = StopVisit(
                        name = place["name"].str ?: return@mapNotNull null,
                        position = LatLon.of(place["lat"].num, place["lon"].num) ?: return@mapNotNull null,
                        stopId = place["parentId"].str ?: place["stopId"].str,
                        time = null, scheduled = null,
                        platform = place["track"].str ?: place["scheduledTrack"].str,
                    ),
                    mode = s["mode"].str ?: return@mapNotNull null,
                    line = line(s),
                    headsign = s["headsign"].str?.calm(),
                    // The last stop of a run has no departure.
                    time = instant(place["departure"].str) ?: return@mapNotNull null,
                    scheduled = instant(place["scheduledDeparture"].str),
                    realtime = s["realTime"].bool,
                    cancelled = s["cancelled"].bool || s["tripCancelled"].bool || place["cancelled"].bool,
                    color = color(s["routeColor"].str),
                    textColor = color(s["routeTextColor"].str),
                    agency = s["agencyName"].str,
                    tripId = s["tripId"].str,
                    alerts = messages.of(s, place),
                )
            }
            // A network published by its operator and by its region comes twice: the one with real times is kept.
            val kept = ArrayList<Departure>()
            for (d in all.sortedByDescending { it.realtime }) {
                val twin = kept.any { k ->
                    k.line == d.line && k.mode == d.mode && k.stop.name.folded() == d.stop.name.folded() && k.tripId != d.tripId &&
                        abs((k.scheduled ?: k.time).epochSecond - (d.scheduled ?: d.time).epochSecond) < 60 && sameWay(k.headsign, d.headsign)
                }
                if (!twin) kept += d
            }
            return kept.sortedBy { it.time }
        }

        private fun sameWay(a: String?, b: String?): Boolean {
            if (a == null || b == null) return true
            val x = a.folded().split(' ').toSet()
            val y = b.folded().split(' ').toSet()
            return x.any { it.length > 2 && it in y }
        }

        /**
         * Stations and vehicles. An operator that tells its vehicles one by one is read from them: its stations are where
         * some of them stand, and the counts of its other spots are not to be trusted (Dott gives each of its parking spots
         * a few). One that only counts, as the bikes of a city do, is read from its stations, empty ones included.
         */
        internal fun rentals(answer: JsonElement): List<Rental> {
            val groups = answer["providerGroups"].list.mapNotNull { g -> g["id"].str?.let { it to g["name"].str } }.toMap()
            val operators = HashMap<String, Operator>()
            val types = HashMap<Pair<String, String>, Pair<Ride, Boolean>>()
            for (p in answer["providers"].list) {
                val id = p["id"].str ?: continue
                val group = p["groupId"].str
                operators[id] = Operator(group ?: id, group?.let { groups[it] } ?: p["name"].str ?: id, listOf(p["url"].str, p["purchaseUrl"].str).firstOrNull { it != null && it.startsWith("https://") })
                for (t in p["vehicleTypes"].list) types[id to (t["id"].str ?: continue)] = ride(t["formFactor"].str) to electric(t["propulsionType"].str)
            }
            val vehicles = answer["vehicles"].list.filter { !it["isReserved"].bool && !it["isDisabled"].bool && it["providerId"].str in operators }
            val counted = vehicles.mapNotNull { it["providerId"].str }.toSet()
            val stations = answer["stations"].list.mapNotNull { s -> s["providerId"].str?.let { p -> s["id"].str?.let { (p to it) to s } } }.toMap()
            val at = HashMap<Pair<String, String>, MutableList<JsonElement>>()
            val free = ArrayList<JsonElement>()
            for (v in vehicles) {
                val key = v["providerId"].str!! to v["stationId"].str.orEmpty()
                if (key in stations) at.getOrPut(key) { ArrayList() } += v else free += v
            }
            val out = ArrayList<Rental>()
            for ((key, s) in stations) {
                val operator = operators[key.first] ?: continue
                val position = LatLon.of(s["lat"].num, s["lon"].num) ?: continue
                val shape = ride(s["formFactors"].list.firstOrNull().str)
                val fleet = if (key.first in counted) fleet(at[key].orEmpty().map { ride(it["formFactor"].str) to electric(it["propulsionType"].str) })
                else (s["vehicleTypesAvailable"] as? JsonObject).orEmpty().mapNotNull { (type, n) -> (types[key.first to type] ?: (shape to false)).let { (r, e) -> n.int?.takeIf { it > 0 }?.let { Fleet(r, e, it) } } }
                    .groupBy { it.ride to it.electric }.map { (k, l) -> Fleet(k.first, k.second, l.sumOf { it.count }) }
                    .ifEmpty { s["numVehiclesAvailable"].int?.takeIf { it > 0 }?.let { listOf(Fleet(shape, false, it)) }.orEmpty() }
                val docked = key.first !in counted
                if (fleet.isEmpty() && !docked) continue
                out += Rental(
                    id = "${key.first}/${key.second}", operator = operator, at = position, station = Rentals.name(s["name"].str), address = s["address"].str,
                    fleet = fleet.sortedByDescending { it.count }, ride = fleet.maxByOrNull { it.count }?.ride ?: shape,
                    docks = s["numDocksAvailable"].int ?: (s["vehicleDocksAvailable"] as? JsonObject)?.values?.mapNotNull { it.int }?.takeIf { it.isNotEmpty() }?.sum(),
                    docked = docked, open = s["isRenting"].bool, link = link(s) ?: operator.url,
                )
            }
            // Vehicles in the street: those of one operator a few metres apart are one spot, as they are one walk.
            val spots = ArrayList<Pair<Rental, MutableList<Pair<Ride, Boolean>>>>()
            for (v in free) {
                val operator = operators[v["providerId"].str] ?: continue
                val position = LatLon.of(v["lat"].num, v["lon"].num) ?: continue
                val sort = ride(v["formFactor"].str) to electric(v["propulsionType"].str)
                val near = spots.firstOrNull { (r, _) -> r.operator.id == operator.id && Geodesy.quick(r.at, position) < 25 }
                if (near != null) near.second += sort
                else spots += Rental(
                    id = "${v["providerId"].str}/v/${v["id"].str}", operator = operator, at = position, station = null, address = null, fleet = emptyList(), ride = sort.first,
                    docks = null, docked = false, open = true, link = link(v) ?: operator.url,
                ) to mutableListOf(sort)
            }
            return out + spots.map { (r, sorts) -> fleet(sorts).let { f -> r.copy(fleet = f, ride = f.first().ride) } }
        }

        private fun fleet(sorts: List<Pair<Ride, Boolean>>): List<Fleet> = sorts.groupingBy { it }.eachCount().map { (k, n) -> Fleet(k.first, k.second, n) }.sortedByDescending { it.count }

        private fun ride(formFactor: String?): Ride = when (formFactor) {
            "BICYCLE" -> Ride.Bike
            "CARGO_BICYCLE" -> Ride.CargoBike
            "SCOOTER_STANDING" -> Ride.Scooter
            "SCOOTER_SEATED", "MOPED" -> Ride.Moped
            "CAR" -> Ride.Car
            else -> Ride.Other
        }

        private fun electric(propulsion: String?) = propulsion == "ELECTRIC" || propulsion == "ELECTRIC_ASSIST"

        /** The operator's link to a station or a vehicle: its app opens on it. */
        private fun link(e: JsonElement): String? = listOf(e["rentalUriAndroid"].str, e["rentalUriWeb"].str).firstOrNull { u -> u != null && Regex("^[a-z][a-z0-9+.-]*:").containsMatchIn(u) && !u.startsWith("file:") && !u.startsWith("content:") && !u.startsWith("intent:") }

        internal fun reached(answer: JsonElement): List<Reached> = answer["all"].list.mapNotNull { r ->
            val place = r["place"]
            Reached(
                name = place["name"].str?.calm() ?: return@mapNotNull null,
                at = LatLon.of(place["lat"].num, place["lon"].num) ?: return@mapNotNull null,
                minutes = r["duration"].int ?: return@mapNotNull null,
                modes = place["modes"].list.mapNotNull { it.str },
                importance = place["importance"].num ?: 0.0,
            )
        }

        internal fun stops(answer: JsonElement): List<Stop> {
            val all = answer.list.mapNotNull { s ->
                Stop(
                    name = s["name"].str ?: return@mapNotNull null,
                    position = LatLon.of(s["lat"].num, s["lon"].num) ?: return@mapNotNull null,
                    id = s["parentId"].str ?: s["stopId"].str ?: return@mapNotNull null,
                    modes = s["modes"].list.mapNotNull { it.str },
                    importance = s["importance"].num ?: 0.0,
                )
            }
            val kept = ArrayList<Stop>()
            for (s in all.sortedByDescending { it.importance }) {
                val i = kept.indexOfFirst { it.name.folded() == s.name.folded() && Geodesy.quick(it.position, s.position) < 250 }
                if (i < 0) kept += s else kept[i] = kept[i].copy(modes = (kept[i].modes + s.modes).distinct())
            }
            return kept
        }
    }
}
