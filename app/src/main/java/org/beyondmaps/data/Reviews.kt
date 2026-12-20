package org.beyondmaps.data

import android.content.SharedPreferences
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.Agreement
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Place
import org.beyondmaps.core.clean
import org.beyondmaps.core.folded
import java.time.LocalDate
import java.util.Locale

/** A site where visitors write what they think of places. */
enum class Critic(val label: String) { Tripadvisor("Tripadvisor"), Yelp("Yelp") }

/** One visitor's review. Yelp gives its beginning only; [url] leads to the rest. */
data class Review(val critic: Critic, val author: String?, val rating: Double, val date: LocalDate?, val title: String?, val text: String, val url: String?)

/** What the visitors of a site think of a place. */
data class Opinion(
    val critic: Critic,
    val id: String,
    val rating: Double?,
    val count: Int,
    val url: String?,
    val price: String? = null,
    /** How many gave each number of stars, 1 to 5. */
    val stars: Map<Int, Int> = emptyMap(),
    /** The ratings of its parts: `Service` to 3.6. */
    val parts: List<Pair<String, Double>> = emptyList(),
    val photos: List<String> = emptyList(),
    /** The site says that it has closed for good. */
    val closed: Boolean = false,
)

/**
 * Ratings and reviews of Yelp and Tripadvisor, for the places that have some. Yelp answers 500 times a day. Tripadvisor
 * (its Terra platform) gives a thousand answers once, then bills each: never asked twice about the same place while the
 * app runs.
 */
class Reviews(private val http: Http, private val quota: Quota, private val tripadvisor: String, private val yelp: String, /** Tripadvisor's ids of places, the one thing of it that may be kept. */ private val ids: SharedPreferences?, private val language: () -> String) {
    fun available(critic: Critic) = (if (critic == Critic.Yelp) yelp else tripadvisor).isNotEmpty()

    /** Whether the visitors of a site review this kind of place. */
    fun covers(critic: Critic, kind: Kind): Boolean = available(critic) && !kind.isAddress && !kind.isTransit && kind !in setOf(Kind.Parking, Kind.Charging, Kind.Money)

    private val told = HashMap<String, Opinion?>()
    private val written = HashMap<String, List<Review>>()

    private fun key(place: Place) = "${place.name.folded()}|${String.format(Locale.ROOT, "%.3f,%.3f", place.position.lat, place.position.lon)}"

    /** What a site thinks of a place; null when it does not know it. */
    suspend fun about(critic: Critic, place: Place): Opinion? {
        val key = "$critic|${key(place)}"
        if (key in told) return told[key]
        return (if (critic == Critic.Yelp) onYelp(place) else onTripadvisor(place)).also { told[key] = it }
    }

    /** The latest reviews. */
    suspend fun read(o: Opinion): List<Review> = written["${o.critic}|${o.id}"] ?: when (o.critic) {
        Critic.Yelp -> {
            quota.spend(Product.YelpReviews)
            yelpReviews(yelp("businesses/${o.id}/reviews", mapOf("limit" to "7", "sort_by" to "newest")))
        }
        // In the language they were written in: there are few, and all cost the same.
        Critic.Tripadvisor -> tripReviews(trip("${o.id}/reviews", mapOf("language" to "primary", "size" to "20")))
    }.distinctBy { it.text }.also { written["${o.critic}|${o.id}"] = it }

    private suspend fun yelp(path: String, query: Map<String, String?>): JsonElement =
        http.json(Critic.Yelp.label, Http.get("https://api.yelp.com/v3/$path", query + ("locale" to if (language() == "fr") "fr_FR" else "en_GB"), mapOf("Authorization" to "Bearer $yelp")), yelp)

    private suspend fun onYelp(place: Place): Opinion? {
        quota.spend(Product.YelpReviews)
        val found = yelp("businesses/search", mapOf("term" to place.name, "latitude" to "${place.position.lat}", "longitude" to "${place.position.lon}", "radius" to "250", "limit" to "5"))["businesses"].list
        return found.firstNotNullOfOrNull { b -> b.takeIf { same(place, yelpPlace(it)) }?.let(::yelpOpinion) }
    }

    /** [most]: the places the answer may hold. Each counts; what does not come is given back. Null: one whole answer. */
    private suspend fun trip(path: String, query: Map<String, String?>, most: Int? = null): JsonElement = try {
        tripOnce(path, query, most)
    } catch (e: ServiceException) {
        // Its searches are held to one a second, five in a row at most.
        if (e.failure != Failure.RateLimited) throw e
        delay(1_500)
        tripOnce(path, query, most)
    }

