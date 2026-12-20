package org.beyondmaps.data

import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.Address
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Category
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.calm
import org.beyondmaps.core.clean
import org.beyondmaps.core.countryCode

/** Esri's services answer some errors with HTTP 200 and the error in the body. */
internal suspend fun Http.esri(key: String, url: String, query: Map<String, String?>): JsonElement {
    if (key.isEmpty()) throw ServiceException(Failure.NoKey, EsriPlaces.NAME)
    return checked(json(EsriPlaces.NAME, Http.get(url, query, mapOf("X-Esri-Authorization" to "Bearer $key")), key))
}

internal fun checked(answer: JsonElement): JsonElement {
    val code = answer["error"]["code"].int ?: return answer
    val detail = listOfNotNull(answer["error"]["message"].str, answer["error"]["details"][0].str).joinToString(": ")
    throw Http.failure(EsriPlaces.NAME, if (code in 400..599) code else 500, detail, "")
}

/** The ArcGIS Geocoding service, which finds businesses too. */
class EsriPlaces(private val http: Http, private val quota: Quota, private val key: String, private val language: () -> String) : PlaceService {
    override val service = Service.Esri
    override val available get() = key.isNotEmpty()

    /** Esri counts results, not requests. */
    private suspend fun find(limit: Int, query: Map<String, String?>): List<Place> {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(Product.EsriGeocoding, limit)
        return http.esri(key, "$BASE/findAddressCandidates", mapOf("f" to "json", "outFields" to FIELDS, "maxLocations" to "$limit", "langCode" to language()) + query)["candidates"]
            .list.mapNotNull { place(it["attributes"], it["location"], it["address"].str) }
    }

    override suspend fun search(text: String, near: LatLon?, within: Bounds?, limit: Int): List<Place> =
        find(limit.coerceIn(1, 20), mapOf("SingleLine" to text.take(200), "location" to near?.lonLat(), "searchExtent" to within?.box()))

    override suspend fun category(category: Category, name: String, center: LatLon, radiusM: Double, limit: Int): List<Place> =
        find(limit.coerceIn(1, 20), mapOf("category" to category.esri, "location" to center.lonLat(), "searchExtent" to Geodesy.boundsAround(center, radiusM).box()))
            .filter { !it.kind.isAddress }

    override suspend fun lookup(name: String, at: LatLon): List<Place> =
        find(3, mapOf("SingleLine" to name.take(200), "category" to "POI", "location" to at.lonLat(), "searchExtent" to Geodesy.boundsAround(at, 400.0).box()))

    override suspend fun reverse(at: LatLon): Place? {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(Product.EsriGeocoding)
        val answer = try {
            http.esri(key, "$BASE/reverseGeocode", mapOf("f" to "json", "location" to at.lonLat(), "langCode" to language(), "featureTypes" to "PointAddress,StreetAddress,StreetName,Locality"))
        } catch (e: ServiceException) {
            // Nothing within reach of the point is an answer, not a failure.
            if (e.failure == Failure.BadRequest && "Unable to find address" in e.message.orEmpty()) return null
            throw e
        }
        return place(answer["address"], answer["location"], answer["address"]["Match_addr"].str)
    }

    companion object {
        const val NAME = "Esri"
        private const val BASE = "https://geocode-api.arcgis.com/arcgis/rest/services/World/GeocodeServer"
        private const val FIELDS = "PlaceName,Place_addr,Addr_type,Type,Phone,URL,StAddr,AddNum,Nbrhd,District,City,Subregion,Region,RegionAbbr,Postal,Country,CntryName,ShortLabel,LongLabel"

        /** A candidate's attributes, or the `address` object of a reverse geocoding, which names some of them otherwise. */
        internal fun place(a: JsonElement?, location: JsonElement?, label: String?): Place? {
            val position = LatLon.of(location["y"].num, location["x"].num) ?: return null
            val type = a["Type"].str
            val kind = when (a["Addr_type"].str) {
                "POI" -> type?.let(Kinds::esri) ?: Kind.Place
                "PointAddress", "StreetAddress", "StreetAddressExt", "BuildingName", "Subaddress" -> Kind.Address
                "StreetName", "StreetMidBlock", "StreetBetween", "DistanceMarker", "StreetInt" -> Kind.Street
                else -> Kind.Area
            }
            val line = a["StAddr"].str ?: a["Address"].str
            val number = a["AddNum"].str
            val name = a["PlaceName"].str ?: line.takeIf { kind.isAddress && kind != Kind.Area } ?: a["ShortLabel"].str ?: a["Match_addr"].str ?: label ?: return null
            val country = a["CntryName"].str
            val code = a["Country"].str ?: a["CountryCode"].str
            // The geocoder's own lines end with a country code, or with nothing.
            val full = (a["Place_addr"].str ?: a["LongLabel"].str ?: label)?.removeSuffix(", $code")?.removePrefix("$name, ".takeIf { kind == Kind.Place || !kind.isAddress } ?: "")
            return Place(
                name = name.calm(),
                position = position,
                kind = kind,
                service = Service.Esri,
                address = Address(
                    line = line,
                    number = number,
                    street = line?.let { if (number == null) it else it.removePrefix(number).removeSuffix(number).trim(' ', ',') }.clean(),
                    neighborhood = a["Nbrhd"].str ?: a["Neighborhood"].str ?: a["District"].str,
                    postcode = a["Postal"].str,
                    city = a["City"].str,
                    district = a["Subregion"].str,
                    region = a["Region"].str,
                    country = country,
                    countryCode = countryCode(code),
                ),
                fullAddress = if (full != null && country != null && !full.endsWith(country)) "$full, $country" else full,
                category = type.takeIf { !kind.isAddress },
                // `+(33)-(1)-99001234` → `+33 1 99001234`
                phone = a["Phone"].str?.replace("(", "")?.replace(")", "")?.replace('-', ' '),
                website = a["URL"].str,
            )
        }
    }
}
