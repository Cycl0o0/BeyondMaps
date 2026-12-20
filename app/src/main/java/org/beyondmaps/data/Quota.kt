package org.beyondmaps.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.beyondmaps.BuildConfig
import java.time.YearMonth

/**
 * What the services count and bill, with what they give free each month (their price lists of December 2026). Null: not
 * metered.
 */
enum class Product(val source: String, val label: String, val free: Int?, /** The allowance is given once, not each month. */ val once: Boolean = false, /** What was used of it outside of this counter. */ val before: Int = 0) {
    MapboxSearch("Mapbox", "Search", 50_000),
    MapboxGeocoding("Mapbox", "Addresses", 100_000),
    MapboxDetails("Mapbox", "Place details", 1_000),
    MapboxRatings("Mapbox", "Ratings", 500),
    MapboxDirections("Mapbox", "Routes", 100_000),
    MapboxIsochrone("Mapbox", "Reach", 100_000),
    MapboxAround("Mapbox", "Around a point", 100_000),
    /** The tiles of its places, read apart from the map's own (MapPlaces). */
    MapboxTiles("Mapbox", "Map tiles", 200_000),
    HereSuggest("HERE", "Suggestions", 5_000),
    HereSearch("HERE", "Search", 5_000),
    HereGeocoding("HERE", "Addresses", 30_000),
    HereRoutes("HERE", "Routes with traffic", 5_000),
    HereRoutesNoTraffic("HERE", "Routes on foot and by bike", 30_000),
    HereTransit("HERE", "Public transport", 5_000),
    HereImport("HERE", "Tolls and limits", 2_500),
    HereTiles("HERE", "Map tiles", 30_000),
    TomTomSearch("TomTom", "Search", 5_000),
    TomTomGeocoding("TomTom", "Addresses", 20_000),
    TomTomRoutes("TomTom", "Routes", 20_000),
    TomTomIncidents("TomTom", "Incidents", 2_500),
    TomTomTiles("TomTom", "Map tiles", 200_000),
    TomTomTraffic("TomTom", "Traffic tiles", 200_000),
    EsriGeocoding("Esri", "Search and addresses", 20_000),
    EsriRoutes("Esri", "Routes", 20_000),
    EsriElevation("Esri", "Elevation points", 50_000),
    EsriTiles("Esri", "Map tiles", 2_000_000),
    /**
     * Places and reviews returned: a thousand are free for the life of the account. What a key has already given elsewhere
     * is told to the build (`tripadvisor.spent` in local.properties). The web version counts its own by itself: the two
     * together may go past the thousand.
     */
    TripadvisorContent("Tripadvisor", "Reviews", 1_000, once = true, before = BuildConfig.TRIPADVISOR_SPENT),

    /** 500 a day, after which Yelp stops answering until the next one. */
    YelpReviews("Yelp", "Reviews", 15_000),

    /** What its smallest plan holds each month (2 $), and what its trial of two weeks gives: 500 a day. Past it, the plan bills each thousand. */
    AccuWeather("AccuWeather", "Weather", 15_000),
    Transitous("Transitous", "Public transport", null),

    /** Each answer of the assistant, paid by the token: counted, without an allowance. */
    Grok("xAI", "Assistant", null),
    Valhalla("Valhalla", "Routes", null),

    /** The plans inside buildings, run by volunteers: counted, without an allowance. */
    Overpass("OpenStreetMap", "Indoor plans", null),
}

/**
 * Counts the requests of the month on the phone, and stops a service shortly before its free allowance ends, so that
 * the app never causes a bill. The other services then answer alone.
 */
class Quota(private val prefs: SharedPreferences?, private val month: () -> YearMonth = YearMonth::now) {
    private val _used = MutableStateFlow(load())

    /** Requests of this month, by product. */
    val used: StateFlow<Map<Product, Int>> = _used.asStateFlow()

    /** Off: requests go on past the free allowance, and are billed. */
    @Volatile
    var stayFree: Boolean = true

    private var current: YearMonth = month()

    private fun load(): Map<Product, Int> = Product.entries.associateWith { it.before + (prefs?.getInt(key(it, month()), 0) ?: 0) }

    /** Gives back answers that were counted before they were asked for, and did not come. */
    @Synchronized
    fun refund(product: Product, n: Int) {
        if (n <= 0) return
        count(product, ((_used.value[product] ?: 0) - n).coerceAtLeast(product.before), current)
    }

    private fun key(product: Product, month: YearMonth) = if (product.once) "once.${product.name}" else "$month.${product.name}"

    fun allows(product: Product, n: Int = 1): Boolean {
        val free = product.free ?: return true
        return !stayFree || (_used.value[product] ?: 0) + n <= free * 95 / 100
    }

    /** What is left of a free allowance before the app stops asking. */
    fun left(product: Product): Int = product.free?.let { (it * 95 / 100 - (_used.value[product] ?: 0)).coerceAtLeast(0) } ?: Int.MAX_VALUE

    /** Counts [n] requests about to be sent; throws when they would leave the free allowance. */
    @Synchronized
    fun spend(product: Product, n: Int = 1) {
        val now = month()
        if (now != current) {
            current = now
            _used.value = load()
        }
        if (!allows(product, n)) throw ServiceException(Failure.OverAllowance, product.source, product.label)
        count(product, (_used.value[product] ?: 0) + n, now)
    }

    private fun count(product: Product, total: Int, month: YearMonth) {
        _used.value += product to total
        prefs?.edit()?.putInt(key(product, month), total - product.before)?.apply()
    }
}
