package org.beyondmaps.core

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime

/** A day of the week (1 = Monday … 7 = Sunday) and a minute of that day. */
data class DayTime(val day: Int, val minute: Int) {
    /** Minutes since Monday 00:00. */
    val week: Int get() = (day - 1) * DAY + minute

    val text: String get() = "%02d:%02d".format(minute / 60 % 24, minute % 60)

    companion object {
        const val DAY = 24 * 60
        const val WEEK = 7 * DAY

        /** The services count from Sunday = 0. */
        fun fromSunday(day: Int, hour: Int, minute: Int) = DayTime(if (day == 0) 7 else day, hour * 60 + minute)
    }
}

/** [close] is null for a place that never closes. */
data class Period(val open: DayTime, val close: DayTime?)

sealed interface OpenStatus {
    data object Always : OpenStatus

    /** Open until [at]. */
    data class Open(val at: DayTime, val minutesLeft: Int) : OpenStatus

    /** Closed; opens at [at], [inDays] days from now (0 = today). Null when the week has no opening at all. */
    data class Closed(val at: DayTime?, val inDays: Int) : OpenStatus

    val isOpen: Boolean get() = this !is Closed
}

/** Weekly opening hours. */
data class OpeningHours(val periods: List<Period>) {
    val always: Boolean get() = periods.size == 1 && periods[0].close == null

    fun status(now: ZonedDateTime): OpenStatus {
        if (always) return OpenStatus.Always
        val minute = DayTime(now.dayOfWeek.value, now.hour * 60 + now.minute).week
        // Periods that touch (…–24:00, 00:00–…) are one opening.
        var cursor = minute
        while (cursor - minute < DayTime.WEEK) {
            val at = cursor % DayTime.WEEK
            val stop = periods.mapNotNull { p ->
                val close = p.close ?: return OpenStatus.Always
                val from = p.open.week
                val to = if (close.week > from) close.week else close.week + DayTime.WEEK
                listOf(at, at + DayTime.WEEK).firstOrNull { it in from until to }?.let { cursor + to - it }
            }.maxOrNull() ?: break
            cursor = stop
        }
        val end = cursor.takeIf { it > minute }
        end?.let { e ->
            if (e - minute >= DayTime.WEEK) return OpenStatus.Always
            return OpenStatus.Open(dayTime(e), e - minute)
        }
        val next = periods.map { p -> p.open.week.let { if (it > minute) it else it + DayTime.WEEK } }.minOrNull()
            ?: return OpenStatus.Closed(null, 0)
        return OpenStatus.Closed(dayTime(next), next / DayTime.DAY - minute / DayTime.DAY)
    }

    /** The openings of a day, `12:00–14:30` each; empty when closed. */
    fun ranges(day: DayOfWeek): List<String> = periods.filter { it.open.day == day.value }.sortedBy { it.open.minute }
        .map { p -> "${p.open.text}–${p.close?.text ?: ""}" }

    /** The hours of a day as minutes, for comparing sources. */
    fun signature(day: DayOfWeek): List<Pair<Int, Int?>> =
        periods.filter { it.open.day == day.value }.map { it.open.minute to it.close?.minute }.sortedBy { it.first }

    private fun dayTime(week: Int): DayTime = (week % DayTime.WEEK).let { DayTime(it / DayTime.DAY + 1, it % DayTime.DAY) }

    companion object {
        val ALWAYS = OpeningHours(listOf(Period(DayTime(1, 0), null)))

        fun ofOrNull(periods: List<Period>): OpeningHours? = periods.takeIf { it.isNotEmpty() }?.let(::OpeningHours)

        fun time(text: String): LocalTime? = runCatching { LocalTime.parse(text) }.getOrNull()
    }
}
