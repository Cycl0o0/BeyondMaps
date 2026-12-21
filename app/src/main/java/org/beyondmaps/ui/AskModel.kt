package org.beyondmaps.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.beyondmaps.R
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Emissions
import org.beyondmaps.core.Format
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Grids
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.OpenStatus
import org.beyondmaps.core.OpeningHours
import org.beyondmaps.core.Place
import org.beyondmaps.core.Reference
import org.beyondmaps.core.Rentals
import org.beyondmaps.core.Route
import org.beyondmaps.core.Sun
import org.beyondmaps.core.Travel
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.folded
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Grok
import org.beyondmaps.data.Http
import org.beyondmaps.data.Role
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Timing
import org.beyondmaps.data.failure
import org.beyondmaps.history.Trip
import org.beyondmaps.history.Visit
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

// Topo, the assistant: Grok writes, the app answers it with its own services, and shows what it found as it always
// does. What is sent to xAI is the conversation and what the tools found for it; the history only with leave.

/** Rounds of tools before an answer must come. */
private const val ROUNDS = 6

/** What the assistant may ask the app. [private]: it reads the history, which the person allows each conversation. */
private class Tool(val name: String, val description: String, val parameters: JsonObject, val private: Boolean = false)

private fun json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Map<*, *> -> JsonObject(value.entries.filter { it.value != null }.associate { it.key.toString() to json(it.value) })
    is Iterable<*> -> JsonArray(value.map { json(it) })
    else -> JsonPrimitive(value.toString())
}

private fun o(vararg pairs: Pair<String, Any?>): JsonElement = json(mapOf(*pairs))

