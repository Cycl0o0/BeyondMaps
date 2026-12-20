package org.beyondmaps

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.beyondmaps.core.*
import org.beyondmaps.data.*
import org.beyondmaps.map.MapController
import org.beyondmaps.ui.kept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.Collections

/** The end of the line for a test: what was about to leave is kept, and answered from here. Nothing is sent. */
internal class Unsent(private val answer: (Request) -> Pair<Int, String> = { 200 to "{}" }) : Interceptor {
    val asked: MutableList<Request> = Collections.synchronizedList(ArrayList())

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        asked += request
        val (status, body) = answer(request)
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("").body(body.toResponseBody("application/json".toMediaType())).build()
    }

    /** The app's client, ending here after [before]. */
    fun http(vararg before: Interceptor): Http = Http(Http.defaultClient().newBuilder().apply { before.forEach { addInterceptor(it) } }.addInterceptor(this).build())
}

/**
 * A build that names a site (`relay` in local.properties) asks the services that want a key through it. Every client is
 * driven here, with nothing sent, and what would leave is held against testdata/relay.json: one request of each kind, as
 * the site sees it. The tests of the web version hold the same file against the site's rules, so that neither side can
 * change what it asks or accepts without the other one failing.
 *
 * To write the file again after a client changed what it asks:
 * ./gradlew :app:testDebugUnitTest --tests '*RelayTest*' -Drelay.write=true
 */
class RelayTest {
    private val site = "https://maps.example.org"
    private val from = LatLon(46.11799, -0.42984)
    private val to = LatLon(46.1245, -0.4215)
    private val french = { "fr" }

    /** One request, as the site sees it. */
    private data class Entry(val door: String, val method: String, val path: String, val query: List<String>)

    /** Preferences kept in memory, numbers too. [other]: what is found under a name nothing was written under. */
    private class Kept(private val other: (String) -> String? = { null }) : SharedPreferences, SharedPreferences.Editor {
        private val map = HashMap<String, Any?>()
        override fun getAll() = map
        override fun getString(key: String, default: String?) = map[key] as? String ?: other(key) ?: default
        override fun getStringSet(key: String, default: MutableSet<String>?) = default
        override fun getInt(key: String, default: Int) = map[key] as? Int ?: default
        override fun getLong(key: String, default: Long) = map[key] as? Long ?: default
        override fun getFloat(key: String, default: Float) = default
        override fun getBoolean(key: String, default: Boolean) = default
        override fun contains(key: String) = key in map
        override fun edit() = this
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun putString(key: String, v: String?) = apply { map[key] = v }
        override fun putStringSet(key: String, v: MutableSet<String>?) = this
        override fun putInt(key: String, v: Int) = apply { map[key] = v }
        override fun putLong(key: String, v: Long) = apply { map[key] = v }
        override fun putFloat(key: String, v: Float) = this
        override fun putBoolean(key: String, v: Boolean) = this
        override fun remove(key: String) = apply { map.remove(key) }
        override fun clear() = apply { map.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }

    /** Through a site the phone stops nothing: the site counts. */
    private fun quota() = Quota(null).apply { stayFree = false }

    /** The answers here are empty, which no client can read: only what it asked matters. */
    private suspend fun ask(what: suspend () -> Any?) {
        try {
            what()
        } catch (e: ServiceException) {
            // Said of an empty answer.
        }
    }

    private fun entries(sent: List<Request>): List<Entry> = sent.map { request ->
        val rest = request.url.encodedPath.removePrefix("/api/maps/")
        Entry(rest.substringBefore('/'), request.method, rest.substringAfter('/'), request.url.queryParameterNames.sorted())
    }
        // One of each kind: those that differ by their numbers alone are the same.
        .groupBy { Triple(it.door, it.method, it.path.replace(Regex("-?\\d+(\\.\\d+)?"), "0")) }.values
        .map { same -> same.minBy { it.path }.copy(query = same.flatMap { it.query }.distinct().sorted()) }
        .sortedWith(compareBy({ it.door }, { it.path }, { it.method }))

    private fun written(entries: List<Entry>): String = entries.joinToString(",\n", "[\n", "\n]\n") { e ->
        """  {"door": "${e.door}", "method": "${e.method}", "path": "${e.path}", "query": [${e.query.joinToString(", ") { "\"$it\"" }}]}"""
    }

