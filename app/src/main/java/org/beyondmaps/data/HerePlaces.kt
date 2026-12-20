package org.beyondmaps.data

import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.Address
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Category
import org.beyondmaps.core.DayTime
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.OpeningHours
import org.beyondmaps.core.Period
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.calm
import org.beyondmaps.core.countryCode
import java.util.Locale

/** HERE Geocoding and Search v7. */
class HerePlaces(private val http: Http, private val quota: Quota, private val key: String, private val language: () -> String) : PlaceService {
    override val service = Service.Here
    override val available get() = key.isNotEmpty()

    private suspend fun items(product: Product, host: String, path: String, query: Map<String, String?>): List<JsonElement> {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(product)
        return http.json(NAME, Http.get("https://$host.search.hereapi.com/v1/$path", query + mapOf("lang" to language(), "apiKey" to key)), key)["items"].list
    }

    private fun circle(center: LatLon, radiusM: Double) = String.format(Locale.ROOT, "circle:%s;r=%.0f", center.latLon(), radiusM.coerceIn(1.0, 250_000.0))

    /** A position or an area, and only one of them, as HERE requires. */
    private fun where(near: LatLon?, within: Bounds?): Map<String, String> = when {
        within != null -> mapOf("in" to "bbox:${within.box()}")
        near != null -> mapOf("at" to near.latLon())
        else -> mapOf("in" to "bbox:-180,-85,180,85")
    }

    override suspend fun search(text: String, near: LatLon?, within: Bounds?, limit: Int): List<Place> =
        items(Product.HereSearch, "discover", "discover", where(near, within) + mapOf("q" to text.take(200), "limit" to "${limit.coerceIn(1, 100)}")).mapNotNull(::place)

    /** While typing. Brands and categories come as a text to search for. */
    suspend fun suggest(text: String, near: LatLon?): List<Pair<String, Place?>> =
        items(Product.HereSuggest, "autosuggest", "autosuggest", where(near, null) + mapOf("q" to text.take(200), "limit" to "8", "show" to "details"))
            .mapNotNull { item -> place(item)?.let { it.name to it } ?: item["title"].str?.let { it to null } }

    override suspend fun category(category: Category, name: String, center: LatLon, radiusM: Double, limit: Int): List<Place> =
        items(Product.HereSearch, "browse", "browse", mapOf(
            "at" to center.latLon(), "in" to circle(center, radiusM), "categories" to category.here, "limit" to "${limit.coerceIn(1, 100)}",
        )).mapNotNull(::place)

    override suspend fun lookup(name: String, at: LatLon): List<Place> =
        items(Product.HereSearch, "discover", "discover", mapOf("q" to name, "in" to circle(at, 400.0), "limit" to "5")).mapNotNull(::place)

    override suspend fun reverse(at: LatLon): Place? =
        items(Product.HereGeocoding, "revgeocode", "revgeocode", mapOf("at" to at.latLon(), "limit" to "1")).firstNotNullOfOrNull(::place)

    companion object {
        const val NAME = "HERE"

        internal fun place(item: JsonElement): Place? {
            val title = item["title"].str ?: return null
            val position = LatLon.of(item["position"]["lat"].num, item["position"]["lng"].num) ?: return null
            val address = item["address"]
            val label = address["label"].str
            val categories = item["categories"].list.sortedByDescending { it["primary"].bool }
            val kind = when (item["resultType"].str) {
                "place" -> categories.firstNotNullOfOrNull { it["id"].str }?.let(Kinds::here) ?: Kind.Place
                "houseNumber", "addressBlock" -> Kind.Address
                "street", "intersection" -> Kind.Street
                "locality", "administrativeArea", "postalCodePoint" -> Kind.Area
                else -> return null
            }
            val contacts = item["contacts"].list.firstOrNull()
            // The street address is the first part of the label, in the order of the country; a place's label starts with its name.
            val rest = if (!kind.isAddress) label?.removePrefix("$title, ") else label
            val line = when (kind) {
                Kind.Address, Kind.Street -> label?.substringBefore(", ")
                Kind.Area -> null
                else -> if (address["street"].str != null) rest?.substringBefore(", ") else null
            }
            return Place(
                // A town comes with everything it is in: `Cassis, Provence-Alpes-Côte d'Azur, France`.
                name = when (kind) {
                    Kind.Address, Kind.Street -> line ?: title
                    Kind.Area -> title.substringBefore(", ")
                    else -> title.calm()
                },
                position = position,
                kind = kind,
                service = Service.Here,
                sourceId = item["id"].str,
                address = Address(
                    line = line,
                    number = address["houseNumber"].str,
                    street = address["street"].str,
                    neighborhood = address["district"].str ?: address["subdistrict"].str,
                    postcode = address["postalCode"].str,
                    city = address["city"].str,
                    district = address["county"].str,
                    region = address["state"].str,
                    country = address["countryName"].str,
                    countryCode = countryCode(address["countryCode"].str),
                ),
                fullAddress = rest,
                category = item["foodTypes"].list.firstOrNull { it["primary"].bool }["name"].str?.takeIf { kind == Kind.Food } ?: categories.firstOrNull()["name"].str,
                brand = item["chains"][0]["name"].str,
                phone = contacts["phone"][0]["value"].str ?: contacts["mobile"][0]["value"].str,
                website = contacts["www"].list.mapNotNull { it["value"].str }.let { all -> all.firstOrNull { "facebook.com" !in it } ?: all.firstOrNull() },
                email = contacts["email"][0]["value"].str,
                hours = hours(item["openingHours"][0]["structured"].list),
                entrance = item["access"][0].let { LatLon.of(it["lat"].num, it["lng"].num) },
            )
        }

        private val DAYS = listOf("SU", "MO", "TU", "WE", "TH", "FR", "SA")

        /** `{start: T073000, duration: PT11H, recurrence: FREQ:DAILY;BYDAY:MO,TU}` */
        internal fun hours(openings: List<JsonElement>): OpeningHours? {
            val periods = ArrayList<Period>()
            var always = 0
            for (o in openings) {
                val start = o["start"].str?.removePrefix("T")?.takeIf { it.length >= 4 && it.take(4).all(Char::isDigit) } ?: continue
                val minute = start.take(2).toInt() * 60 + start.substring(2, 4).toInt()
                val duration = Regex("^PT(?:(\\d+)H)?(?:(\\d+)M)?(?:\\d+S)?$").find(o["duration"].str.orEmpty())?.destructured ?: continue
                val length = (duration.component1().toIntOrNull() ?: 0) * 60 + (duration.component2().toIntOrNull() ?: 0)
                if (length !in 1..DayTime.WEEK) continue
                val days = o["recurrence"].str.orEmpty().split(';').firstOrNull { it.trim().startsWith("BYDAY:") }
                    ?.trim()?.removePrefix("BYDAY:")?.split(',')?.mapNotNull { d -> DAYS.indexOf(d.trim()).takeIf { it >= 0 } } ?: (0..6).toList()
                if (minute == 0 && length >= DayTime.DAY && days.size == 7) always++
                for (day in days) {
                    val open = DayTime.fromSunday(day, 0, minute)
                    val end = minute + length
                    periods += Period(open, DayTime((open.day - 1 + end / DayTime.DAY) % 7 + 1, end % DayTime.DAY))
                }
            }
            return if (always > 0 && always == openings.size) OpeningHours.ALWAYS else OpeningHours.ofOrNull(periods)
        }
    }
}
