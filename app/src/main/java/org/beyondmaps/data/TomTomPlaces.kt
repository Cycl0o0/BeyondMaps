package org.beyondmaps.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
import java.time.LocalDate

/** TomTom Orbis: Places Search v3 and Reverse Geocoding v2. */
class TomTomPlaces(private val http: Http, private val quota: Quota, private val key: String, private val language: () -> String) : PlaceService {
    override val service = Service.TomTom
    override val available get() = key.isNotEmpty()

    private fun headers(version: Int) = mapOf("TomTom-Api-Key" to key, "TomTom-Api-Version" to "$version", "Accept-Language" to language(), "Attributes" to "results")

    private suspend fun discover(limit: Int, body: JsonObjectBuilder.() -> Unit): List<Place> {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(Product.TomTomSearch)
        val json = buildJsonObject {
            put("maxResults", limit.coerceIn(1, 100))
            body()
        }
        return http.json(NAME, Http.post("$BASE/maps/orbis/places/discover", json, headers = headers(3)), key)["results"].list.mapNotNull(::place)
    }

    private fun JsonObjectBuilder.point(name: String, at: LatLon) = putJsonObject(name) {
        put("type", "point")
        putJsonArray("coordinates") { add(at.lon); add(at.lat) }
    }

    private fun JsonObjectBuilder.circle(center: LatLon, radiusM: Double) = putJsonObject("geometry") {
        put("type", "circle")
        putJsonArray("center") { add(center.lon); add(center.lat) }
        put("radiusInMeters", radiusM.coerceIn(1.0, 1_000_000.0).toInt())
    }

    override suspend fun search(text: String, near: LatLon?, within: Bounds?, limit: Int): List<Place> = discover(limit) {
        put("query", text.take(200))
        near?.let { at ->
            point("origin", at)
            putJsonObject("preferences") { point("geometry", at) }
        }
        within?.let { b ->
            putJsonObject("filters") {
                putJsonObject("geometry") {
                    put("type", "rectangle")
                    putJsonArray("bbox") { add(b.west); add(b.south); add(b.east); add(b.north) }
                }
            }
        }
    }

    override suspend fun category(category: Category, name: String, center: LatLon, radiusM: Double, limit: Int): List<Place> = discover(limit) {
        if (category.tomtom == null) put("query", name)
        point("origin", center)
        putJsonObject("filters") {
            putJsonArray("types") { add("poi") }
            category.tomtom?.let { id -> putJsonArray("poiTypes") { add(id) } }
            circle(center, radiusM)
        }
    }.map { if (category.tomtom == null && it.kind != category.kind) it.copy(kind = category.kind) else it }

    override suspend fun lookup(name: String, at: LatLon): List<Place> = discover(5) {
        put("query", name.take(200))
        point("origin", at)
        putJsonObject("filters") {
            putJsonArray("types") { add("poi") }
            circle(at, 400.0)
        }
    }

    override suspend fun reverse(at: LatLon): Place? {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(Product.TomTomGeocoding)
        return http.json(NAME, Http.get("$BASE/maps/orbis/places/reverseGeocode", mapOf("position" to at.lonLat()), headers(2)), key)["results"]
            .list.firstNotNullOfOrNull(::place)
    }

    companion object {
        const val NAME = "TomTom"
        const val BASE = "https://api.tomtom.com"

        internal fun place(result: JsonElement): Place? {
            val title = result["title"].str ?: return null
            val position = result["position"]["coordinates"].lonLat ?: return null
            val a = result["address"]
            val street = a["street"].str
            val types = result["poiTypes"].list.sortedByDescending { it["role"].str == "preferred" }
            val kind = when (result["type"].str) {
                "poi" -> types.firstOrNull()?.let { Kinds.tomtom(it["id"].str.orEmpty(), it["groupId"].str) } ?: Kind.Place
                // A result found on an unnamed road is called a street or an address without having either.
                "address" -> if (street != null) Kind.Address else Kind.Area
                "street" -> if (street != null) Kind.Street else Kind.Area
                "area" -> Kind.Area
                else -> return null
            }
            val subtitles = result["subtitles"].list.mapNotNull { it.str }
            // Reverse geocoding writes the whole address in the title.
            val line = if (kind.isAddress) title.substringBefore(", ").takeIf { kind != Kind.Area } else subtitles.firstOrNull()?.takeIf { street != null }
            val country = a["country"].str
            val full = (if (kind.isAddress) listOf(title) + subtitles else subtitles).joinToString(", ").ifEmpty { null }
            val contact = result["contacts"][0]
            return Place(
                name = if (kind == Kind.Address || kind == Kind.Street) line ?: title else title.calm(),
                position = position,
                kind = kind,
                service = Service.TomTom,
                sourceId = result["id"].str,
                address = Address(
                    line = line,
                    number = a["houseNumber"].str,
                    street = street,
                    neighborhood = a["neighborhood"].str ?: a["municipalitySubdivision"].str,
                    postcode = a["postalCode"].str,
                    city = a["municipality"].str,
                    district = a["countrySecondarySubdivision"].str,
                    region = a["countrySubdivision"].str,
                    country = country,
                    countryCode = a["countryCodeIso2"].str?.uppercase(),
                ),
                fullAddress = if (full != null && country != null && !full.endsWith(country)) "$full, $country" else full,
                category = types.firstOrNull()["name"].str,
                brand = result["poiBrands"][0]["name"].str,
                phone = contact["phones"][0].str,
                website = contact["websites"][0].str,
                hours = hours(result["openingHours"].list),
            )
        }

        /** The openings of the coming days, date by date, as a week. */
        internal fun hours(days: List<JsonElement>): OpeningHours? {
            val seen = HashSet<Int>()
            val periods = ArrayList<Period>()
            for (day in days) {
                val weekday = runCatching { LocalDate.parse(day["date"].str) }.getOrNull()?.dayOfWeek?.value ?: continue
                if (!seen.add(weekday)) continue
                for (range in day["timeRanges"].list) {
                    val open = OpeningHours.time(range["start"].str.orEmpty()) ?: continue
                    val close = range["end"].str?.let { if (it == "24:00") DayTime.DAY else OpeningHours.time(it)?.let { t -> t.hour * 60 + t.minute } } ?: continue
                    val from = open.hour * 60 + open.minute
                    val ends = if (close <= from) weekday % 7 + 1 else weekday
                    periods += Period(DayTime(weekday, from), DayTime(ends, close))
                }
            }
            return OpeningHours.ofOrNull(periods)
        }
    }
}