    private fun read(text: String): List<Entry> = Http.JSON.parseToJsonElement(text).jsonArray.map { e ->
        val o = e.jsonObject
        Entry(o.getValue("door").jsonPrimitive.content, o.getValue("method").jsonPrimitive.content, o.getValue("path").jsonPrimitive.content, o.getValue("query").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun whatTheAppAsksThroughASiteIsWhatTheFileSays() = runBlocking {
        val doors = Doors(site) { }
        val wire = Unsent()
        val http = wire.http(doors)
        val quota = quota()
        val key = Doors.KEY
        val cafe = Place(
            "Café des Sélénites", from, Kind.Cafe, Service.Mapbox,
            address = Address(line = "3 Rue des Sélénites", number = "3", street = "Rue des Sélénites", postcode = "96100", city = "Sainte-Lune"),
        )
        val line = listOf(from, LatLon(46.1212, -0.4257), to)
        val words = object : TransitWords {
            override fun walkTo(place: String) = place
            override fun take(line: String, towards: String?, from: String) = line
            override fun arriveAt(place: String) = place
            override val start = "start"
            override val destination = "destination"
        }
        fun way(mode: TravelMode, timing: Timing = Timing.Now, avoid: Set<Avoid> = emptySet(), stops: List<LatLon> = listOf(from, to), bearing: Double? = null) =
            RouteRequest(stops = stops, mode = mode, avoid = avoid, timing = timing, bearing = bearing, language = "fr")
        val moving = listOf(TravelMode.Drive, TravelMode.Walk, TravelMode.Cycle)
        val later = Instant.parse("2026-12-17T13:00:00Z")

        val mapbox = MapboxPlaces(http, quota, key, french)
        val here = HerePlaces(http, quota, key, french)
        ask { mapbox.suggestPlaces("caf", from) }
        ask { mapbox.suggestAddresses("3 rue des", from) }
        ask { mapbox.extras("dXJuOm1ieHBvaTpzZWxlbml0ZXM") }
        ask { mapbox.rating("dXJuOm1ieHBvaTpzZWxlbml0ZXM") }
        ask { here.suggest("caf", from) }
        for (service in listOf(mapbox, here, TomTomPlaces(http, quota, key, french), EsriPlaces(http, quota, key, french))) {
            ask { service.search("café", from, null, 5) }
            ask { service.search("café", null, Geodesy.boundsAround(from, 800.0), 5) }
            ask { service.category(Category.Cafes, "Cafés", from, 600.0, 10) }
            ask { service.lookup(cafe.name, from) }
            ask { service.reverse(from) }
        }

        val directions = MapboxDirections(http, quota, key)
        val hereRoutes = HereRouting(http, quota, key)
        val tomtomRoutes = TomTomRouting(http, quota, key)
        val esriRoutes = EsriRouting(http, quota, key)
        val reach = ReachFinder(http, quota, key, Transitous(http, quota, { words }, french))
        for (mode in moving) {
            // Every wish a way can come with: each is a parameter the site has to know.
            val wishes = listOf(
                way(mode),
                way(mode, Timing.DepartAt(later), Avoid.entries.toSet()),
                way(mode, Timing.ArriveBy(later), setOf(Avoid.Tolls)),
                way(mode, stops = line + to, bearing = 90.0),
            )
            for (wish in wishes) {
                ask { directions.routes(wish) }
                ask { hereRoutes.routes(wish) }
                ask { tomtomRoutes.routes(wish) }
                ask { esriRoutes.routes(wish) }
            }
            ask { reach.find(from, mode, 15) }
        }
        for (timing in listOf(Timing.Now, Timing.DepartAt(later), Timing.ArriveBy(later))) ask { hereRoutes.transit(way(TravelMode.Transit, timing), words) }
        ask { hereRoutes.along(line) }

        val terrain = Terrain(http, quota, key)
        ask { terrain.at(from) }
        ask { terrain.profile(line) }
        ask { TrafficIncidents(http, quota, key, french).within(Geodesy.boundsAround(from, 5_000.0)) }
        // What the other makers know of a point and of the places around is read in the tiles of their maps: asked of
        // the site like the rest, whatever map the build draws.
        PointLookup(http, quota, key, key, key, key, terrain, french).at(from).collect { }
        ask { MapPlaces(http, quota, key, key, key, key, french, null).within(Geodesy.boundsAround(from, 150.0)) }

        val reviews = Reviews(http, quota, key, key, null, french)
        ask { reviews.about(Critic.Yelp, cafe) }
        ask { reviews.about(Critic.Tripadvisor, cafe) }
        ask { reviews.read(Opinion(Critic.Yelp, "lune0Cafe1Selenites2xy", 4.5, 12, null)) }
        ask { reviews.read(Opinion(Critic.Tripadvisor, "1234567", 4.5, 12, null)) }
        // A place Tripadvisor was asked about before is asked for by its number.
        ask { Reviews(http, quota, key, key, Kept { "1234567" }, french).about(Critic.Tripadvisor, cafe) }

        val weather = Weather(http, quota, key, french, { false }, null)
        val town = WeatherPlace("623", "Sainte-Lune", "Sainte-Lune", "Haute-Rive", "France", "Europe/Paris")
        ask { weather.place(from) }
        ask { weather.now(town) }
        ask { weather.hours(town) }
        ask { weather.days(town) }
        ask { Grok(http, key, quota).respond(JsonArray(emptyList()), JsonArray(emptyList())).collect { } }

        // What the map fetches by itself, to lay over Mapbox's: TomTom's traffic, and HERE's lines of public transport.
        val laid = listOf("${MapController.TRAFFIC_TILES}&key=$key", "${MapController.NETWORK_TILES}&apiKey=$key")
            .map { Request.Builder().url(doors.tiles(it).replace("{z}/{x}/{y}", Mercator.tile(from, 12).toString())).build() }
        val sent = wire.asked.toList() + laid

        for (request in sent) {
            val said = "${request.method} ${request.url}"
            assertEquals(said, "maps.example.org", request.url.host)
            assertTrue(said, request.url.encodedPath.startsWith("/api/maps/"))
            // Neither a key nor what stood for one, and nothing that says where the request comes from.
            assertFalse(said, Doors.KEY in request.url.toString() || request.headers.any { (_, value) -> Doors.KEY in value })
            assertTrue(said, request.url.queryParameterNames.none { it.lowercase() in setOf("access_token", "apikey", "key", "token") })
            for (name in listOf("Authorization", "X-API-Key", "X-Esri-Authorization", "TomTom-Api-Key", "Origin", "Sec-Fetch-Site")) assertNull("$name of $said", request.header(name))
        }

        val asked = entries(sent)
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }.resolve("testdata/relay.json")
        if (System.getProperty("relay.write") == "true") {
            file.writeText(written(asked))
            return@runBlocking
        }
        assertEquals("testdata/relay.json is no longer what the app asks: how to write it again is said above this class", written(read(file.readText())), written(asked))
    }

    private suspend fun refused(status: Int, said: String, log: (String) -> Unit = { }): Failure? {
        val http = Unsent { status to said }.http(Doors(site, log))
        return try {
            http.json("Yelp", Http.get("https://api.yelp.com/v3/businesses/search", mapOf("term" to "café"), mapOf("Authorization" to "Bearer ${Doors.KEY}")))
            null
        } catch (e: ServiceException) {
            e.failure
        }
    }

    /** Esri takes the stops of a way as JSON in the address: a site is sent the points alone, and writes it (web/src/rules.ts). */
    @Test
    fun aSiteIsGivenThePointsOfAWayAndEsriItsStops() = runBlocking {
        val walk = RouteRequest(stops = listOf(from, LatLon(46.1212, -0.4257), to), mode = TravelMode.Walk, language = "fr")
        val through = Unsent()
        ask { EsriRouting(through.http(Doors(site) { }), quota(), Doors.KEY).routes(walk) }
        val short = through.asked.single().url
        assertEquals("/api/maps/esri/solve", short.encodedPath)
        assertEquals("-0.429840,46.117990;-0.425700,46.121200;-0.421500,46.124500", short.queryParameter("stops"))
        assertEquals("walk", short.queryParameter("travelMode"))
        assertEquals("fr", short.queryParameter("directionsLanguage"))

        val direct = Unsent()
        ask { EsriRouting(direct.http(), Quota(null), "a-key-of-ones-own").routes(walk) }
        val whole = direct.asked.single().url
        assertEquals("route-api.arcgis.com", whole.host)
        val stops = Http.JSON.parseToJsonElement(whole.queryParameter("stops")!!)["features"].list
        assertEquals(listOf("votre départ", "l'étape 1", "votre destination"), stops.map { it["attributes"]["Name"].str })
        assertEquals(listOf(-0.42984, 46.11799), listOf(stops[0]["geometry"]["x"].num, stops[0]["geometry"]["y"].num))
        assertEquals("WALK", Http.JSON.parseToJsonElement(whole.queryParameter("travelMode")!!)["type"].str)
    }

    @Test
    fun whatTheSiteRefusesIsSaidInTheAppsOwnTerms() = runBlocking {
        assertNull(refused(200, "{}"))
        assertEquals(Failure.NoKey, refused(503, """{"error":"no_key"}"""))
        assertEquals(Failure.OverAllowance, refused(429, """{"error":"over_allowance"}"""))
        assertEquals(Failure.OverDay, refused(429, """{"error":"over_day"}"""))
        assertEquals(Failure.RateLimited, refused(429, """{"error":"too_many_requests"}"""))
        assertEquals(Failure.Timeout, refused(504, """{"error":"timeout"}"""))
        assertEquals(Failure.Offline, refused(504, """{"error":"unreachable"}"""))
        assertEquals(Failure.Forbidden, refused(403, """{"error":"wrong_origin"}"""))
        assertEquals(Failure.BadRequest, refused(413, """{"error":"body_too_large"}"""))
        // What the service itself refused comes inside the site's answer: as if it had answered the app.
        assertEquals(Failure.KeyRefused, refused(502, """{"error":"refused","status":401,"detail":"Invalid key"}"""))
        assertEquals(Failure.NotFound, refused(502, """{"error":"refused","status":404,"detail":""}"""))
        assertEquals(Failure.RateLimited, refused(502, """{"error":"refused","status":429,"detail":"slow down"}"""))
        assertEquals(Failure.ServerError, refused(502, """{"error":"refused"}"""))
        // A site open to all says no more of a refusal than its number.
        assertEquals(Failure.RateLimited, refused(502, """{"error":"refused","status":429}"""))
        assertEquals(Failure.KeyRefused, refused(502, """{"error":"refused","status":401}"""))
        // What no rule of the site knows is a fault of the app's, and written down.
        val logged = ArrayList<String>()
        assertEquals(Failure.BadRequest, refused(404, """{"error":"not_found"}""", logged::add))
        assertEquals(Failure.BadRequest, refused(405, """{"error":"method_not_allowed"}""", logged::add))
        assertEquals(Failure.BadRequest, refused(400, """{"error":"unknown_parameter"}""", logged::add))
        assertEquals(3, logged.size)
        // Another fault it finds in a request is the service's to name, as it would have.
        assertEquals(Failure.BadRequest, refused(400, """{"error":"bad_json"}""", logged::add))
        assertEquals(3, logged.size)
    }

    @Test
    fun thePicturesOfAPlaceAreAskedOfTheSite() = runBlocking {
        val picture = "/api/photo/0123456789abcdefghijkl/aHR0cHM6Ly9leGFtcGxlLm9yZy9jYWZlLmpwZw"
        val http = Unsent { 200 to """{"photos":[{"url":"$picture"}],"businesses":[{"image_url":"$picture"}]}""" }.http(Doors(site) { })
        assertEquals(listOf("$site$picture"), MapboxPlaces(http, quota(), Doors.KEY, french).extras("dXJuOm1ieHBvaTpzZWxlbml0ZXM").photos)
        val yelp = http.json("Yelp", Http.get("https://api.yelp.com/v3/businesses/search", mapOf("term" to "café"), mapOf("Authorization" to "Bearer ${Doors.KEY}")))
        assertEquals("$site$picture", yelp.jsonObject.getValue("businesses").jsonArray[0].jsonObject.getValue("image_url").jsonPrimitive.content)
    }

    @Test
    fun whatWantsNoKeyAndMapboxsOwnMapAreAskedAsTheyAre() = runBlocking {
        val wire = Unsent()
        val http = wire.http(Doors(site) { })
        http.text("Transitous", Http.get("https://api.transitous.org/api/v6/plan", mapOf("fromPlace" to from.latLon())))
        http.text("Valhalla", Http.post("https://valhalla1.openstreetmap.de/route", buildJsonObject { put("costing", "auto") }))
        // The map the phone keeps for the days without a network is read with the build's own token.
        http.text("Mapbox", Http.get("https://api.mapbox.com/styles/v1/mapbox/standard", mapOf("access_token" to "pk.of-the-build")))
        http.text("site", Http.get("$site/api/v1/usage"))
        assertEquals(listOf("api.transitous.org", "valhalla1.openstreetmap.de", "api.mapbox.com", "maps.example.org"), wire.asked.map { it.url.host })
        assertEquals("pk.of-the-build", wire.asked[2].url.queryParameter("access_token"))
        // The word that stands for a key means nothing to a service: it is not sent to one.
        try {
            http.text("Mapbox", Http.get("https://api.mapbox.com/styles/v1/mapbox/standard", mapOf("access_token" to Doors.KEY)))
            fail("what stands for a key left for Mapbox")
        } catch (e: ServiceException) {
            assertEquals(Failure.NoKey, e.failure)
        }
        assertEquals(4, wire.asked.size)
    }

    @Test
    fun aServiceTheSiteDoesNotListIsNoLongerAsked() = runBlocking {
        val doors = Doors(site) { }
        val wire = Unsent { request -> 200 to if (request.url.encodedPath == "/api/v1/services") """{"services":["mapbox","yelp","elsewhere"]}""" else "{}" }
        val http = wire.http(doors)
        val kept = Kept()
        var now = 1_800_000_000_000
        val said = Site(http, doors, kept) { now }
        // Before the site has said anything, all of them are tried.
        assertEquals(Door.entries.toSet(), said.has)
        assertNull(doors.open)
        said.ask()
        assertEquals(setOf(Door.Mapbox, Door.Yelp), doors.open)
        try {
            Weather(http, quota(), Doors.KEY, french, { false }, null).place(from)
            fail("the weather was asked of a site that has no key for it")
        } catch (e: ServiceException) {
            assertEquals(Failure.NoKey, e.failure)
        }
        assertEquals(listOf("/api/v1/services"), wire.asked.map { it.url.encodedPath })
        // Kept for the next time the app starts: its services are made with it.
        val next = Doors(site) { }
        assertEquals(setOf(Door.Mapbox, Door.Yelp), Site(http, next, kept) { now }.has)
        assertEquals(setOf(Door.Mapbox, Door.Yelp), next.open)
        // Once a day: that seldom changes.
        said.ask()
        now += 25 * 60 * 60 * 1000L
        said.ask()
        assertEquals(2, wire.asked.size)
    }

    @Test
    fun whatTheSiteHasTakenIsReadByTheNamesOfTheProducts() = runBlocking {
        val usage = """{"products":[
            {"product":"MapboxSearch","source":"Mapbox","used":12,"cap":15000,"once":false},
            {"product":"MapboxMaps","source":"Mapbox","used":3,"cap":15000,"once":false},
            {"product":"TripadvisorContent","source":"Tripadvisor","used":40,"cap":300,"once":true},
            {"product":"Grok","source":"xAI","used":2,"cap":null,"once":false}]}"""
        val doors = Doors(site) { }
        val wire = Unsent { 200 to usage }
        val taken = Site(wire.http(doors), doors, null).taken()
        assertEquals("/api/v1/usage", wire.asked.single().url.encodedPath)
        // The map of the web version is not something the phone counts.
        assertEquals(listOf(Taken(Product.MapboxSearch, 12, 15_000), Taken(Product.TripadvisorContent, 40, 300), Taken(Product.Grok, 2, null)), taken)
    }

    @Test
    fun theTilesTheMapFetchesByItselfComeFromTheSiteWithoutAKey() {
        val doors = Doors("$site/") { }
        assertEquals("$site/api/maps/tomtom/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}?apiVersion=2", doors.tiles("${MapController.TRAFFIC_TILES}&key=${Doors.KEY}"))
        assertEquals("$site/api/maps/here/omv/{z}/{x}/{y}?content=transit", doors.tiles("${MapController.NETWORK_TILES}&apiKey=${Doors.KEY}"))
        // Mapbox's own map is its SDK's business.
        assertEquals("https://api.mapbox.com/styles/v1/mapbox/standard", doors.tiles("https://api.mapbox.com/styles/v1/mapbox/standard"))
    }

    @Test
    fun throughASiteTopoIsSentItsLastFourQuestions() {
        fun said(role: String, text: String): JsonElement = buildJsonObject { put("role", role); put("content", text) }
        val talk = (1..6).flatMap { n -> listOf(said("user", "question $n"), said("assistant", "answer $n")) }
        assertEquals(talk.drop(4), kept(talk, 4))
        assertEquals(talk, kept(talk, 10))
    }

    @Test
    fun theAppSaysItsNameAndItsVersion() = runBlocking {
        val wire = Unsent()
        wire.http().text("Transitous", Http.get("https://api.transitous.org/api/v6/plan"))
        assertEquals(Http.USER_AGENT, wire.asked.single().header("User-Agent"))
        assertTrue(Http.USER_AGENT, Http.USER_AGENT.startsWith("BeyondMaps/${BuildConfig.VERSION_NAME} (Android)"))
    }
}
