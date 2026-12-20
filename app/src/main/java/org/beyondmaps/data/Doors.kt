package org.beyondmaps.data

import android.content.SharedPreferences
import android.util.Log
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.beyondmaps.BuildConfig
import java.io.IOException

/** A service that wants a key, by the name of its door at a site that asks in the app's place. */
enum class Door(val id: String, val label: String) {
    Mapbox("mapbox", "Mapbox"),
    Here("here", "HERE"),
    TomTom("tomtom", "TomTom"),
    Esri("esri", "Esri"),
    Yelp("yelp", "Yelp"),
    Tripadvisor("tripadvisor", "Tripadvisor"),
    AccuWeather("accuweather", "AccuWeather"),
    Grok("grok", "xAI");

    companion object {
        fun of(id: String): Door? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The site that asks the services in the app's place, for a build that names one (`relay` in local.properties): the web
 * version of this project. It keeps their keys and counts what is taken, and the app is given none. Each service has a
 * door there, `/api/maps/<door>/<path>`, behind which the site writes the service's own address again and adds its key.
 *
 * Every request of the app's client comes by here. One for a service with a door goes to the site instead, without what
 * stood for the key; the others go on as they are. Mapbox's map is not asked through the site: its SDK draws it with the
 * build's token, which is public, and keeps it for the days without a network.
 */
class Doors(site: String, private val log: (String) -> Unit = { Log.w("Doors", it) }) : Interceptor {
    /** The site's address, with nothing after its name. */
    val site: String = site.trimEnd('/')
    private val origin = this.site.toHttpUrl()

    /** Its name, as the person reads it. */
    val host: String get() = origin.host

    /** Whether an address is this site's. */
    fun at(address: String): Boolean = address.toHttpUrlOrNull()?.let { it.host == origin.host && it.port == origin.port } == true

    /** The services the site has a key for, as it last said: no other is asked. Null before it has said anything. */
    @Volatile
    var open: Set<Door>? = null

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val (door, path) = behind(url.host, url.encodedPath.removePrefix("/")) ?: run {
            // The word that stands for a key means nothing to a service: it never goes to one.
            if (stands(request)) throw ServiceException(Failure.NoKey, url.host)
            return chain.proceed(request)
        }
        if (open?.contains(door) == false) throw ServiceException(Failure.NoKey, door.label)
        val query = url.encodedQuery?.split('&')?.filter { it.substringBefore('=').lowercase() !in KEYS }?.joinToString("&")
        val through = origin.newBuilder().encodedPath("/api/maps/${door.id}/$path").encodedQuery(query?.ifEmpty { null }).build()
        val answer = chain.proceed(request.newBuilder().url(through).apply { HEADERS.forEach(::removeHeader) }.build())
        if (answer.isSuccessful) return if (pictures(door, path)) led(answer) else answer
        // Anything else is the site's own word: what a service refused comes inside one.
        val told = said(answer)
        val failure = when (told["error"].str) {
            "no_key" -> Failure.NoKey
            "over_allowance" -> Failure.OverAllowance
            "over_day" -> Failure.OverDay
            "too_many_requests" -> Failure.RateLimited
            "timeout" -> Failure.Timeout
            "unreachable" -> Failure.Offline
            "refused" -> {
                // As if the service had answered the app itself.
                answer.close()
                return answer.newBuilder().code(told["status"].int ?: 502).body(told["detail"].str.orEmpty().toResponseBody(null)).build()
            }
            else -> {
                // A path, a method or a parameter the site does not know: the app and the site are not of the same day.
                if (answer.code != 404 && answer.code != 405 && told["error"].str != "unknown_parameter") return answer
                // What was asked stays out of the log, unless the app is being worked on.
                log("the site has no rule for ${request.method} ${door.id}/${if (BuildConfig.DEBUG) path else path.substringBefore('/')}")
                Failure.BadRequest
            }
        }
        answer.close()
        throw ServiceException(failure, door.label)
    }

    private fun said(answer: Response): JsonElement? = try {
        Http.JSON.parseToJsonElement(answer.peekBody(MAX_SAID).string())
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun stands(request: Request): Boolean =
        (0 until request.url.querySize).any { request.url.queryParameterValue(it) == KEY } || request.headers.any { (_, value) -> value == KEY || value == "Bearer $KEY" }

    /** The pictures an answer names are fetched by the site as well (`/api/photo/…`): here they are given its whole address. */
    private fun led(answer: Response): Response {
        val body = answer.body ?: return answer
        return answer.newBuilder().body(body.string().replace("\"$PHOTO", "\"$site$PHOTO").toResponseBody(body.contentType())).build()
    }

    /** The address of tiles the map fetches by itself, `{z}/{x}/{y}` and all, as the site answers it. */
    fun tiles(address: String): String {
        val rest = address.substringAfter("://")
        val (door, path) = behind(rest.substringBefore('/'), rest.substringAfter('/').substringBefore('?')) ?: return address
        val query = rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() && it.substringBefore('=').lowercase() !in KEYS }
        return "$site/api/maps/${door.id}/$path" + if (query.isEmpty()) "" else "?" + query.joinToString("&")
    }

    companion object {
        /** What a service is given in place of its key, which is at the site: it never leaves the phone. */
        const val KEY = "kept-at-the-site"
        private const val PHOTO = "/api/photo/"
        private const val MAX_SAID = 16L * 1024

        /** The parameters and the headers a key travels in. */
        private val KEYS = setOf("access_token", "apikey", "key", "token")
        private val HEADERS = listOf("Authorization", "X-API-Key", "X-Esri-Authorization", "TomTom-Api-Key")

        /** What is asked of Mapbox through the site; its map and what the phone keeps of it are asked of Mapbox itself. */
        private val MAPBOX = listOf("search/", "places/", "directions/", "isochrone/", "v4/")
        private val HERE_TILE = Regex("v2/vectortiles/base/mc/(.+)/omv")
        private const val ESRI = "arcgis/rest/services/"

        /** The door an address of a service is behind, and the path the site knows it by; null when it is asked as it is. */
        internal fun behind(host: String, path: String): Pair<Door, String>? = when (host) {
            "api.mapbox.com" -> path.takeIf { p -> MAPBOX.any(p::startsWith) }?.let { Door.Mapbox to it }
            "router.hereapi.com" -> when (path) {
                "v8/routes" -> Door.Here to "routes"
                "v8/import" -> Door.Here to "import"
                else -> null
            }
            "transit.router.hereapi.com" -> if (path == "v8/routes") Door.Here to "transit" else null
            "vector.hereapi.com" -> HERE_TILE.matchEntire(path)?.let { Door.Here to "omv/${it.groupValues[1]}" }
            "maps.hereapi.com" -> after(path, "v3/base/mc/")?.let { Door.Here to "base/$it" }
            "api.tomtom.com" -> Door.TomTom to path
            "geocode-api.arcgis.com" -> after(path, "${ESRI}World/GeocodeServer/")?.let { Door.Esri to it }
            "route-api.arcgis.com" -> if (path == "${ESRI}World/Route/NAServer/Route_World/solve") Door.Esri to "solve" else null
            "elevation-api.arcgis.com" -> after(path, "${ESRI}elevation-service/v1/elevation/")?.let { Door.Esri to it }
            "basemapstyles-api.arcgis.com" -> after(path, "${ESRI}styles/v2/styles/arcgis/")?.let { Door.Esri to "style/$it" }
            "basemaps-api.arcgis.com", "ibasemaps-api.arcgis.com" -> Door.Esri to "${host.substringBefore('.')}/$path"
            "dataservice.accuweather.com" -> Door.AccuWeather to path
            "api.x.ai" -> Door.Grok to path
            "api.yelp.com" -> after(path, "v3/")?.let { Door.Yelp to it }
            "terra.tripadvisor.com" -> after(path, "api/locations/")?.let { Door.Tripadvisor to it }
            // autosuggest.search.hereapi.com/v1/autosuggest and its like: HERE says the name twice, the site once.
            else -> host.removeSuffix(".search.hereapi.com").takeIf { it != host && path == "v1/$it" }?.let { Door.Here to it }
        }

        private fun after(path: String, start: String): String? = path.takeIf { it.startsWith(start) }?.removePrefix(start)

        /** The answers that name pictures: the places of Mapbox and of Yelp. */
        private fun pictures(door: Door, path: String): Boolean =
            door == Door.Yelp || door == Door.Mapbox && (path.startsWith("search/searchbox/v1/retrieve/") || path.startsWith("places/v1/details/retrieve/"))
    }
}

/** What the site has taken of a service this month, and what it lets itself take. */
data class Taken(val product: Product, val used: Int, val cap: Int?)

/**
 * What the site says of itself: the services it has a key for, and what it has taken of each. The app's services are
 * made when it starts, so what the site said is kept until the next time: what depends on a service it does not list
 * is then not shown. Before it has said anything, all are tried; once it has, one it does not list is no longer asked.
 */
class Site(private val http: Http, private val doors: Doors, private val prefs: SharedPreferences?, private val clock: () -> Long = System::currentTimeMillis) {
    val host: String get() = doors.host