private fun text(description: String, enum: List<String>? = null) = json(mapOf("type" to "string", "description" to description, "enum" to enum)) as JsonObject
private fun number(description: String) = json(mapOf("type" to "integer", "description" to description)) as JsonObject
private fun yes(description: String) = json(mapOf("type" to "boolean", "description" to description)) as JsonObject
private fun schema(vararg properties: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    json(mapOf("type" to "object", "properties" to mapOf(*properties), "required" to required)) as JsonObject

private const val PLACE = "A place: \"here\" (where the person is), \"map\" (the middle of what the map shows), \"home\", \"work\", the name of a saved place, a name or an address, \"lat,lon\", or \"#n\" for the n-th place of the last search."

private val TOOLS = listOf(
    Tool("map_context", "What the person is looking at: the middle and scale of the map, its view and provider, and the place, route, stop or vehicle open in the app. Call it when they say \"this\", \"here on the map\", \"ce lieu\", \"cet itinéraire\". It gives coordinates, not what is there: for that, call what_is_here or address with \"map\".", schema()),
    Tool("where_am_i", "Where the person is: position, accuracy, speed, heading, altitude, and the address as each map service (HERE, TomTom, Mapbox, Esri) gives it.", schema()),
    Tool("address", "The address of a point as each map service (HERE, TomTom, Mapbox, Esri) gives it, and whether they agree.", schema("place" to text(PLACE), required = listOf("place"))),
    Tool("what_is_here", "What is at and around a point in the map data of Mapbox, HERE, TomTom and Esri: points of interest, roads, buildings, water, nature, with distances; the elevation by each service; coordinates in DMS, UTM, Lambert-93 and Plus Code; sunrise and sunset.", schema("place" to text(PLACE), required = listOf("place"))),
    Tool("search_places", "Search places (businesses, landmarks, addresses) in HERE, TomTom, Mapbox and Esri at once. Results are shown on the map and as rows; later tools can name them #1, #2…", schema("query" to text("What to look for: a name, a kind of place or an address."), "near" to text("$PLACE Default: here, or the map."), "open_now" to yes("Only places open now."), required = listOf("query"))),
    Tool("place_details", "Everything the services know of one place: address, opening hours and whether it is open, phone, website, rating, price, and which services know it.", schema("place" to text(PLACE), required = listOf("place"))),
    Tool("directions", "Routes between two places from every service (Mapbox, HERE, TomTom, Esri, Valhalla; Transitous and HERE by public transport), the same way once with the time each service gives it: by car with traffic and tolls; by public transport with lines, departures, delays and disruptions; on foot; by bike. Each with duration, distance, arrival and CO2e (ADEME). Finding on the map.", schema("to" to text(PLACE), "from" to text("$PLACE Default: here."), "mode" to text("How to go.", listOf("drive", "transit", "walk", "cycle")), "leave_at" to text("Leave at this local time, as 2026-12-18T08:30."), "arrive_by" to text("Arrive before this local time, as 2026-12-18T08:30."), required = listOf("to", "mode"))),
    Tool("departures", "The next departures of public transport at a stop or around a place, by line, with real-time delays and the network's disruption messages (Transitous).", schema("at" to text("A stop's name, or $PLACE"), required = listOf("at"))),
    Tool("shared_vehicles", "Shared bikes, scooters, mopeds and cars, at stations and in the street, within 500 m of a place (the operators' feeds through Transitous). Finding on the map.", schema("near" to text("$PLACE Default: here."))),
    Tool("traffic", "Traffic incidents (accidents, roadworks, closures, jams) within about 5 km of a place (TomTom).", schema("near" to text("$PLACE Default: here."))),
    Tool("reach", "How far one gets from a place in a number of minutes, by car, on foot, by bike or by public transport; shown on the map.", schema("from" to text("$PLACE Default: here."), "minutes" to number("From 5 to 60."), "mode" to text("How to go.", listOf("drive", "transit", "walk", "cycle")), required = listOf("minutes", "mode"))),
    Tool("saved_places", "The person's saved places: home, work, favourites, and where the car is parked.", schema()),
    Tool("history_day", "What the person did on a day, from their location history: places with times, trips with mode, distance and line. Needs their permission.", schema("date" to text("The day, as 2026-12-18."), required = listOf("date")), private = true),
    Tool("year_summary", "The person's year from their location history: distances and hours by way of going, places, towns, lines, records, habits. Needs their permission.", schema("year" to number("The year.")), private = true),
    Tool("weather", "Shows the person the weather of a place, from AccuWeather, in the app: what it is like now, with a row that opens the next hours and days. You are not told its figures: AccuWeather's terms keep them from AI models. Call it for any question about the weather, rain, wind, temperature or what to wear.", schema("place" to text("$PLACE Default: here."))),
    Tool("show_on_map", "Move the map to a place.", schema("place" to text(PLACE), "zoom" to number("From 3 (a country) to 18 (a building). Default 16.")), private = false),
)

/**
 * All the assistant learns of a weather it asked for: that the person sees it. It takes the name the app had for the
 * place and nothing of AccuWeather's, whose terms keep its data, and what is drawn from it, from any AI model.
 */
internal fun skyShown(asked: String?): JsonElement = o(
    "shown" to true, "place" to (asked ?: "the point asked for"),
    "note" to "The weather of this place is on the person's screen, with a row that opens the hours and days to come. Its figures were not given to you: do not state or guess them.",
)

internal val SCHEMAS = JsonArray(TOOLS.map { o("type" to "function", "name" to it.name, "description" to it.description, "parameters" to it.parameters) })

/** Who the assistant is, the moment, and how to answer. */
private fun AppModel.instructions(): String {
    val now = ZonedDateTime.now()
    val s = settings.value
    val saved = graph.saved.items.value.joinToString { "${it.name} (${it.role.name.lowercase(Locale.ROOT)})" }.ifEmpty { "none" }
    return """
        You are Topo, the assistant inside BeyondMaps, the personal map app of its owner, on their Android phone. Speak to them as "you"; their pronouns are they/them.
        Now: ${now.format(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm", Locale.ENGLISH))}, time zone ${now.zone}. The app speaks ${if (graph.language() == "fr") "French" else "English"}; units are ${if (s.units == org.beyondmaps.core.Units.Imperial) "imperial" else "metric"}. Saved places: $saved.
        Answer in the language of the person's last message, whatever the language of the app or of what the tools return, in one to four short sentences or a short list. When they write in French, say tu. Plain text: no emoji, no headings, no tables.
        Use the tools for every fact about places, addresses, positions, routes, public transport, traffic, shared vehicles, the map and the person's history: never invent a name, an address, a time, a line or a distance, and never describe a place from its coordinates alone. The map services are HERE, TomTom, Mapbox and Esri; public transport and shared vehicles come from Transitous, walks and rides by bike from Valhalla. When services disagree, say so and name them.
        What the tools find is shown on the map and as rows under your answer: do not repeat long lists. Pick, compare, and give what matters: minutes, distances, when to leave, CO2e.
        In tool arguments, places are "here" (where the person is), "map" (the middle of what the map shows), "home", "work", a saved place's name, a name or an address, "lat,lon", or "#n" for the n-th place of the last search.
        The history tools ask the person for their permission themselves, with buttons, once a conversation: call them as soon as the history is needed, and never ask for permission in words. If a tool says it was refused, say you cannot see the history.
        The weather is AccuWeather's, and its terms forbid giving it to an AI model: the weather tool shows it to the person and tells you nothing of it. After calling it, say that the weather is on their screen and that the row opens the hours and days to come; never state, guess or recall a temperature, a sky or a forecast.
        ${if (yearInSeason(now.toLocalDate())) "The app tells the person's year as \"Maps'Wrapped\": the year_summary tool reads it, and a row under your answer opens it." else "\"Maps'Wrapped\", the story of the person's year, is in the app from 6 November to 6 January only: asked for it at another time, say when it comes back. The year_summary tool gives a year's figures at any time."}
        If a tool fails, say which service did not answer. When a tool fails or finds nothing, say so: never give a time, a distance or a place that no tool returned.
    """.trimIndent()
}

// ----- Asking -----

fun AppModel.openAsk(question: String? = null) {
    if (guidance.value != null) return
    val p = AskPanel()
    if (panel is SearchPanel) replace(p) else push(p)
    if (!question.isNullOrBlank()) ask(p, question)
}

/** A new conversation: what was said goes, the map is left as it is. */
fun AppModel.restart(p: AskPanel) {
    p.job?.cancel()
    p.said.clear()
    p.input.clear()
    p.history = null
    p.places = emptyList()
    p.routes = emptyList()
    p.rentals = emptyList()
    p.reach = null
    p.busy = false
}

/** After a failure: the same conversation, asked again. */
fun AppModel.retry(p: AskPanel) {
    if (p.busy) return
    p.said.removeAll { it is Said.Problem }
    p.job = viewModelScope.launch { converse(p) }
}

fun AppModel.stop(p: AskPanel) {
    p.job?.cancel()
    // What was being used will not answer any more.
    for (s in p.said) if (s is Said.Use && !s.done) s.done = true
    p.busy = false
}

fun AppModel.ask(p: AskPanel, text: String) {
    val question = text.trim()
    if (question.isEmpty() || p.busy) return
    p.text = ""
    p.said += Said.Question(question)
    p.input += o("role" to "user", "content" to question)
    // The map shows what is found; the answer is a gesture away.
    card.settle(Detent.Half)
    p.job = viewModelScope.launch { converse(p) }
}

private suspend fun AppModel.converse(p: AskPanel) {
    p.busy = true
    try {
        for (round in 1..ROUNDS) {
            val answer = Said.Answer()
            val calls = ArrayList<Grok.Event.Call>()
            graph.grok.respond(JsonArray(listOf(o("role" to "system", "content" to instructions())) + kept(p.input, if (graph.doors == null) QUESTIONS else QUESTIONS_THROUGH)), SCHEMAS).collect { e ->
                when (e) {
                    is Grok.Event.Text -> {
                        if (answer.text.isEmpty()) p.said += answer
                        answer.text += e.delta
                    }
                    is Grok.Event.Call -> calls += e
                    is Grok.Event.Done -> Unit
                }
            }
            if (answer.text.isNotBlank()) p.input += o("role" to "assistant", "content" to answer.text)
            if (calls.isEmpty() || round == ROUNDS) break
            // A search numbers the places that the other calls of the round may name: it goes first.
            val outputs = HashMap<String, JsonElement>()
            for (batch in calls.partition { it.name == "search_places" }.toList()) {
                for ((id, out) in coroutineScope { batch.map { c -> async { c.callId to use(p, c) } }.awaitAll() }) outputs[id] = out
            }
            // The calls go in with what came of them: a call without its answer would be refused next time.
            for (c in calls) p.input += o("type" to "function_call", "call_id" to c.callId, "name" to c.name, "arguments" to c.arguments)
            for (c in calls) p.input += o("type" to "function_call_output", "call_id" to c.callId, "output" to (outputs[c.callId] ?: JsonNull).toString().take(OUTPUT_MAX))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        p.said += Said.Problem(e.failure)
    } finally {
        p.busy = false
    }
}

/** The conversation sent: the last [most] questions and what followed them. */
internal fun kept(input: List<JsonElement>, most: Int): List<JsonElement> {
    val questions = input.indices.filter { (input[it] as? JsonObject)?.get("role")?.let { r -> (r as? JsonPrimitive)?.contentOrNull } == "user" }
    return if (questions.size <= most) input else input.drop(questions[questions.size - most])
}

private const val QUESTIONS = 10

/** Through a site that asks in the app's place, which takes no long letters: 160 kB at most. */
private const val QUESTIONS_THROUGH = 4

private const val OUTPUT_MAX = 6_000

private val leaves = Mutex()

/** The person's leave to read the history, asked once a conversation. */
private suspend fun AppModel.leave(p: AskPanel, label: String): Boolean = leaves.withLock {
    p.history ?: run {
        val asked = Said.Leave(label, CompletableDeferred())
        p.said += asked
        val given = asked.answer.await()
        asked.given = given
        p.history = given
        given
    }
}

fun AppModel.answer(l: Said.Leave, given: Boolean) {
    l.given = given
    l.answer.complete(given)
}

/** Uses a tool, shows it, and tells the assistant what came of it. */
private suspend fun AppModel.use(p: AskPanel, c: Grok.Event.Call): JsonElement {
    val args = runCatching { Http.JSON.parseToJsonElement(c.arguments).jsonObject }.getOrElse { JsonObject(emptyMap()) }
    val tool = TOOLS.firstOrNull { it.name == c.name } ?: return o("error" to "There is no tool called ${c.name}.")
    val label = label(c.name, args, p)
    // The history is asked for before it is read.
    val allowed = !tool.private || leave(p, label)
    val use = Said.Use(c.name, label.replaceFirstChar { it.uppercase(graph.locale) }, args.entries.joinToString(" · ") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.contentOrNull ?: v}" })
    p.said += use
    if (!allowed) {
        use.told = graph.context.getString(R.string.ask_refused)
        use.done = true
        return o("error" to "The person did not allow reading their history.")
    }
    return try {
        run(p, c.name, args, use).also { use.done = true }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        use.failure = e.failure
        use.done = true
        // Not even AccuWeather's refusal is given to the model: its terms keep what it answers from AI models.
        val told = if (c.name == "weather") null else (e as? ServiceException)?.message
        o("error" to (told ?: "BeyondMaps: ${graph.words.failure(e.failure)}"))
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.roundToInt() }
private fun JsonObject.yes(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

/** What the person reads while a tool is used: « café » près de toi, À vélo vers la gare. */
private fun AppModel.label(name: String, a: JsonObject, p: AskPanel): String {
    val c = graph.context
    fun spot(key: String) = a.str(key)?.let { word(it, p) } ?: c.getString(R.string.ask_you)
    return when (name) {
        "map_context" -> c.getString(R.string.ask_use_map)
        "where_am_i" -> c.getString(R.string.ask_use_here)
        "address" -> c.getString(R.string.ask_use_address, spot("place"))
        "what_is_here" -> c.getString(R.string.ask_use_around, spot("place"))
        "search_places" -> c.getString(R.string.ask_use_search, a.str("query").orEmpty(), spot("near"))
        "place_details" -> c.getString(R.string.ask_use_details, spot("place"))
        "directions" -> c.getString(
            when (a.str("mode")) {
                "transit" -> R.string.ask_use_transit
                "walk" -> R.string.ask_use_walk
                "cycle" -> R.string.ask_use_cycle
                else -> R.string.ask_use_drive
            },
            spot("to"),
        )
        "departures" -> c.getString(R.string.ask_use_departures, spot("at"))
        "shared_vehicles" -> c.getString(R.string.ask_use_rentals, spot("near"))
        "traffic" -> c.getString(R.string.ask_use_traffic, spot("near"))
        "reach" -> c.getString(R.string.ask_use_reach, a.int("minutes") ?: 15, spot("from"))
        "saved_places" -> c.getString(R.string.ask_use_saved)
        "history_day" -> c.getString(R.string.ask_use_day, a.str("date")?.let { runCatching { dayOf(LocalDate.parse(it), graph.locale) }.getOrNull() ?: it }.orEmpty())
        "year_summary" -> c.getString(if (yearInSeason()) R.string.ask_use_year else R.string.ask_use_year_plain, a.int("year") ?: LocalDate.now().year)
        "show_on_map" -> c.getString(R.string.ask_use_show, spot("place"))
        "weather" -> c.getString(R.string.ask_use_weather, spot("place"))
        else -> name
    }
}

/** A place as the person would say it: `toi`, `la maison`, `#2`… or as written. */
private fun AppModel.word(text: String, p: AskPanel): String = when (val r = Reference.of(text)) {
    Reference.Here -> graph.context.getString(R.string.ask_you)
    Reference.Shown -> graph.context.getString(R.string.ask_the_map)
    Reference.Home -> graph.context.getString(R.string.home)
    Reference.Work -> graph.context.getString(R.string.work)
    is Reference.Result -> p.places.getOrNull(r.index - 1)?.best?.name ?: text
    else -> text.take(40)
}

// ----- Places named in a question -----

private class Spot(val name: String?, val at: LatLon, val found: Found? = null)

private fun missing(what: String): Nothing = throw ServiceException(Failure.NotFound, "BeyondMaps", what)

/** The place a tool's argument names, found as the app would find it. */
private suspend fun AppModel.locate(text: String?, p: AskPanel, otherwise: Reference = Reference.Here): Spot {
    val saved = graph.saved.items.value
    return when (val r = if (text.isNullOrBlank()) otherwise else Reference.of(text)) {
        Reference.Here -> fix.value?.position?.let { Spot(null, it) } ?: map.center?.let { Spot(graph.context.getString(R.string.ask_the_map), it) } ?: missing("no position")
        Reference.Shown -> map.center?.let { Spot(graph.context.getString(R.string.ask_the_map), it) } ?: missing("no map")
        Reference.Home -> saved.firstOrNull { it.role == Role.Home }?.let { Spot(it.name, it.position) } ?: missing("no home saved")
        Reference.Work -> saved.firstOrNull { it.role == Role.Work }?.let { Spot(it.name, it.position) } ?: missing("no work saved")
        is Reference.At -> Spot(null, r.at)
        is Reference.Result -> p.places.getOrNull(r.index - 1)?.let { Spot(it.best.name, it.best.entrance ?: it.best.position, it) } ?: missing("no place #${r.index}")
        is Reference.Named -> {
            val name = r.text.folded()
            saved.firstOrNull { it.name.folded() == name }?.let { return Spot(it.name, it.position) }
            p.places.firstOrNull { it.best.name.folded() == name }?.let { return Spot(it.best.name, it.best.entrance ?: it.best.position, it) }
            val near = fix.value?.position ?: map.center
            val found = withTimeoutOrNull(12_000) { graph.places.search(r.text, near).first { !it.waiting } }?.places?.firstOrNull() ?: missing("nothing found for ${r.text}")
            Spot(found.best.name, found.best.entrance ?: found.best.position, found)
        }
    }
}

private fun round(p: LatLon) = o("lat" to (p.lat * 1e4).roundToInt() / 1e4, "lon" to (p.lon * 1e4).roundToInt() / 1e4)
private fun meters(m: Double) = m.roundToInt()

/** The address of a point by each service, and whether they agree. */
private suspend fun AppModel.addresses(at: LatLon): JsonElement {
    val found = withTimeoutOrNull(10_000) { graph.places.address(at) }
    val by = found?.by.orEmpty().mapKeys { it.key.label }.mapValues { (_, place) -> place.where ?: place.name }
    val agree = by.values.map { it.folded().take(24) }.distinct().size <= 1
    return o("address" to (found?.best?.where ?: found?.best?.name), "by_service" to by, "services_agree" to agree)
}

// ----- The tools -----

private suspend fun AppModel.run(p: AskPanel, name: String, a: JsonObject, use: Said.Use): JsonElement = when (name) {
    "map_context" -> {
        val below = stack.getOrNull(stack.size - 2)
        val looking: Any? = when (below) {
            is PlacePanel -> below.found.best.let { mapOf("place" to it.name, "kind" to it.kind.name, "category" to it.category, "address" to it.where, "position" to round(it.position), "services" to below.found.services.map { s -> s.label }) }
            is DirectionsPanel -> below.route?.let { r -> mapOf("route" to "${below.mode.name.lowercase(Locale.ROOT)} to ${below.stops.lastOrNull()?.name}", "duration_min" to (r.durationS / 60).roundToInt(), "distance_m" to meters(r.distanceM), "via" to r.summary) }
            is StopPanel -> mapOf("stop" to below.name, "position" to round(below.position))
            is RentalPanel -> mapOf("shared_vehicles" to (below.rental.station ?: below.rental.operator.name), "operator" to below.rental.operator.name)
            is TimelinePanel -> mapOf("history_day" to below.date.toString())
            is YearPanel -> mapOf("year" to below.year)
            else -> null
        }
        val center = map.center
        use.told = center?.let { String.format(graph.locale, "%.4f, %.4f", it.lat, it.lon) }
        o(
            "map_center" to center?.let(::round), "zoom" to (map.zoom * 10).roundToInt() / 10.0, "view" to settings.value.view.name.lowercase(Locale.ROOT),
            "base_map" to graph.styles.shown(settings.value.base).name, "looking_at" to looking, "position_known" to (fix.value != null),
            "person_to_center_m" to fix.value?.position?.let { here -> center?.let { meters(Geodesy.distance(here, it)) } },
        )
    }
    "where_am_i" -> {
        val f = fix.value ?: missing("the position is not known: location off or not allowed")
        look(f.position)
        val said = addresses(f.position)
        use.told = (said as? JsonObject)?.str("address")
        o(
            "position" to round(f.position), "accuracy_m" to f.accuracyM?.roundToInt(), "speed_kmh" to f.speed?.let { (it * 3.6).roundToInt() }, "heading_deg" to f.course?.roundToInt(),
            "altitude_m" to f.altitudeM?.roundToInt(), "source" to f.provider, "address" to said,
        )
    }
    "address" -> {
        val spot = locate(a.str("place"), p)
        look(spot.at)
        addresses(spot.at).also { use.told = (it as? JsonObject)?.str("address") }
    }
    "what_is_here" -> {
        val spot = locate(a.str("place"), p)
        look(spot.at)
        val info = withTimeoutOrNull(12_000) { graph.points.at(spot.at).first { !it.waiting } }
        val sun = Sun.on(LocalDate.now(), spot.at)
        val zone = ZoneId.systemDefault()
        use.told = info?.around?.firstOrNull { it.name != null }?.name
        o(
            "point" to round(spot.at), "dms" to spot.at.dms(), "plus_code" to Grids.plusCode(spot.at),
            "utm" to Grids.utm(spot.at)?.let { "${it.zone} ${it.east.roundToInt()} ${it.north.roundToInt()}" },
            "lambert93" to Grids.lambert93(spot.at)?.let { "${it.east.roundToInt()} ${it.north.roundToInt()}" },
            "elevation_m_by_service" to info?.heights?.mapKeys { it.key.label }?.mapValues { it.value.roundToInt() },
            "around" to info?.around?.take(25)?.map { n -> mapOf("name" to n.name, "what" to (n.kind ?: n.trait.name), "distance_m" to meters(n.distance), "services" to n.by.map { it.label }) },
            "services_failed" to info?.failed?.mapKeys { it.key.label }?.mapValues { graph.words.failure(it.value) },
            "sunrise" to sun.rise?.atZone(zone)?.toLocalTime()?.toString()?.take(5), "sunset" to sun.set?.atZone(zone)?.toLocalTime()?.toString()?.take(5),
        )
    }
    "search_places" -> {
        val near = locate(a.str("near"), p)
        val query = a.str("query") ?: missing("nothing to look for")
        var list = withTimeoutOrNull(14_000) { graph.places.search(query, near.at).first { !it.waiting } }?.places.orEmpty()
        // A word may match a place across the world: those around are kept when there are any.
        list = list.filter { Geodesy.quick(it.best.position, near.at) <= 50_000 }.ifEmpty { list }
        val now = ZonedDateTime.now()
        // None is open: those that are closed are told, with when they open, rather than nothing.
        val shut = a.yes("open_now") && list.isNotEmpty() && list.all { it.best.hours?.status(now)?.isOpen == false }
        if (a.yes("open_now") && !shut) list = list.filter { it.best.hours?.status(now)?.isOpen != false }
        list = list.take(8)
        p.places = list
        use.shown = Finding.Places(list)
        use.told = graph.context.resources.getQuantityString(R.plurals.ask_places, list.size, list.size)
        if (list.isNotEmpty()) map.fit(list.map { it.best.position } + listOfNotNull(fix.value?.position?.takeIf { near.name == null }), maxZoom = 16.0)
        o(
            "near" to (near.name ?: "the person"),
            "none_open_now" to shut.takeIf { it },
            "places" to list.mapIndexed { i, f ->
                val b = f.best
                mapOf(
                    "n" to i + 1, "name" to b.name, "what" to (b.category ?: b.kind.name), "address" to b.where, "distance_m" to meters(Geodesy.distance(near.at, b.position)),
                    "open_now" to b.hours?.status(now)?.isOpen, "opens" to b.hours?.let { opens(it, now) }, "rating" to b.rating, "services" to f.services.map { it.label },
                )
            },
        )
    }
    "place_details" -> {
        val spot = locate(a.str("place"), p)
        val found = withTimeoutOrNull(12_000) { graph.places.describe(spot.found ?: Found.of(Place(spot.name ?: "", spot.at, Kind.Place, null))) } ?: spot.found ?: missing("no details")
        val b = found.best
        // The places keep their numbers: the one described takes the place of what it was, or comes last.
        val i = p.places.indexOfFirst { it === spot.found }
        p.places = if (i >= 0) p.places.toMutableList().also { it[i] = found } else p.places + found
        use.shown = Finding.Places(listOf(found))
        use.told = b.name
        val now = ZonedDateTime.now()
        o(
            "name" to b.name, "what" to (b.category ?: b.kind.name), "address" to b.where, "phone" to b.phone, "website" to b.website, "rating" to b.rating, "reviews" to b.reviews,
            "price" to b.price, "open_now" to b.hours?.status(now)?.isOpen, "opens" to b.hours?.let { opens(it, now) },
            "hours" to b.hours?.let { h -> java.time.DayOfWeek.entries.associate { d -> d.name.lowercase(Locale.ROOT) to h.ranges(d).ifEmpty { listOf("closed") }.joinToString(", ") } },
            "services" to found.services.map { it.label },
            "distance_from_person_m" to fix.value?.position?.let { meters(Geodesy.distance(it, b.position)) },
        )
    }
    "directions" -> {
        val from = locate(a.str("from"), p)
        val to = locate(a.str("to"), p, Reference.Shown)
        val mode = when (a.str("mode")) { "transit" -> TravelMode.Transit; "walk" -> TravelMode.Walk; "cycle" -> TravelMode.Cycle; else -> TravelMode.Drive }
        val timing = a.str("arrive_by")?.let(::moment)?.let { Timing.ArriveBy(it) } ?: a.str("leave_at")?.let(::moment)?.let { Timing.DepartAt(it) } ?: Timing.Now
        val request = graph.request(listOf(from.at, to.at), mode, timing)
        // Every service's ways, as many as answer within a few seconds.
        var list = emptyList<org.beyondmaps.core.Route>()
        withTimeoutOrNull(9_000) { graph.routes.all(request).collect { list = it } }
        if (list.isEmpty()) list = graph.routes.routes(request)
        if (list.isEmpty()) missing("no route")
        p.routes = list
        use.shown = Finding.Routes(list, RouteStop(from.name, from.at), RouteStop(to.name, to.at), mode)
        use.told = Format.duration(list.first().durationS)
        map.fit(list.first().geometry)
        val car = settings.value.car
        o(
            "from" to (from.name ?: "the person"), "to" to to.name, "mode" to mode.name.lowercase(Locale.ROOT),
            "routes" to list.take(3).map { r -> brief(r, car) },
            // What each service says of the first way, or of its own quickest when it gives another.
            "services" to list.flatMap { r -> r.said.map { it.router } }.distinct().associate { router ->
                val own = list.first().said.firstOrNull { it.router == router }
                val e = own ?: list.mapNotNull { r -> r.said.firstOrNull { it.router == router } }.minBy { it.durationS }
                router.label to mapOf("duration_min" to (e.durationS / 60).roundToInt(), "distance_m" to meters(e.distanceM), "same_way_as_first" to (own != null))
            }.takeIf { it.size > 1 },
        )
    }
    "departures" -> {
        val spot = locate(a.str("at"), p)
        val list = graph.transit.departures(spot.at, 300, 50)
        val stop = list.groupBy { it.stop.name.folded() }.values.minByOrNull { g -> g.minOf { Geodesy.quick(it.stop.position, spot.at) } } ?: missing("no departures near ${spot.name ?: "here"}")
        val first = stop.minBy { Geodesy.quick(it.stop.position, spot.at) }
        val board = Board(first.stop.name, first.stop.position, first.stop.stopId, lines(stop))
        use.shown = Finding.Lines(board)
        use.told = board.stop
        val f = graph.format
        o(
            "stop" to board.stop, "distance_m" to meters(Geodesy.distance(spot.at, board.position)),
            "lines" to board.lines.take(10).map { l ->
                mapOf(
                    "line" to l.line, "towards" to l.headsign,
                    "next" to l.next.filter { it.time.isAfter(Instant.now().minusSeconds(60)) }.take(3).map { d -> mapOf("time" to f.time(d.time), "real_time" to d.realtime, "delay_min" to d.delay, "cancelled" to d.cancelled.takeIf { it }) },
                    "disruptions" to l.told.here.map { it.alert.title }.ifEmpty { null },
                )
            },
        )
    }
    "shared_vehicles" -> {
        val spot = locate(a.str("near"), p)
        val all = graph.transit.rentals(spot.at, RENTALS_AROUND_M)
        val near = Rentals.nearest(all, spot.at)
        p.rentals = all
        use.shown = Finding.Rentals(near)
        use.told = graph.context.resources.getQuantityString(R.plurals.ask_spots, near.size, near.size)
        o("near" to (spot.name ?: "the person"), "spots" to near.take(8).map { r -> mapOf("operator" to r.operator.name, "station" to r.station, "vehicles" to r.fleet.map { "${it.count} ${it.ride.name.lowercase(Locale.ROOT)}${if (it.electric) " electric" else ""}" }, "free_docks" to r.docks, "distance_m" to meters(Geodesy.distance(spot.at, r.at))) })
    }
    "traffic" -> {
        val spot = locate(a.str("near"), p)
        val area = Geodesy.boundsAround(spot.at, 5_000.0)
        val incidents = graph.incidents.within(area).sortedBy { Geodesy.quick(it.at, spot.at) }.take(12)
        use.told = graph.context.resources.getQuantityString(R.plurals.incidents, incidents.size, incidents.size)
        o("near" to (spot.name ?: "the person"), "incidents" to incidents.map { i -> mapOf("what" to i.kind, "text" to i.text, "road" to i.road, "delay_min" to i.delayS?.let { (it / 60).roundToInt() }, "distance_m" to meters(Geodesy.distance(spot.at, i.at))) })
    }
    "reach" -> {
        val spot = locate(a.str("from"), p)
        val minutes = (a.int("minutes") ?: 15).coerceIn(5, 60)
        val mode = when (a.str("mode")) { "transit" -> TravelMode.Transit; "walk" -> TravelMode.Walk; "cycle" -> TravelMode.Cycle; else -> TravelMode.Drive }
        val reach = graph.reach.find(spot.at, mode, minutes)
        p.reach = reach
        reach.areas.flatten().flatten().takeIf { it.isNotEmpty() }?.let { map.fit(it, maxZoom = 15.0) }
        use.told = graph.context.getString(R.string.ask_reach_told, minutes)
        val far = reach.areas.lastOrNull()?.flatten()?.maxOfOrNull { Geodesy.distance(spot.at, it) }
        o("from" to (spot.name ?: "the person"), "minutes" to minutes, "mode" to mode.name.lowercase(Locale.ROOT), "farthest_m" to far?.let(::meters), "stops" to reach.stops.sortedBy { it.minutes }.take(20).map { mapOf("name" to it.name, "minutes" to it.minutes) }.ifEmpty { null })
    }
    "saved_places" -> {
        val all = graph.saved.items.value
        use.told = graph.context.resources.getQuantityString(R.plurals.ask_places, all.size, all.size)
        o("places" to all.map { s -> mapOf("name" to s.name, "role" to s.role.name.lowercase(Locale.ROOT), "address" to s.where, "distance_from_person_m" to fix.value?.position?.let { meters(Geodesy.distance(it, s.position)) }) })
    }
    "history_day" -> {
        val date = a.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: missing("no date")
        val story = withTimeoutOrNull(15_000) { graph.days.of(date).toList().lastOrNull() } ?: missing("the day could not be read")
        use.shown = Finding.Day(date)
        val f = graph.format
        val zone = ZoneId.systemDefault()
        fun clock(t: Long) = f.time(Instant.ofEpochMilli(t), zone)
        use.told = f.distance(story.totals.allMeters).toString()
        o(
            "date" to date.toString(), "recorded" to !story.empty, "distance_m" to meters(story.totals.allMeters),
            "episodes" to story.episodes.map { e ->
                when (e) {
                    is Visit -> mapOf("place" to (e.name ?: e.where), "role" to e.role?.name?.lowercase(Locale.ROOT), "from" to clock(e.stretch.from), "to" to clock(e.stretch.to))
                    is Trip -> mapOf("trip" to e.stretch.travel.name.lowercase(Locale.ROOT), "line" to e.line?.name, "from" to clock(e.stretch.from), "to" to clock(e.stretch.to), "distance_m" to meters(e.stretch.meters))
                    else -> null
                }
            },
        )
    }
    "year_summary" -> {
        val year = a.int("year") ?: LocalDate.now().year
        val story = withTimeoutOrNull(45_000) { graph.days.year(year).first { it.read == null } } ?: missing("the year could not be read in time")
        val y = story.year
        use.shown = Finding.Year(year)
        use.told = graph.format.distance(y.totals.allMeters).toString()
        val f = graph.format
        o(
            "year" to year, "distance_m" to meters(y.totals.allMeters), "hours_moving" to (y.totals.allSeconds / 3600).roundToInt(), "days_recorded" to y.days.size, "days_out" to y.out, "trips" to y.trips,
            "by_way" to y.totals.meters.filterKeys { it != Travel.Unknown }.mapKeys { it.key.name.lowercase(Locale.ROOT) }.mapValues { meters(it.value) },
            "places" to y.spots.size, "towns" to story.towns.take(10), "top_places" to story.haunts.take(6).map { mapOf("name" to it.name, "visits" to it.times, "hours" to (it.seconds / 3600).roundToInt()) },
            "lines" to y.lines.take(6).map { mapOf("line" to it.line.name, "rides" to it.times) },
            "longest_day" to y.longest?.let { mapOf("date" to it.day.toString(), "distance_m" to meters(it.meters)) },
            "farthest_from_home" to y.farthest?.let { mapOf("date" to it.day.toString(), "distance_m" to meters(it.meters), "town" to story.far) },
            "records" to records(y).associate { r -> graph.context.getString(r.name) to mapOf("value" to r.best.value.roundToInt(), "date" to r.best.day.toString(), "way" to r.best.travel?.name?.lowercase(Locale.ROOT)) },
            "busiest_weekday" to bestWeekday(y)?.let { java.time.DayOfWeek.of(it + 1).name.lowercase(Locale.ROOT) }, "usual_departure_hour" to peakHour(y), "share_of_time_at_home" to y.atHome?.let { (it * 100).roundToInt() },
            "most_days_out_in_a_row" to y.streak?.let { mapOf("days" to it.days, "from" to it.first.toString()) },
            "nights_at_home" to y.nights.count { it.value }, "nights_away" to y.nightsAway, "nights_away_by_town" to story.away.take(6).map { mapOf("town" to it.first, "nights" to it.second) },
            "longest_stay_away" to y.sojourn?.let { mapOf("nights" to it.nights, "from" to it.first.minusDays(1).toString(), "town" to story.sojourn) },
            "trip_made_most_often" to y.usual?.let { mapOf("times" to it.times, "hours" to (it.seconds / 3600).roundToInt(), "way" to it.travel.name.lowercase(Locale.ROOT), "between" to story.usual?.toList()) },
            "distance_text" to f.distance(y.totals.allMeters).toString(),
        )
    }
    "weather" -> {
        val spot = locate(a.str("place"), p)
        val place = graph.weather.place(spot.at)
        use.shown = Finding.Sky(spot.at, Glance(place, graph.weather.now(place)))
        // The town AccuWeather answers for, when it is not the name that was asked.
        use.told = place.label.takeIf { !it.equals(spot.name, ignoreCase = true) }
        skyShown(spot.name)
    }
    "show_on_map" -> {
        val spot = locate(a.str("place"), p)
        map.goTo(spot.at, (a.int("zoom") ?: 16).toDouble().coerceIn(3.0, 18.0))
        use.told = spot.name
        o("shown" to (spot.name ?: "the point"), "point" to round(spot.at))
    }
    else -> o("error" to "unknown tool")
}

/** The map goes to the point a tool is about, close enough to see what is there. */
private fun AppModel.look(at: LatLon) = map.goTo(at, maxOf(map.zoom, 16.0))

/** A route in a few figures, for the assistant: what it needs to compare and tell. */
private fun AppModel.brief(r: Route, car: Emissions.Car): Map<String, Any?> {
    val f = graph.format
    return mapOf(
        "duration_min" to (r.durationS / 60).roundToInt(), "distance_m" to meters(r.distanceM), "arrival" to f.time(r.arrivalAt(Instant.now())),
        "departure" to r.departure?.let(f::time), "via" to r.summary.ifEmpty { null }, "co2e_g" to Emissions.of(r, car)?.roundToInt(),
        "late_vs_usual_min" to r.typicalS?.let { ((r.durationS - it) / 60).roundToInt() }?.takeIf { it != 0 }, "toll" to (r.toll?.let { "${it.amount} ${it.currency}" } ?: if (r.hasToll) "yes" else null),
        "incidents" to r.incidents.size.takeIf { it > 0 }, "quiet_by_bike" to r.quiet.takeIf { it }, "transfers" to r.transfers.takeIf { r.legs.isNotEmpty() },
        // The services that give this same way, and the time each says it takes.
        "by" to r.said.associate { it.router.label to (it.durationS / 60).roundToInt() }.ifEmpty { null },
        "legs" to r.legs.filter { !it.isWalk || it.seconds >= 120 }.map { l ->
            mapOf(
                "way" to if (l.isWalk) "walk" else l.mode.lowercase(Locale.ROOT), "line" to l.line, "towards" to l.headsign, "from" to l.from.name, "to" to l.to.name,
                "leaves" to f.time(l.departure), "arrives" to f.time(l.arrival), "delay_min" to l.delay, "cancelled" to l.cancelled.takeIf { it },
                "disruptions" to l.told.here.map { it.alert.title }.ifEmpty { null },
            )
        }.ifEmpty { null },
    )
}

/** When a closed place opens: `today 08:30`, `tomorrow 10:00`, `monday 09:00`. */
private fun opens(h: OpeningHours, now: ZonedDateTime): String? {
    val s = h.status(now) as? OpenStatus.Closed ?: return null
    val at = s.at ?: return null
    val day = when (s.inDays) {
        0 -> "today"
        1 -> "tomorrow"
        else -> java.time.DayOfWeek.of(at.day).name.lowercase(Locale.ROOT)
    }
    return "$day ${at.text}"
}

/** `2026-12-18T08:30`, local. */
private fun moment(text: String): Instant? = runCatching { LocalDateTime.parse(text.take(16)).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
