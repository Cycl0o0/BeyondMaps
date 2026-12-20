package org.beyondmaps.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.beyondmaps.core.Address
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Category
import org.beyondmaps.core.DayTime
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.OpeningHours
import org.beyondmaps.core.Period
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.calm
import org.beyondmaps.core.countryCode
import java.util.UUID

/** Finding places with one of the four services. Every answer comes in the app's own terms. */
interface PlaceService {
    val service: Service
    val available: Boolean

    /** Free text: names, addresses, towns; near a point, or inside an area. */
    suspend fun search(text: String, near: LatLon?, within: Bounds?, limit: Int): List<Place>

    /** Places of a category in a circle. [name] is the category in the person's language, for services without it. */
    suspend fun category(category: Category, name: String, center: LatLon, radiusM: Double, limit: Int): List<Place>

    /** What the service knows by this name right here. */
    suspend fun lookup(name: String, at: LatLon): List<Place>

    /** The address at a point. */
    suspend fun reverse(at: LatLon): Place?
}

/** Details only Mapbox's place records hold. */
data class PlaceExtras(
    val photos: List<String> = emptyList(),
    val rating: Double? = null,
    /** Attributes that are true of the place: `feature_outdoor_seating`, `lgbtq_friendly`… */
    val attributes: Set<String> = emptySet(),
    /** How busy it usually is, 0–100 for each hour, by day (1 = Monday). */
    val busy: Map<Int, List<Int>> = emptyMap(),
    val closedForGood: Boolean = false,
)

/** Mapbox: Search Box, Geocoding v6 and the Places records. */
class MapboxPlaces(private val http: Http, private val quota: Quota, private val token: String, private val language: () -> String) : PlaceService {
    override val service = Service.Mapbox
    override val available get() = token.isNotEmpty()

    private suspend fun get(product: Product, path: String, query: Map<String, String?>): JsonElement {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(product)
        return http.json(NAME, Http.get(BASE + path, query + ("access_token" to token)), token)
    }

    override suspend fun search(text: String, near: LatLon?, within: Bounds?, limit: Int): List<Place> = forward(text, near, within, limit, null)

    private suspend fun forward(text: String, near: LatLon?, within: Bounds?, limit: Int, types: String?, typing: Boolean = false): List<Place> =
        get(Product.MapboxSearch, "/search/searchbox/v1/forward", mapOf(
            "q" to text.take(MAX_QUERY), "language" to language(), "limit" to "${limit.coerceIn(1, 10)}",
            "proximity" to near?.lonLat(), "bbox" to within?.box(), "types" to types,
            "auto_complete" to if (typing) "true" else null,
        ))["features"].list.mapNotNull(::place)

    /** While typing: businesses and stations from Search Box, addresses and towns from Geocoding. */
    suspend fun suggestPlaces(text: String, near: LatLon?): List<Place> = forward(text, near, null, 6, "poi", typing = true)

    suspend fun suggestAddresses(text: String, near: LatLon?): List<Place> =
        get(Product.MapboxGeocoding, "/search/geocode/v6/forward", mapOf(
            "q" to text.take(MAX_QUERY), "language" to language(), "limit" to "5", "autocomplete" to "true", "proximity" to near?.lonLat(),
        ))["features"].list.mapNotNull(::place)

    override suspend fun category(category: Category, name: String, center: LatLon, radiusM: Double, limit: Int): List<Place> =
        get(Product.MapboxSearch, "/search/searchbox/v1/category/${category.mapbox}", mapOf(
            "language" to language(), "limit" to "${limit.coerceIn(1, 25)}", "proximity" to center.lonLat(),
            "bbox" to Geodesy.boundsAround(center, radiusM).box(),
        ))["features"].list.mapNotNull(::place).map { if (it.kind == Kind.Place) it.copy(kind = category.kind) else it }

    override suspend fun lookup(name: String, at: LatLon): List<Place> = forward(name, at, Geodesy.boundsAround(at, 400.0), 5, "poi")

    override suspend fun reverse(at: LatLon): Place? =
        get(Product.MapboxGeocoding, "/search/geocode/v6/reverse", mapOf("longitude" to "${at.lon}", "latitude" to "${at.lat}", "language" to language()))["features"]
            .list.firstNotNullOfOrNull(::place)

