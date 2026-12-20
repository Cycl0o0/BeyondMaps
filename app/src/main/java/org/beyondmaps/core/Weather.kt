package org.beyondmaps.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.math.floor
import kotlin.math.roundToInt

// The weather, as AccuWeather gives it. Its figures and its words are shown as they come: only what the app draws
// (which of its own pictures stands for theirs) and what it picks (the hour of an arrival) is decided here.

/** What the sky does, as the app draws it: AccuWeather's forty-four pictures come down to these. */
enum class Sky {
    Sun, Moon, SunCloud, MoonCloud, Cloud, Fog, Rain, Storm, Snow, Ice, Wind, Hot, Cold;

    companion object {
        /** By AccuWeather's picture number, 1 to 44 (9, 10, 27 and 28 are not used); null for one it never gave. */
        fun of(icon: Int?): Sky? = when (icon) {
            1, 2, 5 -> Sun
            3, 4, 6 -> SunCloud
            7, 8 -> Cloud
            11 -> Fog
            12, 13, 14, 18, 39, 40 -> Rain
            15, 16, 17, 41, 42 -> Storm
            19, 20, 21, 22, 23, 43, 44 -> Snow
            24, 25, 26, 29 -> Ice
            30 -> Hot
            31 -> Cold
            32 -> Wind
            33, 34, 37 -> Moon
            35, 36, 38 -> MoonCloud
            else -> null
        }
    }
}

/** A figure with the unit AccuWeather gave it in: the app asks for the person's units, and converts nothing. */
data class Reading(val value: Double, val unit: String) {
    /** Whole degrees, as weather is read: `12°`, `−3°`. Never `−0°`. */
    val degrees: String get() = value.roundToInt().let { if (it < 0) "\u2212${-it}°" else "$it°" }

    /** A whole number before its unit: `20 km/h`. */
    val whole: String get() = "${value.roundToInt()}\u00A0$unit"
}

/** A place as AccuWeather knows it: every other answer is asked with its key. */
data class WeatherPlace(
    val key: String,
    /** Its name there: a town, or a part of one. */
    val name: String,
    /** The town it is a part of. */
    val city: String?,
    val area: String?,
    val country: String?,
    /** Its time zone, as `Europe/Paris`: its hours are told as its people read them. */
    val zone: String?,
) {
    /**
     * `Lyon`; `Cassis, Bouches-du-Rhône`. The town rather than the part of it: the weather is asked for the middle of a
     * square, and the district that middle falls in is not always the one looked at.
     */
    val label: String get() = city ?: listOfNotNull(name, area?.takeIf { it != name }).joinToString(", ")
}

data class WeatherWind(val speed: Reading, /** Where it comes from, in the language asked for: `SO`. */ val from: String?, val degrees: Int?)

/** What it is like now: an observation, with its hour. */
data class WeatherNow(
    val at: Instant,
    val text: String,
    val icon: Int,
    val daylight: Boolean,
    val temperature: Reading,
    val feels: Reading?,
    val humidity: Int?,
    val wind: WeatherWind?,
    val gust: Reading?,
    val uv: Int?,
    val uvText: String?,
    val visibility: Reading?,
    val cloud: Int?,
    val pressure: Reading?,
    /** Its page at AccuWeather. */
    val link: String?,
)

/** One of the hours to come. */
data class WeatherHour(val at: Instant, val icon: Int, val text: String, val daylight: Boolean, val temperature: Reading, /** Of rain or snow, in percent. */ val chance: Int?)

/** A day or a night of a forecast. */
data class HalfDay(val icon: Int, val text: String, val chance: Int?)

/** A day as AccuWeather counts it: from seven in the morning, its day then its night, twelve hours each. */
data class WeatherDay(val date: LocalDate, val from: Instant, val low: Reading, val high: Reading, val day: HalfDay, val night: HalfDay) {
    fun half(at: Instant): HalfDay = if (at < from.plus(HALF)) day else night

    companion object {
        val HALF: Duration = Duration.ofHours(12)
    }
}

/** The days to come, and what AccuWeather has to say of them in a sentence. */
data class Outlook(val headline: String?, val days: List<WeatherDay>, val link: String?)

/** What is forecast for a moment: its hour while the hours reach that far, then its half of a day. */
sealed interface Expected {
    val icon: Int
    val text: String
    val chance: Int?

    data class AtHour(val hour: WeatherHour) : Expected {
        override val icon get() = hour.icon
        override val text get() = hour.text
        override val chance get() = hour.chance
    }

    data class OnDay(val day: WeatherDay, val half: HalfDay) : Expected {
        override val icon get() = half.icon
        override val text get() = half.text
        override val chance get() = half.chance
    }
}

object Forecasts {
    /** The side of the squares the weather is asked by, in degrees: some five kilometers. */
    const val CELL = 0.05

    /**
     * The middle of the square a point falls in. The weather is asked for that middle: it is the same a few kilometers
     * on, the answer serves the whole square, and AccuWeather learns the neighbourhood, not the address.
     */
    fun cell(at: LatLon): LatLon = LatLon(middle(at.lat, 90.0), middle(at.lon, 180.0))

    /** The last square stops at the pole, and at the line where the day changes. */
    private fun middle(degrees: Double, end: Double): Double = ((floor(degrees.coerceIn(-end, end - CELL / 2) / CELL) + 0.5) * CELL * 1000).roundToInt() / 1000.0

    /** The hour a moment falls in. The first one also stands for what is left of the hour before it. */
    fun hour(hours: List<WeatherHour>, at: Instant): WeatherHour? {
        val first = hours.firstOrNull() ?: return null
        if (at < first.at) return first.takeIf { at >= first.at.minus(HOUR) }
        return hours.lastOrNull { it.at <= at }?.takeIf { at < it.at.plus(HOUR) }
    }

    fun day(days: List<WeatherDay>, at: Instant): WeatherDay? = days.firstOrNull { at >= it.from && at < it.from.plus(DAY) }

    /** The hours first: they say more. Null past what both reach. */
    fun expected(hours: List<WeatherHour>, days: List<WeatherDay>, at: Instant): Expected? =
        hour(hours, at)?.let(Expected::AtHour) ?: day(days, at)?.let { Expected.OnDay(it, it.half(at)) }

    /** The hours that are not over, at most [count]. */
    fun ahead(hours: List<WeatherHour>, now: Instant, count: Int = 12): List<WeatherHour> = hours.filter { it.at.plus(HOUR) > now }.take(count)

    /** The days that are not over. */
    fun ahead(days: List<WeatherDay>, now: Instant): List<WeatherDay> = days.filter { it.from.plus(DAY) > now }

    private val HOUR: Duration = Duration.ofHours(1)
    private val DAY: Duration = Duration.ofHours(24)
}
