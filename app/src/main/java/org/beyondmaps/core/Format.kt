package org.beyondmaps.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class Units { Metric, Imperial }

/** A value and its unit, apart: the value is often set much larger. */
data class Measure(val value: String, val unit: String) {
    override fun toString() = "$value\u00A0$unit"
}

/** How values are written. Symbols (m, km, min, h) are the same in English and French; decimals follow the language. */
class Format(val units: Units, val locale: Locale) {
    private fun decimal(value: Double, digits: Int) = String.format(locale, "%.${digits}f", value)

    fun distance(meters: Double): Measure {
        val m = meters.coerceAtLeast(0.0)
        if (units == Units.Imperial) {
            val miles = m / METERS_PER_MILE
            return when {
                miles < 0.1 -> Measure("${round(m / 0.3048, if (m < 60) 10 else 50)}", "ft")
                miles < 10 -> Measure(decimal(miles, 1), "mi")
                else -> Measure(String.format(locale, "%,d", miles.roundToInt()), "mi")
            }
        }
        return when {
            m < 20 -> Measure("${m.roundToInt()}", "m")
            m < 200 -> Measure("${round(m, 5)}", "m")
            m < 995 -> Measure("${round(m, 10)}", "m")
            m < 9_950 -> Measure(decimal(m / 1000, 1), "km")
            else -> Measure(String.format(locale, "%,d", (m / 1000).roundToInt()), "km")
        }
    }

    /** The distance to a maneuver: in steps a driver can tell apart. */
    fun approach(meters: Double): Measure {
        if (units == Units.Imperial || meters >= 1000) return distance(meters)
        val step = if (meters >= 300) 50 else 10
        return Measure("${round(meters, step)}", "m")
    }

    fun elevation(meters: Double): Measure =
        if (units == Units.Imperial) Measure("${(meters / 0.3048).roundToInt()}", "ft") else Measure("${meters.roundToInt()}", "m")

    fun speed(metersPerSecond: Double): Measure =
        if (units == Units.Imperial) Measure("${(metersPerSecond * 3600 / METERS_PER_MILE).roundToInt()}", "mph")
        else Measure("${(metersPerSecond * 3.6).roundToInt()}", "km/h")

    /** A speed limit, which the services give in km/h. */
    fun limit(kmh: Double): String = speed(kmh / 3.6).value

    fun time(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): String = HM.withZone(zone).format(instant)

    /** Grams of CO₂e: `0 g`, `8 g`, `340 g`, `1,4 kg`, `37 kg`, `1,2 t`. */
    fun carbon(grams: Double): Measure {
        val g = grams.coerceAtLeast(0.0)
        return when {
            g < 0.5 -> Measure("0", "g")
            g < 100 -> Measure("${g.roundToInt()}", "g")
            g < 995 -> Measure("${round(g, 10)}", "g")
            g < 9_950 -> Measure(decimal(g / 1000, 1), "kg")
            g < 999_500 -> Measure("${(g / 1000).roundToInt()}", "kg")
            else -> Measure(decimal(g / 1e6, 1), "t")
        }
    }

    companion object {
        private const val METERS_PER_MILE = 1_609.344
        private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

        private fun round(value: Double, step: Int): Long = (value / step).roundToLong() * step

        /** `12 min`, `1 h 05`, `2 d 3 h` (never zero minutes). */
        fun duration(seconds: Double): String {
            val minutes = minutes(seconds)
            return when {
                minutes < 60 -> "$minutes\u00A0min"
                minutes < 24 * 60 -> "${minutes / 60}\u00A0h\u00A0${"%02d".format(Locale.ROOT, minutes % 60)}"
                else -> "${minutes / 1440}\u00A0${if (Locale.getDefault().language == "fr") "j" else "d"}\u00A0${minutes % 1440 / 60}\u00A0h"
            }
        }

        fun minutes(seconds: Double): Long = (seconds / 60).roundToLong().coerceAtLeast(1)
    }
}