    /** The photos, attributes and usual crowds of a place found by [lookup] or [search]. */
    suspend fun extras(id: String): PlaceExtras {
        val record = get(Product.MapboxDetails, "/places/v1/details/retrieve/$id", mapOf("language" to language()))
        val scores = record["telemetry"]["activity_score"]
        return PlaceExtras(
            photos = record["photos"].list.mapNotNull { it["url"].str }.filter { it.startsWith("https://") }.distinct(),
            attributes = (record["attributes"] as? JsonObject)?.filterValues { it.bool }?.keys.orEmpty(),
            busy = DAYS.mapIndexedNotNull { i, day ->
                scores[day].list.mapNotNull { it.int }.takeIf { it.size == 24 && it.any { v -> v > 0 } }?.let { i + 1 to it }
            }.toMap(),
            closedForGood = record["permanently_closed"].bool,
        )
    }

    /** The rating, and photos when the record had none. Each call is a search session, of which 500 a month are free. */
    suspend fun rating(id: String): PlaceExtras {
        val metadata = get(Product.MapboxRatings, "/search/searchbox/v1/retrieve/$id", mapOf(
            "language" to language(), "session_token" to UUID.randomUUID().toString(), "attribute_sets" to "photos,visit,venue",
        ))["features"][0]["properties"]["metadata"]
        return PlaceExtras(
            photos = metadata["photos"].list.mapNotNull { it["url"].str }.filter { it.startsWith("https://") }.distinct(),
            rating = metadata["rating"].num?.takeIf { it in 0.5..5.0 },
        )
    }

    companion object {
        const val NAME = "Mapbox"
        const val BASE = "https://api.mapbox.com"
        private const val MAX_QUERY = 200
        private val DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

        internal fun place(feature: JsonElement): Place? {
            val p = feature["properties"]
            val name = p["name"].str ?: return null
            val position = LatLon.of(p["coordinates"]["latitude"].num, p["coordinates"]["longitude"].num)
                ?: feature["geometry"]["coordinates"].lonLat ?: return null
            val context = p["context"]
            val ids = p["poi_category_ids"].list.mapNotNull { it.str }
            val names = p["poi_category"].list.mapNotNull { it.str }
            val metadata = p["metadata"]
            val kind = when (p["feature_type"].str) {
                "poi" -> Kinds.mapbox(ids.filter { it !in Kinds.MAPBOX_WIDE }.ifEmpty { ids } + listOfNotNull(p["maki"].str))
                "address", "secondary_address" -> Kind.Address
                "street", "block" -> Kind.Street
                else -> Kind.Area
            }
            return Place(
                name = name.calm(),
                position = position,
                kind = kind,
                service = Service.Mapbox,
                sourceId = p["mapbox_id"].str,
                address = Address(
                    line = context["address"]["name"].str ?: name.takeIf { kind == Kind.Address } ?: p["address"].str,
                    number = context["address"]["address_number"].str,
                    street = context["street"]["name"].str ?: context["address"]["street_name"].str,
                    neighborhood = context["neighborhood"]["name"].str,
                    postcode = context["postcode"]["name"].str,
                    city = context["place"]["name"].str ?: context["locality"]["name"].str,
                    district = context["district"]["name"].str,
                    region = context["region"]["name"].str,
                    country = context["country"]["name"].str,
                    countryCode = countryCode(context["country"]["country_code"].str),
                ),
                fullAddress = p["full_address"].str ?: p["place_formatted"].str,
                // The most specific category: the others ("food", "shopping") say little.
                category = if (ids.size == names.size) names.filterIndexed { i, _ -> ids[i] !in Kinds.MAPBOX_WIDE }.firstOrNull() ?: names.lastOrNull() else names.firstOrNull(),
                brand = p["brand"][0].str,
                phone = metadata["phone"].str,
                website = metadata["website"].str,
                email = metadata["email"].str,
                rating = metadata["rating"].num,
                reviews = metadata["review_count"].int,
                price = metadata["price_level"].str,
                hours = hours(metadata["open_hours"]),
                entrance = p["coordinates"]["routable_points"][0].let { LatLon.of(it["latitude"].num, it["longitude"].num) },
            )
        }

        internal fun hours(value: JsonElement?): OpeningHours? {
            fun time(e: JsonElement?): DayTime? {
                val day = e["day"].int?.takeIf { it in 0..6 } ?: return null
                val text = e["time"].str?.takeIf { it.length == 4 && it.all(Char::isDigit) } ?: return null
                return DayTime.fromSunday(day, text.take(2).toInt(), text.drop(2).toInt()).takeIf { it.minute <= DayTime.DAY }
            }
            return OpeningHours.ofOrNull(value["periods"].list.mapNotNull { p ->
                val open = time(p["open"]) ?: return@mapNotNull null
                if (p["close"] == null) Period(open, null) else time(p["close"])?.let { Period(open, it) }
            })
        }
    }
}
