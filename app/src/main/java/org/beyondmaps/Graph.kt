package org.beyondmaps

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import com.mapbox.common.HttpRequest
import com.mapbox.common.HttpRequestOrResponse
import com.mapbox.common.HttpResponse
import com.mapbox.common.HttpServiceFactory
import com.mapbox.common.HttpServiceInterceptorInterface
import com.mapbox.common.HttpServiceInterceptorRequestContinuation
import com.mapbox.common.HttpServiceInterceptorResponseContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.beyondmaps.core.Format
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Service
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Units
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Door
import org.beyondmaps.data.Doors
import org.beyondmaps.data.EsriPlaces
import org.beyondmaps.data.EsriRouting
import org.beyondmaps.data.Grok
import org.beyondmaps.data.HerePlaces
import org.beyondmaps.data.HereRouting
import org.beyondmaps.data.History
import org.beyondmaps.data.Http
import org.beyondmaps.data.ImageLoader
import org.beyondmaps.data.MapboxDirections
import org.beyondmaps.data.MapboxPlaces
import org.beyondmaps.data.Network
import org.beyondmaps.data.OwnKeys
import org.beyondmaps.data.PlaceRepository
import org.beyondmaps.data.PointLookup
import org.beyondmaps.data.Product
import org.beyondmaps.data.Quota
import org.beyondmaps.data.ReachFinder
import org.beyondmaps.data.Recents
import org.beyondmaps.data.Reviews
import org.beyondmaps.data.RouteRepository
import org.beyondmaps.data.RouteRequest
import org.beyondmaps.data.SavedPlaces
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.SettingsStore
import org.beyondmaps.data.Site
import org.beyondmaps.data.Terrain
import org.beyondmaps.data.Timing
import org.beyondmaps.data.TomTomPlaces
import org.beyondmaps.data.TomTomRouting
import org.beyondmaps.data.TrafficIncidents
import org.beyondmaps.data.Transitous
import org.beyondmaps.data.ValhallaRouting
import org.beyondmaps.guidance.Conductor
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.history.Days
import org.beyondmaps.history.Need
import org.beyondmaps.history.Recorder
import org.beyondmaps.live.Accounts
import org.beyondmaps.live.MapPicture
import org.beyondmaps.live.Pairings
import org.beyondmaps.live.Presence
import org.beyondmaps.live.Relay
import org.beyondmaps.live.Shares
import org.beyondmaps.live.Vault
import org.beyondmaps.location.LocationSource
import org.beyondmaps.map.BaseStyles
import org.beyondmaps.map.Keys
import org.beyondmaps.map.Offline
import org.beyondmaps.palette.Palette
import org.beyondmaps.palette.Palettes
import org.beyondmaps.palette.Shades
import org.beyondmaps.widget.PositionWidget
import java.util.Locale