    private suspend fun tripOnce(path: String, query: Map<String, String?>, most: Int?): JsonElement {
        val counted = most ?: 1
        quota.spend(Product.TripadvisorContent, counted)
        var came = 0
        try {
            return http.json(Critic.Tripadvisor.label, Http.get("https://terra.tripadvisor.com/api/locations/$path", mapOf("version" to "1") + query, mapOf("X-API-Key" to tripadvisor)), tripadvisor)
                .also { came = if (most == null) 1 else it["data"].list.size }
        } finally {
            quota.refund(Product.TripadvisorContent, counted - came)
        }
    }

    private suspend fun onTripadvisor(place: Place): Opinion? {
        val locale = mapOf("locale" to tripLocale(language()))
        val key = "2|${key(place)}"
        ids?.getString(key, null)?.let { id ->
            if (!id.startsWith(NONE)) return tripOpinion(trip(id, locale))
            // A place it did not know may have come since.
            if (LocalDate.now().toEpochDay() - (id.drop(1).toLongOrNull() ?: 0) < 30) return null
        }
        val found = find(place, locale)
        ids?.edit()?.putString(key, found["id"].str ?: "$NONE${LocalDate.now().toEpochDay()}")?.apply()
        return found?.let(::tripOpinion)
    }

    /** Looks for a place in three ways, the cheapest and surest first. */
    private suspend fun find(place: Place, locale: Map<String, String>): JsonElement? {
        val a = place.address
        val category = category(place.kind)
        val around = locale + mapOf("country_code" to a.countryCode, "postal_code" to a.postcode, "geo_name" to a.city.takeIf { a.postcode == null }, "size" to "1")
        fun one(answer: JsonElement) = answer["data"][0]["location"]?.takeIf { fit(place, it) > 0 }
        // With its street: the right shop of a chain, and not what is inside. A park has no street of its own.
        val street = a.line?.takeIf { place.kind !in WIDE && (a.street != null || it.any(Char::isDigit)) }
        if (street != null) one(trip("search", around + mapOf("query" to "${place.name} $street", "search_type" to "COMBINED", "category" to category), 1))?.let { return it }
        one(trip("search", around + mapOf("query" to place.name, "category" to category.takeIf { street == null }), 1))?.let { return it }
        if (place.kind in ELSEWHERE) return null
        // Known by another name: what stands there.
        val wide = place.kind in WIDE
        return trip("nearby", locale + mapOf("lat" to "${place.position.lat}", "lon" to "${place.position.lon}", "radius" to if (wide) "0.4" else "0.1", "unit" to "KM", "sort" to "distance,asc", "category" to category, "size" to "3"), 3)["data"]
            .list.mapNotNull { it["location"] }.map { it to fit(place, it) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }

    companion object {
        private const val NONE = "-"

        /** A language as Tripadvisor calls it. British English is `en-UK` there: it refuses `en-GB`, and the whole request with it. */
        internal fun tripLocale(language: String) = if (language == "fr") "fr-FR" else "en-UK"

        /** Kinds it seldom knows: looked for by their name only. */
        private val ELSEWHERE = setOf(Kind.Pharmacy, Kind.Health, Kind.Fuel, Kind.Post, Kind.Services, Kind.School)

        /** Kinds so large that their point may be far from another's. */
        private val WIDE = setOf(Kind.Park, Kind.Sport, Kind.School)

        /** The three families Tripadvisor sorts places in. */
        private fun category(kind: Kind): String? = when (kind) {
            Kind.Food, Kind.Cafe, Kind.Bar, Kind.Bakery -> "RESTAURANT"
            Kind.Hotel -> "HOTEL"
            Kind.Culture, Kind.Cinema, Kind.Park, Kind.Sport, Kind.Shop, Kind.Grocery, Kind.Worship, Kind.School -> "ATTRACTION"
            else -> null
        }

        /** What a place is, rather than what it is called. */
        private val COMMON = setOf("restaurant", "bar", "cafe", "brasserie", "bistrot", "bistro", "hotel", "cinema", "theatre", "magasin", "boutique", "store", "shop", "le", "la", "les", "l", "de", "du", "des", "d", "the", "a", "au", "aux", "et", "and", "of", "en", "sur", "chez", "by", "at")

        private fun words(name: String, city: String?): Set<String> {
            val all = name.folded().split(' ').filter { it.isNotEmpty() }.map { if (it == "st") "saint" else if (it == "ste") "sainte" else it }
            val town = city?.folded()?.split(' ').orEmpty().toSet()
            return all.filter { it !in COMMON && it !in town }.ifEmpty { all }.toSet()
        }

        /**
         * How well a place of Tripadvisor matches, from 0 (another one) to 2. Its name may say less than ours, not much
         * more: `Escape Game Musée d'Histoire` is a game in the museum, not the museum.
         */
        internal fun fit(place: Place, d: JsonElement?): Double {
            val other = tripPlace(d) ?: return 0.0
            val apart = Geodesy.quick(place.position, other.position)
            if (apart > if (place.kind in WIDE) 700.0 else if (category(place.kind) == "ATTRACTION") 250.0 else 170.0) return 0.0
            val ours = words(place.name, place.address.city)
            val theirs = words(other.name, place.address.city)
            val shared = theirs.count { w -> ours.any { it == w || it.length > 4 && w.length > 4 && (it.startsWith(w) || w.startsWith(it)) } }.toDouble()
            val said = shared / theirs.size
            val covered = shared / ours.size
            val phone = Agreement.digits(place.phone)
            if (phone != null && phone == Agreement.digits(other.phone) && shared > 0) return 2.0
            return if (said >= 0.7 && covered >= 0.3) (said + covered) / 2 + 0.5 / (1 + apart / 50) else 0.0
        }

        private fun same(a: Place, b: Place?): Boolean = b != null && Agreement.same(a.copy(kind = Kind.Place), b)

        internal fun yelpPlace(b: JsonElement): Place? {
            val at = LatLon.of(b["coordinates"]["latitude"].num, b["coordinates"]["longitude"].num) ?: return null
            return Place(b["name"].str ?: return null, at, Kind.Place, null, phone = b["phone"].str)
        }

        internal fun yelpOpinion(b: JsonElement): Opinion? {
            val id = b["id"].str ?: return null
            return Opinion(
                critic = Critic.Yelp, id = id,
                rating = b["rating"].num?.takeIf { it > 0 }, count = b["review_count"].int ?: 0, url = b["url"].str, price = b["price"].str,
                photos = listOfNotNull(b["image_url"].str).filter { it.startsWith("https://") }, closed = b["is_closed"].bool,
            ).takeIf { it.count > 0 }
        }

        internal fun yelpReviews(answer: JsonElement): List<Review> = answer["reviews"].list.mapNotNull { r ->
            Review(Critic.Yelp, r["user"]["name"].str, r["rating"].num ?: return@mapNotNull null, date(r["time_created"].str), null, text(r["text"]) ?: return@mapNotNull null, r["url"].str)
        }

        internal fun tripPlace(d: JsonElement?): Place? {
            val at = LatLon.of(d["coordinates"]["latitude"].num, d["coordinates"]["longitude"].num) ?: return null
            return Place(d["names"][0]["value"].str ?: return null, at, Kind.Place, null, phone = d["phone_numbers"][0]["value"].str)
        }

        internal fun tripOpinion(d: JsonElement): Opinion? {
            val id = d["id"].str ?: return null
            val ratings = d["traveler_ratings"]
            return Opinion(
                critic = Critic.Tripadvisor, id = id,
                rating = ratings["overall"]["rating"].num?.takeIf { it > 0 }, count = ratings["overall"]["count"].int ?: 0, url = d["urls"]["tripadvisor"]["main"].str,
                price = when (d["price_level"].str) { "Cheap Eats" -> "€"; "Mid Range" -> "€€ – €€€"; "Fine Dining" -> "€€€€"; else -> null },
                stars = ratings["breakdowns"].list.mapNotNull { b -> b["rating"].int?.let { it to (b["count"].int ?: 0) } }.toMap(),
                parts = ratings["subratings"].list.mapNotNull { p -> p["type_name"].str?.let { name -> p["rating"].num?.let { name to it } } },
                closed = d["status"]["value"].str == "CLOSED",
            ).takeIf { it.count > 0 }
        }

        internal fun tripReviews(answer: JsonElement): List<Review> = answer["data"].list.mapNotNull { r ->
            Review(Critic.Tripadvisor, r["user"]["username"].str, r["rating"].num ?: return@mapNotNull null, date(r["publish_ts"].str), r["title"][0]["value"].str, text(r["text"][0]["value"]) ?: return@mapNotNull null, r["url"].str)
        }

        /** The paragraphs of a review are kept; [str] would run them together. */
        private fun text(e: JsonElement?): String? = (e as? kotlinx.serialization.json.JsonPrimitive)?.content?.lines()?.mapNotNull { it.clean() }?.joinToString("\n")?.ifEmpty { null }

        private fun date(text: String?): LocalDate? = text?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }
}