    /** The services the site had a key for when it last said. */
    val has: Set<Door> = prefs?.getString(HAS, null)?.split(',')?.mapNotNull(Door::of)?.toSet().also { doors.open = it } ?: Door.entries.toSet()

    /** Asks which services it has a key for. Once a day: that seldom changes, and the site is everyone's. */
    suspend fun ask() {
        if (clock() - (prefs?.getLong(ASKED, 0) ?: 0) in 0 until DAY_MS) return
        val services = http.json(host, Http.get("${doors.site}/api/v1/services"))["services"] as? JsonArray ?: throw ServiceException(Failure.BadAnswer, host)
        val said = services.mapNotNull { it.str?.let(Door::of) }
        doors.open = said.toSet()
        prefs?.edit()?.putString(HAS, said.joinToString(",") { it.id })?.putLong(ASKED, clock())?.apply()
    }

    /** What it has taken of each service, as it counts it: by the names of [Product]. */
    suspend fun taken(): List<Taken> = http.json(host, Http.get("${doors.site}/api/v1/usage"))["products"].list.mapNotNull { p ->
        val product = Product.entries.firstOrNull { it.name == p["product"].str } ?: return@mapNotNull null
        Taken(product, p["used"].int ?: 0, p["cap"].int)
    }

    private companion object {
        const val HAS = "has"
        const val ASKED = "asked"
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