/** Everything that lives as long as the app. */
class Graph(val context: Context, /** The person's own keys, as they were kept when the app started. */ typed: Map<Door, String> = emptyMap()) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The site that asks the services in the app's place, when the build names one (`relay` in local.properties). */
    val doors: Doors? = BuildConfig.RELAY.takeIf { it.isNotEmpty() }?.let { Doors(it) }
    val settings = SettingsStore(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
    val quota = Quota(context.getSharedPreferences("quota", Context.MODE_PRIVATE))
    val http = Http(doors?.let { Http.defaultClient().newBuilder().addInterceptor(it).build() } ?: Http.defaultClient())

    /** What that site says of itself: the services it has a key for, and what it has taken of each. */
    val site: Site? = doors?.let { Site(http, it, context.getSharedPreferences("site", Context.MODE_PRIVATE)) }

    /** Where the person types keys of their own: in a build that asks the services itself. */
    val ownKeys: OwnKeys? = if (doors == null) OwnKeys(context.getSharedPreferences(OwnKeys.FILE, Context.MODE_PRIVATE)) else null

    /**
     * What each service is asked with: the person's own key, else the build's. Through a site, a word in its place for
     * the services the site has a key for: it never leaves the phone.
     */
    private val held: Map<Door, String> = Door.entries.associateWith { door ->
        if (site != null) return@associateWith if (door in site.has) Doors.KEY else ""
        typed[door] ?: when (door) {
            Door.Mapbox -> BuildConfig.MAPBOX_TOKEN
            Door.Here -> BuildConfig.HERE_KEY
            Door.TomTom -> BuildConfig.TOMTOM_KEY
            Door.Esri -> BuildConfig.ESRI_KEY
            Door.Yelp -> BuildConfig.YELP_KEY
            Door.Tripadvisor -> BuildConfig.TRIPADVISOR_KEY
            Door.AccuWeather -> BuildConfig.ACCUWEATHER_KEY
            Door.Grok -> BuildConfig.GROK_KEY
        }
    }

    /** Whether a service can be asked: it has a key, here or at the site. */
    fun has(door: Door): Boolean = key(door).isNotEmpty()

    private fun key(door: Door): String = held.getValue(door)

    /** The keys of the maps. Mapbox's map is drawn by the phone itself, through a site too: with the token of the build. */
    val keys = Keys(typed[Door.Mapbox] ?: BuildConfig.MAPBOX_TOKEN, key(Door.Here), key(Door.TomTom), key(Door.Esri))

    /** The base maps this build offers (`maps` in local.properties). */
    private val offered: List<BaseMap> = BuildConfig.MAPS.split(',').mapNotNull { name -> BaseMap.entries.firstOrNull { it.name == name } }.ifEmpty { BaseMap.entries }
    val network = Network(context, scope)
    val images = ImageLoader()
    val location = LocationSource(context)
    val saved = SavedPlaces(context.filesDir, scope)
    val portrait = org.beyondmaps.data.Portrait(context)
    val recents = Recents(context.filesDir, scope)
    val words = Words(context)

    /** The app speaks English and French; the services are asked for the same. */
    fun language(): String = if (context.resources.configuration.locales[0].language == "fr") "fr" else "en"

    val locale: Locale get() = context.resources.configuration.locales[0]
    val format: Format get() = Format(settings.state.value.units, locale)

    private val mapbox = MapboxPlaces(http, quota, key(Door.Mapbox), ::language)
    val places = PlaceRepository(
        mapbox,
        HerePlaces(http, quota, keys.here, ::language),
        TomTomPlaces(http, quota, keys.tomtom, ::language),
        EsriPlaces(http, quota, keys.esri, ::language),
    )
    val transit = Transitous(http, quota, { words }, ::language)
    val indoor = org.beyondmaps.data.IndoorPlans(http, quota)
    val routes = RouteRepository(
        MapboxDirections(http, quota, key(Door.Mapbox)),
        HereRouting(http, quota, keys.here),
        TomTomRouting(http, quota, keys.tomtom),
        EsriRouting(http, quota, keys.esri),
        ValhallaRouting(http, quota),
        transit,
        { words },
    )
    /** The assistant's words: a client of its own, for answers written over several seconds. */
    val grok = Grok(Http(http.client.newBuilder().readTimeout(40, java.util.concurrent.TimeUnit.SECONDS).callTimeout(120, java.util.concurrent.TimeUnit.SECONDS).build()), key(Door.Grok), quota)
    val reviews = Reviews(http, quota, key(Door.Tripadvisor), key(Door.Yelp), context.getSharedPreferences("tripadvisor", Context.MODE_PRIVATE), ::language)
    val reach = ReachFinder(http, quota, key(Door.Mapbox), transit)
    val terrain = Terrain(http, quota, keys.esri)
    val weather = org.beyondmaps.data.Weather(http, quota, key(Door.AccuWeather), ::language, { settings.state.value.units == Units.Imperial }, context.getSharedPreferences("weather", Context.MODE_PRIVATE))
    val points = PointLookup(http, quota, key(Door.Mapbox), keys.here, keys.tomtom, keys.esri, terrain, ::language)
    val mapPlaces = org.beyondmaps.data.MapPlaces(http, quota, key(Door.Mapbox), keys.here, keys.tomtom, keys.esri, ::language, java.io.File(context.cacheDir, "places"))
    val incidents = TrafficIncidents(http, quota, keys.tomtom, ::language)
    val styles = BaseStyles(http, keys, ::language, { name -> context.assets.open(name).use { it.readBytes().decodeToString() } }, offered, context.filesDir)

    // What is kept for the days without a network is Mapbox's map: nothing of it in a build that does not offer it.
    val offline = Offline(context, context.getSharedPreferences("offline", Context.MODE_PRIVATE), scope, http, if (BaseMap.Mapbox in offered) keys.mapbox else "", network) { settings.state.value }
    val conductor = Conductor(this)
    val watch = org.beyondmaps.watch.Watch(this)
    val history = History(context)

    // The position with the app closed, and those it is shared with.
    internal val relay = Relay(http)
    val accounts = Accounts(relay, context.getSharedPreferences("account", Context.MODE_PRIVATE), Build.MODEL)
    val shares = Shares(context, context.filesDir, scope, relay, accounts) { settings.state.value }
    val vault = Vault(relay, accounts, saved, shares, { settings.state.value }, scope)
    val pairings = Pairings(relay, context.getSharedPreferences("pairings", Context.MODE_PRIVATE), saved.all, saved::take, Build.MODEL, scope)
    val presence = Presence(context.getSharedPreferences("presence", Context.MODE_PRIVATE), scope, saved.items, { settings.state.value.live || shares.running.isNotEmpty() || PositionWidget.placed }, { places.addressBy(it, Service.Mapbox) })
    val recorder = Recorder(context, history, scope, { settings.state.value.takeIf { it.history }?.historyDetail }, ::need, location::accept)
    val pictures = MapPicture(context, styles.starts)

    /** The address of tiles the map fetches by itself: the site's, for a build that asks through one. */
    fun tiles(address: String): String = doors?.tiles(address) ?: address

    /** A way between places, as the person travels: what they avoid, their language and their units. */
    fun request(stops: List<LatLon>, mode: TravelMode, timing: Timing = Timing.Now): RouteRequest = settings.state.value.let { s ->
        RouteRequest(stops = stops, mode = mode, avoid = s.avoid, timing = timing, language = language(), imperial = s.units == Units.Imperial)
    }

    /** The system is in its night colors: those of the notifications and the widget. */
    val night: Boolean get() = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** The theme that was chosen, and its colors as the system is now: by day or by night. */
    val palette: Palette get() = Palettes.of(settings.state.value.palette)
    val shades: Shades get() = palette.shades(night)

    /** Something needs the position with the app closed. */
    val followed: Boolean get() = settings.state.value.let { it.history || it.live } || shares.items.value.any { it.ended == null }

    fun need(): Need = if (shares.watched) Need.Watched else if (settings.state.value.live || shares.running.any { !it.own }) Need.Sight else Need.History
    val days = Days(this)

    init {
        // Through a site, the site counts and refuses: the phone stops nothing.
        scope.launch { settings.state.collect { quota.stayFree = it.stayFree && site == null } }
        site?.let { site ->
            scope.launch {
                while (true) {
                    try {
                        site.ask()
                    } catch (e: ServiceException) {
                        // Without an answer, the app goes by what the site said before.
                    }
                    delay(6 * 60 * 60 * 1000L)
                }
            }
        }
        scope.launch { location.fix.filterNotNull().collect(presence::take) }
        PositionWidget.begin(context)
        scope.launch {
            var before: Guidance? = null
            conductor.state.collect { g ->
                if (g == null) before?.takeIf { !it.preview }?.let { b -> launch { shares.endTrips(b.phase == Phase.Arrived) } }
                before = g
            }
        }
        // The tiles the renderer fetches from the other services count in their allowances too.
        HttpServiceFactory.setHttpServiceInterceptor(object : HttpServiceInterceptorInterface {
            override fun onRequest(request: HttpRequest, continuation: HttpServiceInterceptorRequestContinuation) {
                val product = when {
                    "vector.hereapi.com" in request.url || "maps.hereapi.com" in request.url -> Product.HereTiles
                    "api.tomtom.com" in request.url -> if ("/traffic/" in request.url) Product.TomTomTraffic else if ("/tile/" in request.url) Product.TomTomTiles else null
                    "arcgis.com" in request.url && "/tile/" in request.url -> Product.EsriTiles
                    else -> null
                }
                val sent = try {
                    if (product != null) quota.spend(product)
                    request
                } catch (e: ServiceException) {
                    // Sent nowhere: the map keeps what it has.
                    request.toBuilder().url("https://allowance.invalid/").build()
                }
                continuation.run(HttpRequestOrResponse(sent))
            }

            override fun onResponse(response: HttpResponse, continuation: HttpServiceInterceptorResponseContinuation) = continuation.run(response)
        })
    }
}
