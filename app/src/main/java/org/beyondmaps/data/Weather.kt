package org.beyondmaps.data

import android.content.SharedPreferences
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.beyondmaps.core.Forecasts
import org.beyondmaps.core.HalfDay
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Outlook
import org.beyondmaps.core.Reading
import org.beyondmaps.core.WeatherDay
import org.beyondmaps.core.WeatherHour
import org.beyondmaps.core.WeatherNow
import org.beyondmaps.core.WeatherPlace
import org.beyondmaps.core.WeatherWind
import java.time.Instant
import java.time.LocalDate

/**
 * AccuWeather: the weather of a place now, hour by hour and day by day. Only what its smallest plan gives is asked for
 * (a place by its position, current conditions, twelve hours, five days), so that the weather stays when the trial ends.
 *
 * Its terms shape this class. An answer is kept a while, so that looking twice costs one request: two weeks at most,
 * and only the place's key outlives the app's memory. Nothing is converted or reworded. And nothing of it is handed
 * to anyone else: not to the assistant, which is why no tool of Topo's reads from here.
 */
class Weather(
    private val http: Http,
    private val quota: Quota,
    private val key: String,
    private val language: () -> String,
    private val imperial: () -> Boolean,
    private val prefs: SharedPreferences?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val available get() = key.isNotEmpty()

    private class Kept<T>(val value: T, val at: Long)

    /** One request at a time: the map and the card often ask for the same thing at once, and the second finds it kept. */
    private val gate = Mutex()
    private val places = HashMap<String, Kept<WeatherPlace>>()
    private val observed = HashMap<String, Kept<WeatherNow>>()
    private val hourly = HashMap<String, Kept<List<WeatherHour>>>()
    private val daily = HashMap<String, Kept<Outlook>>()

    init {
        // What is too old to be used is not left on the phone either.
        prefs?.all?.filter { (name, text) -> name.startsWith(STORED) && read(text as? String) == null }?.keys?.forEach { prefs.edit().remove(it).apply() }
    }

    /** AccuWeather's names for the two languages of the app. */
    private fun tongue() = if (language() == "fr") "fr-fr" else "en-us"

    private fun <T> fresh(kept: Map<String, Kept<T>>, id: String, maxAgeMs: Long): T? = kept[id]?.takeIf { clock() - it.at in 0 until maxAgeMs }?.value

    private fun <T> keep(kept: HashMap<String, Kept<T>>, id: String, value: T, maxAgeMs: Long): T {
        val now = clock()
        kept.values.removeAll { now - it.at !in 0 until maxAgeMs }
        kept[id] = Kept(value, now)
        return value
    }

    private suspend fun ask(path: String, query: Map<String, String?>): JsonElement {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        quota.spend(Product.AccuWeather)
        return http.json(NAME, Http.get("$BASE$path", query + ("language" to tongue()), mapOf("Authorization" to "Bearer $key")), key)
    }

    /**
     * The place AccuWeather has for a point. It is asked for the middle of the point's square, once: its key is kept
     * for the days its terms allow.
     */
    suspend fun place(at: LatLon): WeatherPlace = gate.withLock {
        val cell = Forecasts.cell(at)
        val id = "${cell.lat},${cell.lon}|${tongue()}"
        fresh(places, id, PLACE_MS)
            ?: read(prefs?.getString(STORED + id, null))?.also { places[id] = it }?.value
            ?: (place(ask("/locations/v1/cities/geoposition/search", mapOf("q" to "${cell.lat},${cell.lon}"))) ?: throw ServiceException(Failure.NotFound, NAME, "no place")).also {
                keep(places, id, it, PLACE_MS)
                prefs?.edit()?.putString(STORED + id, write(it, clock()))?.apply()
            }
    }

    /** What is observed there. Asked again after twenty minutes: AccuWeather itself renews it a few times an hour. */
    suspend fun now(place: WeatherPlace): WeatherNow = gate.withLock {
        val id = id(place)
        fresh(observed, id, NOW_MS)
            ?: keep(observed, id, now(ask("/currentconditions/v1/${place.key}", mapOf("details" to "true"))[0], imperial()) ?: throw ServiceException(Failure.BadAnswer, NAME, "no conditions"), NOW_MS)
    }

    /** The twelve hours to come. */
    suspend fun hours(place: WeatherPlace): List<WeatherHour> = gate.withLock {
        val id = id(place)
        fresh(hourly, id, HOURS_MS)
            ?: keep(hourly, id, ask("/forecasts/v1/hourly/12hour/${place.key}", mapOf("metric" to "${!imperial()}")).list.mapNotNull(::hour).ifEmpty { throw ServiceException(Failure.BadAnswer, NAME, "no hours") }, HOURS_MS)
    }

    /** Today and the four days after it. */
    suspend fun days(place: WeatherPlace): Outlook = gate.withLock {
        val id = id(place)
        fresh(daily, id, DAYS_MS)
            ?: keep(daily, id, outlook(ask("/forecasts/v1/daily/5day/${place.key}", mapOf("metric" to "${!imperial()}", "details" to "true"))) ?: throw ServiceException(Failure.BadAnswer, NAME, "no days"), DAYS_MS)
    }

    /** What is already known of a point without asking anyone: what the map may show at once when it comes back there. */
    fun known(at: LatLon): Pair<WeatherPlace, WeatherNow>? {
        val cell = Forecasts.cell(at)
        val place = fresh(places, "${cell.lat},${cell.lon}|${tongue()}", PLACE_MS) ?: return null
        return fresh(observed, id(place), NOW_MS)?.let { place to it }
    }

    /** Answers depend on the language and the units they were asked in. */
    private fun id(place: WeatherPlace) = "${place.key}|${tongue()}|${if (imperial()) "i" else "m"}"

    private fun read(text: String?): Kept<WeatherPlace>? {
        val o = try {
            Http.JSON.parseToJsonElement(text ?: return null)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val at = o["t"].num?.toLong() ?: return null
        if (clock() - at !in 0 until PLACE_MS) return null
        return Kept(WeatherPlace(o["k"].str ?: return null, o["n"].str ?: return null, o["c"].str, o["a"].str, o["o"].str, o["z"].str), at)
    }

    private fun write(p: WeatherPlace, at: Long): String = buildJsonObject {
        put("k", p.key)
        put("n", p.name)
        put("c", p.city)
        put("a", p.area)
        put("o", p.country)
        put("z", p.zone)
        put("t", at)
    }.toString()

    companion object {
        const val NAME = "AccuWeather"

        /** Where its logo must lead, by its terms. */
        const val SITE = "https://www.accuweather.com"
        private const val BASE = "https://dataservice.accuweather.com"
        private const val STORED = "place."

        /** Thirteen days: its terms allow fourteen. */
        private const val PLACE_MS = 13L * 24 * 3600 * 1000
        internal const val NOW_MS = 20L * 60 * 1000
        private const val HOURS_MS = 30L * 60 * 1000
        private const val DAYS_MS = 60L * 60 * 1000

        private fun reading(o: JsonElement?): Reading? {
            return Reading(o["Value"].num ?: return null, o["Unit"].str ?: return null)
        }

        private fun moment(seconds: JsonElement?, text: JsonElement?): Instant? = seconds.num?.let { Instant.ofEpochSecond(it.toLong()) } ?: instant(text.str)

        internal fun place(o: JsonElement?): WeatherPlace? {
            val name = o["LocalizedName"].str ?: o["EnglishName"].str ?: return null
            return WeatherPlace(o["Key"].str ?: return null, name, o["ParentCity"]["LocalizedName"].str, o["AdministrativeArea"]["LocalizedName"].str, o["Country"]["LocalizedName"].str, o["TimeZone"]["Name"].str)
        }

        /** Current conditions come in both systems of units: the person's is read. */
        internal fun now(o: JsonElement?, imperial: Boolean): WeatherNow? {
            val system = if (imperial) "Imperial" else "Metric"
            val wind = o["Wind"]
            return WeatherNow(
                at = moment(o["EpochTime"], o["LocalObservationDateTime"]) ?: return null,
                text = o["WeatherText"].str ?: return null,
                icon = o["WeatherIcon"].int ?: return null,
                daylight = o["IsDayTime"].bool,
                temperature = reading(o["Temperature"][system]) ?: return null,
                feels = reading(o["RealFeelTemperature"][system]),
                humidity = o["RelativeHumidity"].int,
                wind = reading(wind["Speed"][system])?.let { WeatherWind(it, wind["Direction"]["Localized"].str, wind["Direction"]["Degrees"].int) },
                gust = reading(o["WindGust"]["Speed"][system]),
                uv = o["UVIndex"].int,
                uvText = o["UVIndexText"].str,
                visibility = reading(o["Visibility"][system]),
                cloud = o["CloudCover"].int,
                pressure = reading(o["Pressure"][system]),
                link = o["MobileLink"].str ?: o["Link"].str,
            )
        }

        internal fun hour(o: JsonElement?): WeatherHour? {
            return WeatherHour(
                at = moment(o["EpochDateTime"], o["DateTime"]) ?: return null,
                icon = o["WeatherIcon"].int ?: return null,
                text = o["IconPhrase"].str ?: return null,
                daylight = o["IsDaylight"].bool,
                temperature = reading(o["Temperature"]) ?: return null,
                chance = o["PrecipitationProbability"].int,
            )
        }

        private fun half(o: JsonElement?): HalfDay? {
            return HalfDay(o["Icon"].int ?: return null, o["ShortPhrase"].str ?: o["IconPhrase"].str ?: return null, o["PrecipitationProbability"].int)
        }

        internal fun day(o: JsonElement?): WeatherDay? {
            return WeatherDay(
                // The day is the one written there, wherever the phone is.
                date = o["Date"].str?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null,
                from = moment(o["EpochDate"], o["Date"]) ?: return null,
                low = reading(o["Temperature"]["Minimum"]) ?: return null,
                high = reading(o["Temperature"]["Maximum"]) ?: return null,
                day = half(o["Day"]) ?: return null,
                night = half(o["Night"]) ?: return null,
            )
        }

        internal fun outlook(o: JsonElement?): Outlook? {
            val days = o["DailyForecasts"].list.mapNotNull(::day).ifEmpty { return null }
            return Outlook(o["Headline"]["Text"].str, days, o["Headline"]["MobileLink"].str ?: o["Headline"]["Link"].str)
        }
    }
}
