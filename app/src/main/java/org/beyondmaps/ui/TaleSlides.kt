package org.beyondmaps.ui

import android.content.res.Resources
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.LineSign
import org.beyondmaps.core.Streak
import org.beyondmaps.core.Travel
import org.beyondmaps.core.Units
import org.beyondmaps.core.Usual
import org.beyondmaps.core.Year
import org.beyondmaps.data.Role
import org.beyondmaps.history.YearStory
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import java.time.format.TextStyle as NameStyle

/*
 * Maps’Wrapped: the year told on the four grounds of the theme, in their order, as many times as it takes. It opens on
 * the four of them, band after band. Then a page for each thing the year has to tell, each only when there is enough of
 * it: what it adds up to, where it went, what comes back in it, and what stands out. It ends on the four bands again, a
 * figure in each, to be sent.
 */

/** What a page says under what it shows: a figure, the sentence that says what it is, and what is said lower. */
internal class Told(val figure: String?, val unit: String?, val sentence: String, val quiet: List<Quiet> = emptyList())

/** A line said lower. [place]: it names one, and is left out of a picture. [key]: it is about the mark that stands out. */
internal class Quiet(val text: String, val place: Boolean = false, val key: Boolean = false)

internal class Slide(
    /** In the name of its picture; empty when it is about places, and is not sent. */
    val name: String,
    /** How long it stays before the next one comes. */
    val seconds: Float,
    /** What it says, for who does not see it. */
    val spoken: String,
    val told: Told? = null,
    /** Its sentence comes before what it shows: a list is read under its title. */
    val above: Boolean = false,
    /** The page draws all of itself: the four bands. */
    val whole: (DrawScope.(p: Pen, top: Float, bottom: Float) -> Unit)? = null,
    val shown: DrawScope.(p: Pen, at: Rect) -> Unit = { _, _ -> },
)

/** The places of the year besides home, named, the one with the most time first. */
internal fun placesOf(story: YearStory) = story.haunts.filter { it.role != Role.Home && it.name != null }.take(5)

/** The lines taken often enough to be told. */
internal fun linesOf(y: Year) = y.lines.filter { it.times >= 3 }.take(5)

/** Walks and runs together, and the plane apart: an hour of it goes as far as a month on foot. */
internal fun moves(y: Year): List<Triple<Travel, Double, Double>> = listOf(listOf(Travel.Walk, Travel.Run), listOf(Travel.Cycle), listOf(Travel.Transit), listOf(Travel.Drive), listOf(Travel.Plane))
    .map { some -> Triple(some[0], some.sumOf { y.totals.seconds[it] ?: 0.0 }, some.sumOf { y.totals.meters[it] ?: 0.0 }) }.filter { it.second >= 600 }.sortedByDescending { it.second }

/** Hours, even past a day: a year is compared in them. */
internal fun hours(seconds: Double, locale: Locale): String = if (seconds < 10 * 3600) Format.duration(seconds) else "${whole(seconds / 3600, locale)}\u00A0h"

private fun whole(value: Double, locale: Locale): String = String.format(locale, "%,d", value.roundToLong())

/** Kilometres or miles, without their unit. */
private fun far(model: AppModel, meters: Double): Pair<String, String> =
    if (model.graph.format.units == Units.Imperial) whole(meters / 1_609.344, model.graph.locale) to "mi" else whole(meters / 1000, model.graph.locale) to "km"

/** The pages of a year, in the order they are told. [hint]: the first one says how they are passed. */
internal fun tale(res: Resources, model: AppModel, story: YearStory, locale: Locale, hint: Boolean): List<Slide> = buildList {
    val y = story.year
    val f = model.graph.format
    val num = model.graph.locale
    fun n(v: Number) = String.format(num, "%,d", v.toLong())
    // A day is not cut between its number and its month.
    fun day(d: LocalDate) = dayOf(d, locale).replace(' ', '\u00A0')
    // [said]: what the page shows and does not say, for who does not see it.
    fun page(name: String, seconds: Float, told: Told, said: String = "", shown: DrawScope.(Pen, Rect) -> Unit) =
        add(Slide(name, seconds, listOfNotNull(told.figure, told.unit, told.sentence).joinToString(" ") + told.quiet.joinToString("") { " ${it.text}" } + said, told, shown = shown))
    val title = res.getString(R.string.year_title, y.year)

    // ----- The four bands, and what is about to be told -----
    val first = y.first
    val last = y.days.keys.maxOrNull()
    if (first != null && last != null) {
        val told = res.getString(R.string.tale_cover, y.days.size, day(first), day(last))
        val tip = if (hint) res.getString(R.string.tale_hint) else null
        add(Slide("", 6f, "$title. $told", whole = { p, _, _ -> cover(p, title.removeSuffix(y.year.toString()).trim(), y.year.toString(), told, tip) }))
    }

    // ----- What it adds up to: how far, how, on which days -----
    val meters = y.totals.allMeters
    val round = meters / WORLD_M
    val (km, unit) = far(model, meters)
    page(
        "distance", 7.5f,
        Told(
            km, unit,
            when {
                round >= 1 -> res.getString(R.string.tale_round, String.format(num, "%.1f", round))
                round >= 0.01 -> res.getString(R.string.tale_part, String.format(num, "%d", (round * 100).roundToInt()))
                else -> res.getString(R.string.tale_far)
            },
        ),
    ) { p, at -> globe(p, at, round) }

    val all = moves(y)
    val moving = (y.totals.allSeconds / 3600).roundToLong()
    if (all.isNotEmpty() && moving > 0) {
        val most = all.first().second
        val rows = all.map { (way, seconds, meters) -> far(model, meters).let { (far, unit) -> Way(way.icon, res.getString(way.label), "$far\u00A0$unit · ${hours(seconds, num)}", (seconds / most).toFloat()) } }
        page(
            "ways", 9f,
            Told(n(moving), "h", res.getString(R.string.tale_hours, n(LocalDate.of(y.year, 1, 1).lengthOfYear() * 24)), listOf(Quiet(res.getQuantityString(R.plurals.tale_trips_all, y.trips, n(y.trips))))),
            said = rows.joinToString("") { ". ${it.name}, ${it.told}" },
        ) { p, at -> ways(p, at, rows) }
    }

    if (y.out > 0) page(
        "days", 8.5f,
        Told(
            n(y.out), null, res.getQuantityString(R.plurals.tale_out, y.out, n(y.days.size)),
            listOfNotNull(y.streak?.let { Quiet(res.getString(R.string.tale_streak, it.days, day(it.first)), key = true) }),
        ),
    ) { p, at -> days(p, at, y, locale) }

    // ----- Where: the places, home, the nights away, and the places one goes back to -----
    val spots = y.spots.size
    val farthest = y.farthest
    if (y.home != null && spots > 1) {
        val towns = story.towns.size
        val away = when {
            farthest == null -> null
            story.far != null -> Quiet(res.getString(R.string.tale_away, story.far, f.distance(farthest.meters).toString()), place = true, key = true)
            y.ownHome -> Quiet(res.getString(R.string.tale_away_far, f.distance(farthest.meters).toString()), key = true)
            else -> null
        }
        page(
            "", 8f,
            Told(
                n(spots), null, if (towns > 1) res.getQuantityString(R.plurals.tale_places_towns, towns, towns) else res.getString(R.string.tale_places),
                listOfNotNull(story.towns.takeIf { towns > 2 }?.let { Quiet(it.drop(1).take(3).joinToString(", "), place = true) }, away),
            ),
        ) { p, at -> rings(p, at, y, if (away != null) farthest?.at else null) { whole(it / 1000, num) } }
    }

    y.atHome?.let { share ->
        val part = (share * 100).roundToInt()
        val nights = y.nights.count { it.value }
        page(
            "home", 7.5f,
            Told(n(part), "%", res.getString(R.string.tale_home_share), listOfNotNull(nights.takeIf { it > 0 }?.let { Quiet(res.getQuantityString(R.plurals.tale_nights_home, it, it)) })),
        ) { p, at -> hundred(p, at, part) }
    }

    if (y.nightsAway >= 2) page(
        "nights", 8.5f,
        Told(
            n(y.nightsAway), null, res.getString(R.string.tale_nights_away),
            listOfNotNull(
                story.away.takeIf { it.isNotEmpty() }?.let { towns -> Quiet(towns.take(4).joinToString(" · ") { (town, nights) -> "$town\u00A0$nights" }, place = true) },
                // The evening it began, not the morning after.
                y.sojourn?.let { Quiet(res.getString(R.string.tale_sojourn, it.nights, day(it.first.minusDays(1))), key = true) },
            ),
        ),
    ) { p, at -> stays(p, at, y, locale) }

    val places = placesOf(story)
    if (places.size >= 3) {
        val rows = places.map { Top(it.name.orEmpty(), "${res.getQuantityString(R.plurals.times, it.times, it.times)} · ${hours(it.seconds, num)}") }
        val head = res.getString(R.string.tale_places_title)
        add(Slide("", 10f, head + rows.withIndex().joinToString("") { (i, r) -> ". ${i + 1}, ${r.name}, ${r.under}" }, Told(null, null, head), above = true) { p, at -> top(p, at, rows) })
    }

    // ----- What comes back: the trip made the most, the lines, the days of the week, the hours -----
    y.usual?.let { u ->
        val ends = story.usual
        page(
            "", 9f,
            Told(
                n(u.times), null, if (ends != null) res.getString(R.string.tale_usual_between, ends.first, ends.second) else res.getString(R.string.tale_usual),
                listOf(Quiet(res.getString(R.string.tale_usual_all, hours(u.seconds, num), res.getString(byWord(u.travel))))),
            ),
        ) { p, at -> trace(p, at, u, ends) }
    }

    val lines = linesOf(y)
    if (lines.isNotEmpty()) {
        val rows = lines.map { it.line to res.getQuantityString(R.plurals.times, it.times, it.times) }
        val shares = lines.map { it.times.toFloat() / lines.first().times }
        page("lines", 9f, Told(n(y.lines.sumOf { it.times }), null, res.getString(R.string.tale_lines)), said = rows.joinToString("") { (line, times) -> ". ${line.name}, $times" }) { p, at -> lines(p, at, rows, shares) }
    }

    val weekday = bestWeekday(y)
    if (y.trips >= HABITS && weekday != null) {
        val names = DayOfWeek.entries.map { it.getDisplayName(NameStyle.NARROW_STANDALONE, locale).uppercase(locale) }
        val average = f.distance(y.weekdays[weekday]).toString()
        page(
            "weekdays", 7.5f,
            Told(DayOfWeek.of(weekday + 1).getDisplayName(NameStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) }, null, res.getString(R.string.tale_weekday, average)),
        ) { p, at -> week(p, at, y.weekdays, weekday, names, average) }
    }

    val hour = peakHour(y)
    if (y.trips >= HABITS && hour != null) {
        val french = locale.language == "fr"
        val names = (0 until 24 step 6).map { hourWord(it, locale) }
        page(
            "hours", 8.5f,
            Told(
                if (french) "$hour" else "$hour:00", if (french) "h" else null, res.getString(R.string.tale_peak),
                listOfNotNull(
                    y.earliest?.let { Quiet(res.getString(R.string.tale_earliest, clock(it.value), day(it.day))) },
                    y.latest?.let { Quiet(res.getString(R.string.tale_latest, clock(it.value), day(it.day))) },
                ),
            ),
        ) { p, at -> dial(p, at, y.departures, hour, y.earliest?.value, y.latest?.value, names) }
    }

    // ----- What stands out: the longest day, the records -----
    y.longest?.let { best ->
        page(
            "day", 8f,
            Told(
                day(best.day), null, res.getString(R.string.tale_day, f.distance(best.meters).toString()),
                listOfNotNull(y.bestMonth?.let { Quiet(res.getString(R.string.tale_month, Month.of(it + 1).getDisplayName(NameStyle.FULL_STANDALONE, locale), f.distance(y.months[it]).toString())) }),
            ),
        ) { p, at -> skyline(p, at, y, locale) }
    }

    y.fastest?.let { fast ->
        fun told(best: org.beyondmaps.core.Best, figure: String, way: Boolean) = listOfNotNull(figure, if (way) best.travel?.let { res.getString(byWord(it)) } else null, day(best.day)).joinToString(" · ")
        val rows = listOfNotNull(
            y.farthestTrip?.let { Feat(Icons.Path, res.getString(R.string.year_farthest_trip), told(it, f.distance(it.value).toString(), true)) },
            y.highest?.let { Feat(Icons.Mountain, res.getString(R.string.year_highest), told(it, height(model, it.value), false)) },
            y.longestWalk?.let { Feat(Icons.Walk, res.getString(R.string.year_longest_walk), told(it, f.distance(it.value).toString(), false)) },
            y.longestRide?.let { Feat(Icons.Bike, res.getString(R.string.year_longest_ride), told(it, f.distance(it.value).toString(), false)) },
        )
        val speed = f.speed(fast.value)
        if (rows.isNotEmpty()) page(
            "records", 9.5f,
            Told(speed.value, speed.unit, res.getString(R.string.tale_fastest, res.getString(byWord(fast.travel ?: Travel.Drive, fast.value)), day(fast.day))),
            said = rows.joinToString("") { ". ${it.name}, ${it.told}" },
        ) { p, at -> feats(p, at, rows) }
    }

    // ----- The four bands, a figure of the year in each -----
    val bands = bands(res, model, story, locale)
    add(Slide("bands", 8f, bands.spoken, whole = { p, top, bottom -> closing(p, y, bands, top, bottom) }))
}

// ----- What a page says -----

/** A page on its ground: what it shows, and under it what it says. [top] and [bottom]: what is kept clear of it. */
internal fun DrawScope.page(p: Pen, s: Slide, top: Float, bottom: Float) {
    val told = s.told ?: return
    val wide = min(size.width - 2 * EDGE, COLUMN)
    val left = (size.width - wide) / 2
    if (s.above) {
        val head = p.sheet.lay(told.sentence, Face.Tale, 63f * p.large, wide, 3)
        p.rise(head, left, top + 24f, p.ground.ink, 0.15f)
        return s.shown(this, p, Rect(left, top + 24f + head.size.height + 36f, left + wide, size.height - bottom - 16f))
    }
    val from = words(p, told, left, size.height - bottom, wide, false)
    s.shown(this, p, Rect(left, top + 16f, left + wide, from - 64f))
    words(p, told, left, size.height - bottom, wide, true)
}

/** The words of a page, laid out from its foot up. Returns where they begin, and draws them when [draw]. */
private fun DrawScope.words(p: Pen, w: Told, x: Float, foot: Float, width: Float, draw: Boolean): Float {
    val g = p.ground
    val quiet = w.quiet.filterNot { p.picture && it.place }
    val lines = quiet.map { p.sheet.lay(it.text, Face.Quiet, 46f * p.large, width - if (it.key) KEY else 0f, 3) }
    val sentence = p.sheet.lay(w.sentence, Face.Tale, 63f * p.large, width, 5)
    val under = lines.sumOf { it.size.height } + 14f * (lines.size - 1).coerceAtLeast(0)
    val said = foot - under - (if (lines.isEmpty()) 0f else 34f) - sentence.size.height
    val figure = w.figure ?: return said.also { if (draw) p.rise(sentence, x, said, g.ink, 0.2f) }
    val face = if (figure.any { it.isLetter() }) Face.Word else Face.Giant
    val unit = w.unit?.let { p.wide(it, Face.Number, 78f) + 22f } ?: 0f
    val size = p.fit(figure, face, 380f, width - unit)
    // A word has feet under its line.
    val base = said - 22f - size * if (face == Face.Word) 0.2f else 0.03f
    if (!draw) return base - size * 0.74f
    val begin = 0.45f
    val then = begin + Pen.landed(figure) - 0.5f
    val edge = x - size * 0.03f
    p.figure(figure, face, size, g.ink, edge, base, begin)
    w.unit?.let { p.text(it, Face.Number, 78f, g.ink, edge + p.wide(figure, face, size) + 22f, base, alpha = p.line(then, 0.3f)) }
    p.rise(sentence, x, said, g.ink, then)
    var y = foot - under
    lines.forEachIndexed { i, l ->
        val from = then + 0.25f + sentence.lineCount * 0.09f + i * 0.12f
        // The mark that stands out, beside the line that is about it.
        if (quiet[i].key) drawCircle(g.best, 13f * p.ease(from, 0.5f), Offset(x + 15f, y + l.getLineBottom(0) / 2f + 1f))
        p.rise(l, x + if (quiet[i].key) KEY else 0f, y, g.soft, from)
        y += l.size.height + 14f
    }
    return base - size * 0.74f
}

/** The room a key takes before its line. */
private const val KEY = 46f

// ----- The bands that open -----

/** The four grounds, band after band from the foot of the page, and on them what is about to be told. */
private fun DrawScope.cover(p: Pen, title: String, year: String, told: String, hint: String?) {
    val high = size.height / 4
    val wide = min(size.width - 2 * EDGE, COLUMN)
    val left = (size.width - wide) / 2
    drawRect(p.grounds[3].color)
    val at = FloatArray(5) { i -> if (i == 4) size.height else size.height + (i * high - size.height) * p.ease(0.05f + i * 0.09f, 0.9f) }
    for (i in 0..2) drawRect(p.grounds[i].color, Offset(0f, at[i]), Size(size.width, at[i + 1] - at[i] + 1f))
    // What is written on a band comes with it.
    translate(top = at[0]) {
        val size = p.fit(title, Face.Word, 210f, wide)
        p.figure(title, Face.Word, size, p.grounds[0].ink, left - size * 0.03f, high - 58f - size * 0.2f, 0.55f)
    }
    translate(top = at[1] - high) {
        val size = min(p.fit(year, Face.Giant, 380f, wide), high * 0.82f)
        p.figure(year, Face.Giant, size, p.grounds[1].ink, left - size * 0.03f, 2 * high - 52f, 0.8f)
    }
    translate(top = at[2] - 2 * high) { p.rise(p.sheet.lay(told, Face.Tale, 63f * p.large, min(wide, 900f), 4), left, 2 * high + 52f, p.grounds[2].ink, 1.5f) }
    if (hint != null) translate(top = at[3] - 3 * high) { p.rise(p.sheet.lay(hint, Face.Quiet, 44f * p.large, min(wide, 900f), 3), left, 3 * high + 52f, p.grounds[3].soft, 2.1f) }
}

// ----- How far -----

/** The world, turning, and what of its round was travelled: once around and it goes on inside. */
private fun DrawScope.globe(p: Pen, at: Rect, round: Double) {
    val g = p.ground
    val r = min(at.width, at.height) * 0.47f
    val c = at.center
    drawCircle(g.ink, r, c, style = Stroke(5f))
    // Its meridians go by: a globe, and not a gauge.
    val turn = if (p.still) 0.5f else 0.5f + p.now * 0.2f
    for (i in 0 until 4) {
        val k = abs(sin(turn + i * PI.toFloat() / 4))
        drawOval(g.ink, Offset(c.x - r * k, c.y - r), Size(2 * r * k, 2 * r), style = Stroke(2.5f), alpha = 0.32f)
    }
    for (k in listOf(-0.5f, 0f, 0.5f)) {
        val half = r * sqrt(1 - k * k)
        drawLine(g.ink, Offset(c.x - half, c.y + r * k), Offset(c.x + half, c.y + r * k), 2.5f, alpha = 0.32f)
    }
    val all = (360 * round).toFloat().coerceIn(1.5f, 360f * LAPS) * p.ease(0.4f, 1.5f)
    var end = Offset(c.x, c.y - r)
    for (lap in 0 until LAPS) {
        val sweep = (all - 360f * lap).coerceIn(0f, 360f)
        if (sweep <= 0f) break
        val far = r - lap * 46f
        drawArc(g.mark, -90f, sweep, false, Offset(c.x - far, c.y - far), Size(2 * far, 2 * far), style = Stroke(34f, cap = StrokeCap.Round))
        val a = (-90 + sweep) * PI / 180
        end = Offset(c.x + far * cos(a).toFloat(), c.y + far * sin(a).toFloat())
    }
    val come = p.ease(0.35f, 0.4f)
    drawCircle(g.color, 31f * come, end)
    drawCircle(g.best, 21f * come, end)
}

// ----- How -----

internal class Way(val icon: ImageVector, val name: String, val told: String, val share: Float)

/** A bar for each way of going, as long as the time spent on it. */
private fun DrawScope.ways(p: Pen, at: Rect, rows: List<Way>) {
    val g = p.ground
    val slot = min(at.height / rows.size, 236f)
    val first = at.top + (at.height - slot * rows.size) / 2
    rows.forEachIndexed { i, w ->
        val mid = first + slot * (i + 0.5f)
        val come = p.line(0.2f + i * 0.1f, 0.35f)
        p.icon(w.icon, at.left, mid - 80f, 62f, g.ink, come)
        val told = p.text(w.told, Face.Strong, 44f, g.ink, at.right, mid - 30f, at = Pen.END, alpha = come)
        p.text(w.name, Face.Heading, 49f, g.ink, at.left + 84f, mid - 30f, at.width - 84f - told - 28f, alpha = come)
        drawRoundRect(g.mark, Offset(at.left, mid), Size(max(48f, at.width * w.share * p.ease(0.3f + i * 0.1f, 0.9f)), 48f), CornerRadius(24f), alpha = come)
    }
}

// ----- When -----

/**
 * A dot for each day, a row for each month, as large as one went far; [come], from 0 to 1: the year goes by from its
 * first day to its last. [best]: a day that stands out. [streak]: days in a row that do, with a thread through them,
 * as far as [lit] says.
 */
internal fun DrawScope.calendar(y: Year, at: Rect, come: Float, ink: Color, quiet: Color, standing: Color, best: LocalDate? = null, streak: Streak? = null, lit: Float = 0f) {
    val most = sqrt(y.days.values.sorted().let { if (it.isEmpty()) 1.0 else it[((it.size - 1) * 0.97).toInt()] }.coerceAtLeast(1_000.0))
    val dx = at.width / 31
    val dy = at.height / 12
    val full = min(dx, dy) / 2
    fun center(day: LocalDate) = Offset(at.left + dx * (day.dayOfMonth - 0.5f), at.top + dy * (day.monthValue - 0.5f))
    val until = streak?.let { (it.days * lit).toLong() } ?: 0L
    if (streak != null) for (i in 0 until until - 1) {
        val day = streak.first.plusDays(i)
        if (day.plusDays(1).monthValue == day.monthValue) drawLine(standing, center(day), center(day.plusDays(1)), full * 0.5f, StrokeCap.Round)
    }
    var day = LocalDate.of(y.year, 1, 1)
    val n = day.lengthOfYear()
    while (day.year == y.year) {
        val meters = y.days[day]
        val here = ((come * 1.25f - day.dayOfYear.toFloat() / n) * 4).coerceIn(0f, 1f)
        if (meters == null) drawCircle(quiet, full * 0.16f, center(day))
        else {
            val told = day == best || streak != null && java.time.temporal.ChronoUnit.DAYS.between(streak.first, day) in 0 until until
            drawCircle(if (told) standing else ink, (full * (0.2f + 0.78f * (sqrt(meters) / most).toFloat().coerceAtMost(1f))) * here, center(day))
        }
        day = day.plusDays(1)
    }
}

private fun DrawScope.days(p: Pen, at: Rect, y: Year, locale: Locale) {
    val g = p.ground
    val grid = Rect(at.left + 52f, at.top, at.right, at.bottom)
    val come = p.line(0f, 0.4f)
    for (m in 1..12) p.text(Month.of(m).getDisplayName(NameStyle.NARROW_STANDALONE, locale).uppercase(locale), Face.Small, 32f, g.soft, at.left, grid.top + grid.height / 12 * (m - 0.5f) + 11f, alpha = come)
    calendar(y, grid, p.line(0.2f, 1.5f), g.mark, g.faint, g.best, streak = y.streak, lit = p.line(2f, 1.1f))
}

// ----- Where -----

/**
 * Every place around home, in its true direction. The distance is drawn by its powers of ten: the bakery and another
 * country hold on one page. [far]: the farthest of them, when it is told.
 */
private fun DrawScope.rings(p: Pen, at: Rect, y: Year, far: LatLon?, km: (Double) -> String) {
    val g = p.ground
    val home = y.home ?: return
    val away = y.spots.map { it to Geodesy.quick(home, it.at) }.filter { it.second > 110 }.sortedByDescending { it.first.seconds }
    val most = log10((away.maxOfOrNull { it.second } ?: 1_000.0).coerceAtLeast(10_000.0) * 1.15)
    val c = at.center
    val r = min(at.width, at.height) / 2
    // Below a hundred meters it is the same place.
    fun reach(meters: Double) = ((log10(meters.coerceAtLeast(100.0)) - 2) / (most - 2)).toFloat() * (r - CORE) + CORE
    fun at(turn: Double, far: Float) = Offset(c.x + far * cos(turn).toFloat(), c.y + far * sin(turn).toFloat())
    val rings = generateSequence(1_000.0) { it * 10 }.takeWhile { log10(it) < most }.toList()
    rings.forEachIndexed { i, ring -> drawCircle(g.ink, reach(ring) * p.ease(0.1f + i * 0.08f, 0.8f), c, style = Stroke(2.5f), alpha = 0.22f) }
    val longest = away.maxOfOrNull { it.first.seconds } ?: 1.0
    val marks = away.map { (spot, meters) -> Triple((Geodesy.bearing(home, spot.at) - 90) * PI / 180, reach(meters), 10f + 32f * sqrt(spot.seconds / longest).toFloat()) }
    marks.forEachIndexed { i, (turn, reach, dot) ->
        val e = p.ease(0.35f + i * 0.04f, 0.9f)
        if (e <= 0f) return@forEachIndexed
        val where = at(turn, reach * e)
        val told = away[i].first.at == far
        drawCircle(g.color, dot + 4f, where)
        drawCircle(if (told) g.best else g.mark, dot, where)
        if (!told) return@forEachIndexed
        // The farthest is ringed, and its ring goes out once as it is named.
        drawCircle(g.best, dot + 14f, where, style = Stroke(4f), alpha = p.line(1.2f, 0.3f))
        val out = p.ease(2.3f, 1.1f)
        if (out > 0f && out < 1f) drawCircle(g.best, dot + 14f + 70f * out, where, style = Stroke(4f), alpha = 1f - out)
    }
    // The rings are named where there is the most room between the places.
    val clear = (0 until 24).map { it * PI / 12 }.maxBy { a -> rings.minOf { ring -> marks.minOfOrNull { (turn, reach, dot) -> (at(turn, reach) - at(a, reach(ring))).getDistance() - dot } ?: 0f } }
    val named = p.line(0.8f, 0.4f)
    if (named > 0f) for (ring in rings) {
        val label = p.sheet.lay("${km(ring)}\u00A0km", Face.Small, 32f)
        val middle = at(clear, reach(ring))
        drawRect(g.color, Offset(middle.x - label.size.width / 2f - 10f, middle.y - label.size.height / 2f), Size(label.size.width + 20f, label.size.height.toFloat()), alpha = named)
        p.text("${km(ring)}\u00A0km", Face.Small, 32f, g.soft, middle.x, middle.y - label.size.height / 2f + label.firstBaseline, at = Pen.MIDDLE, alpha = named)
    }
    drawCircle(g.color, 41f, c)
    drawCircle(g.ink, 36f, c)
    drawCircle(g.color, 13f, c)
}

// ----- At home -----

/** A hundred marks, as many of them full as hundredths of the time were spent at home. */
private fun DrawScope.hundred(p: Pen, at: Rect, part: Int) {
    val g = p.ground
    val side = min(at.width, at.height)
    val cell = side / 10
    val corner = Offset(at.center.x - side / 2, at.center.y - side / 2)
    val come = p.line(0.4f, 1.4f)
    for (i in 0 until 100) {
        val c = corner + Offset((i % 10 + 0.5f) * cell, (i / 10 + 0.5f) * cell)
        val full = if (i < part) Out.transform(((come * 1.2f - i / 100f) * 6).coerceIn(0f, 1f)) else 0f
        if (full > 0f) drawCircle(g.mark, cell * (0.13f + 0.29f * full), c) else drawCircle(g.faint, cell * 0.13f, c)
    }
}

// ----- Away -----

/** A row for each month, a night after the other: a thin line at home, a bar for the nights away, and nothing where it is not known. */
private fun DrawScope.stays(p: Pen, at: Rect, y: Year, locale: Locale) {
    val g = p.ground
    val left = at.left + 52f
    val dx = (at.width - 52f) / 31
    val dy = at.height / 12
    fun x(day: LocalDate) = left + dx * (day.dayOfMonth - 0.5f)
    fun y(day: LocalDate) = at.top + dy * (day.monthValue - 0.5f)
    val come = p.line(0f, 0.4f)
    for (m in 1..12) {
        val month = YearMonth.of(y.year, m)
        p.text(Month.of(m).getDisplayName(NameStyle.NARROW_STANDALONE, locale).uppercase(locale), Face.Small, 32f, g.soft, at.left, at.top + dy * (m - 0.5f) + 11f, alpha = come)
        val drawn = left + dx * 31 * p.ease(0.15f + (m - 1) * 0.05f, 0.8f)
        for (d in 1..month.lengthOfMonth()) {
            val from = left + dx * (d - 1)
            if (month.atDay(d) in y.nights && from < drawn) drawLine(g.faint, Offset(from, at.top + dy * (m - 0.5f)), Offset(min(from + dx, drawn), at.top + dy * (m - 0.5f)), 4f)
        }
    }
    // The nights away in a row, each a bar; the longest stay is the one that stands out, and each of three nights or more says how many.
    val away = y.nights.filterValues { !it }.keys.sorted()
    val runs = ArrayList<MutableList<LocalDate>>()
    for (night in away) if (runs.lastOrNull()?.last()?.plusDays(1) == night) runs.last() += night else runs += mutableListOf(night)
    val high = min(30f, dy * 0.42f)
    runs.forEachIndexed { k, run ->
        val e = p.ease(1.1f + k * 0.1f, 0.5f)
        if (e <= 0f) return@forEachIndexed
        val color = if (run.first() == y.sojourn?.first) g.best else g.mark
        val parts = run.groupBy { it.monthValue }.values
        for (part in parts) drawRoundRect(color, Offset(x(part.first()) - high / 2, y(part.first()) - high / 2), Size(max(high, (x(part.last()) - x(part.first()) + high) * e), high), CornerRadius(high / 2))
        if (run.size < 3) return@forEachIndexed
        val end = parts.last().last()
        val count = run.size.toString()
        val room = x(end) + high / 2 + 14f + p.wide(count, Face.Strong, 36f) <= at.right
        p.text(count, Face.Strong, 36f, g.ink, if (room) x(end) + high / 2 + 14f else x(parts.last().first()) - high / 2 - 14f, y(end) + 13f, at = if (room) Pen.START else Pen.END, alpha = p.line(1.4f + k * 0.1f, 0.3f))
    }
}

// ----- The places one goes back to -----

internal class Top(val name: String, val under: String)

/** The places by rank, the last of them first: the first comes last, and is set the largest. */
private fun DrawScope.top(p: Pen, at: Rect, rows: List<Top>) {
    val g = p.ground
    // The first takes half as much room again.
    val slot = min(at.height / (rows.size + 0.5f), 290f)
    var y = at.top + (at.height - slot * (rows.size + 0.5f)) / 2
    rows.forEachIndexed { i, row ->
        val first = i == 0
        val high = if (first) slot * 1.5f else slot
        val mid = y + high / 2
        y += high
        val from = 0.35f + (rows.lastIndex - i) * 0.42f
        val e = p.ease(from, if (first) 0.9f else 0.7f)
        if (e <= 0f) return@forEachIndexed
        val alpha = p.line(from, 0.25f)
        val rank = if (first) 250f else 150f
        translate(top = (1f - e) * 80f) {
            val numeral = p.text("${i + 1}", Face.Giant, rank, g.ink, at.left - rank * 0.03f, mid + rank * 0.36f, alpha = alpha)
            val x = at.left + max(numeral + 34f, 150f)
            val name = if (first) p.fit(row.name, Face.Title, 92f, at.right - x).coerceAtLeast(64f) else 62f
            p.text(row.name, Face.Title, name, g.ink, x, mid - 2f, at.right - x, alpha = alpha)
            p.text(row.under, Face.Quiet, 44f, g.soft, x, mid + 58f, at.right - x, alpha = alpha)
        }
    }
}

// ----- The trip of the year -----

/** The trip as it is made, drawn from one end to the other, and then gone along both ways. */
private fun DrawScope.trace(p: Pen, at: Rect, u: Usual, names: Pair<String, String>?) {
    val g = p.ground
    val points = u.shape.takeIf { it.size > 1 } ?: listOf(u.a, u.b)
    // North at the top, and as wide as it is at that latitude.
    val k = cos(points.sumOf { it.lat } / points.size * PI / 180)
    val xs = points.map { it.lon * k }
    val ys = points.map { -it.lat }
    val box = Rect(at.left + 70f, at.top + 120f, at.right - 70f, at.bottom - 120f)
    val scale = min(box.width / (xs.max() - xs.min()).coerceAtLeast(1e-9), box.height / (ys.max() - ys.min()).coerceAtLeast(1e-9))
    val placed = points.indices.map { i -> Offset(box.center.x + ((xs[i] - (xs.max() + xs.min()) / 2) * scale).toFloat(), box.center.y + ((ys[i] - (ys.max() + ys.min()) / 2) * scale).toFloat()) }
    val path = Path().apply {
        moveTo(placed[0].x, placed[0].y)
        for (at in placed.drop(1)) lineTo(at.x, at.y)
    }
    val measure = PathMeasure().apply { setPath(path, false) }
    val e = p.ease(0.4f, 1.6f)
    if (e > 0f) drawPath(Path().also { measure.getSegment(0f, measure.length * e, it, true) }, g.mark, style = Stroke(18f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    // The trip was kept from its first place to its second, unless it is only ever made the other way.
    val turned = Geodesy.quick(points.first(), u.a) > Geodesy.quick(points.first(), u.b)
    val along = (0..48).map { measure.getPosition(measure.length * it / 48f) }
    val ends = listOf(placed.first() to 0.3f, placed.last() to 1.7f)
    for ((where, from) in ends) drawCircle(g.color, 36f * p.ease(from, 0.5f), where)
    // There and back, slower at each end, where it comes to rest inside the ring.
    if (!p.still) {
        val now = p.now
        if (now >= 2.4f) {
            val turn = ((now - 2.4f) / 5.6f) % 1f
            val here = measure.getPosition(measure.length * (1f - abs(2 * turn - 1f)).let { it * it * (3 - 2 * it) })
            drawCircle(g.color, 30f, here)
            drawCircle(g.best, 20f, here)
        }
    }
    ends.forEachIndexed { i, (where, from) ->
        val come = p.ease(from, 0.5f)
        if (come > 0f) drawCircle(g.mark, 20f * come, where, style = Stroke(18f * come))
        val name = names?.let { if ((i == 0) != turned) it.first else it.second } ?: return@forEachIndexed
        // Named above, under or beside it: where the least of the trip goes by.
        val wide = min(p.wide(name, Face.Heading, 46f), at.width * 0.7f)
        val middle = (where.x - wide / 2).coerceIn(at.left, at.right - wide)
        val spots = listOf(Offset(middle, where.y - 58f), Offset(middle, where.y + 90f), Offset(where.x + 52f, where.y + 16f), Offset(where.x - 52f - wide, where.y + 16f))
            .filter { it.x >= at.left && it.x + wide <= at.right && it.y - 46f >= at.top && it.y + 14f <= at.bottom }
        val spot = spots.minByOrNull { s -> Rect(s.x, s.y - 46f, s.x + wide, s.y + 14f).inflate(16f).let { box -> along.count { box.contains(it) } } } ?: return@forEachIndexed
        p.text(name, Face.Heading, 46f, g.ink, spot.x, spot.y, wide, alpha = p.line(from + 0.1f, 0.3f))
    }
}

// ----- The lines -----

/** The lines taken the most, each with its badge and a bar as long as it was taken often. */
private fun DrawScope.lines(p: Pen, at: Rect, rows: List<Pair<LineSign, String>>, shares: List<Float>) {
    val g = p.ground
    val slot = min(at.height / rows.size, 200f)
    val first = at.top + (at.height - slot * rows.size) / 2
    val badge = rows.maxOf { p.badge(it.first, 104f) }
    val count = rows.maxOf { p.wide(it.second, Face.Heading, 46f) }
    rows.forEachIndexed { i, (line, times) ->
        val mid = first + slot * (i + 0.5f)
        val come = p.line(0.2f + i * 0.1f, 0.3f)
        p.badge(line, at.left, mid, 104f, badge, come)
        val from = at.left + badge + 30f
        val long = max(30f, (at.right - from - count - 22f) * shares[i] * p.ease(0.3f + i * 0.1f, 0.9f))
        drawRoundRect(g.mark, Offset(from, mid - 15f), Size(long, 30f), CornerRadius(15f), alpha = come)
        p.text(times, Face.Heading, 46f, g.ink, from + long + 22f, mid + 16f, alpha = come)
    }
}

// ----- The days of the week -----

/** A bar for each day of the week, as tall as one goes far on it; the one that stands out says how far. */
private fun DrawScope.week(p: Pen, at: Rect, values: List<Double>, best: Int, names: List<String>, told: String) {
    val g = p.ground
    val base = at.bottom - 74f
    val top = at.top + 80f
    val slot = at.width / values.size
    val bar = min(slot - 32f, 124f)
    val most = values.max().coerceAtLeast(1.0)
    drawLine(g.faint, Offset(at.left, base), Offset(at.right, base), 3f)
    values.forEachIndexed { i, v ->
        val x = at.left + slot * i + (slot - bar) / 2
        p.text(names[i], Face.Quiet, 40f, g.soft, x + bar / 2, base + 56f, at = Pen.MIDDLE, alpha = p.line(0.1f + i * 0.05f, 0.3f))
        if (v <= 0) return@forEachIndexed
        val tall = max(12f, (base - top) * (v / most).toFloat()) * p.ease(0.25f + i * 0.07f, 0.9f)
        if (tall <= 0f) return@forEachIndexed
        val round = CornerRadius(min(18f, tall))
        drawPath(Path().apply { addRoundRect(RoundRect(x, base - tall, x + bar, base, round, round, CornerRadius.Zero, CornerRadius.Zero)) }, if (i == best) g.best else g.mark)
        if (i == best) p.text(told, Face.Strong, 40f, g.ink, (x + bar / 2).coerceIn(at.left + p.wide(told, Face.Strong, 40f) / 2, at.right - p.wide(told, Face.Strong, 40f) / 2), base - tall - 22f, at = Pen.MIDDLE, alpha = p.line(1.2f, 0.3f))
    }
}

// ----- The hours of the day -----

/**
 * The day as a dial, midnight at the top: a spoke for each hour, as long as one sets off in it often. The sun where one
 * set off the earliest, the moon where one came back the latest.
 */
private fun DrawScope.dial(p: Pen, at: Rect, counts: List<Int>, best: Int, early: Double?, late: Double?, names: List<String>) {
    val g = p.ground
    val c = at.center
    val far = min(at.width, at.height) / 2 - 96f
    val near = far * 0.36f
    val most = counts.max().coerceAtLeast(1)
    fun at(turn: Double, reach: Float) = Offset(c.x + reach * cos(turn).toFloat(), c.y + reach * sin(turn).toFloat())
    val face = p.ease(0f, 0.8f)
    drawCircle(g.faint, (near - 20f) * face, c, style = Stroke(3f))
    // The ring the hour one sets off in the most reaches.
    drawCircle(g.faint, (far + 18f) * face, c, style = Stroke(3f))
    names.forEachIndexed { i, name ->
        val turn = (i * 90 - 90) * PI / 180
        drawLine(g.ink, at(turn, far + 8f), at(turn, far + 28f), 3f, alpha = p.line(0.3f, 0.4f) * 0.5f)
        val where = at(turn, far + 66f)
        p.text(name, Face.Small, 32f, g.soft, where.x, where.y + 11f, at = Pen.MIDDLE, alpha = p.line(0.3f, 0.4f))
    }
    val wide = (2 * PI * near / 24 * 0.6).toFloat()
    counts.forEachIndexed { hour, n ->
        val turn = ((hour + 0.5) * 15 - 90) * PI / 180
        if (n == 0) return@forEachIndexed drawCircle(g.faint, 5f, at(turn, near))
        val e = p.ease(0.25f + hour * 0.035f, 0.8f)
        if (e <= 0f) return@forEachIndexed
        // The longest is the one that stands out: by its length, and by its color.
        drawLine(if (hour == best) g.best else g.mark, at(turn, near), at(turn, near + max(1f, (far - near - wide / 2) * n / most) * e), wide, StrokeCap.Round)
    }
    val come = p.line(2.2f, 0.4f)
    for ((minutes, icon) in listOf(early to Icons.SunHorizon, late to Icons.Moon)) {
        val where = at(((minutes ?: continue) / 4 - 90) * PI / 180, near - 20f - 62f)
        p.icon(icon, where.x - 28f, where.y - 28f, 56f, g.ink, come)
    }
}

// ----- The longest day -----

/** The year from left to right, each day as tall as one went far on it; the longest stands out, a dot over it. */
private fun DrawScope.skyline(p: Pen, at: Rect, y: Year, locale: Locale) {
    val g = p.ground
    val base = at.bottom - 62f
    val top = at.top + 60f
    val first = LocalDate.of(y.year, 1, 1)
    val n = first.lengthOfYear()
    val slot = at.width / n
    val most = sqrt(y.days.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0)
    val come = p.line(0.25f, 1.4f)
    drawLine(g.faint, Offset(at.left, base), Offset(at.right, base), 3f)
    for (m in 1..12) {
        val month = YearMonth.of(y.year, m)
        p.text(Month.of(m).getDisplayName(NameStyle.NARROW_STANDALONE, locale).uppercase(locale), Face.Small, 32f, g.soft, at.left + slot * (month.atDay(1).dayOfYear - 1 + month.lengthOfMonth() / 2f), base + 48f, at = Pen.MIDDLE, alpha = p.line(0.1f, 0.4f))
    }
    for ((day, meters) in y.days) {
        if (meters <= 0) continue
        val i = day.dayOfYear - 1
        val here = Out.transform(((come * 1.2f - i.toFloat() / n) * 5).coerceIn(0f, 1f))
        if (here <= 0f) continue
        // Square roots, as in the calendar: one journey does not flatten the other days.
        val tall = ((base - top) * sqrt(meters) / most).toFloat().coerceAtLeast(3f) * here
        if (day != y.longest?.day) {
            drawRect(g.mark, Offset(at.left + slot * i, base - tall), Size(slot + 0.6f, tall))
            continue
        }
        val wide = max(slot * 3, 9f)
        val x = at.left + slot * (i + 0.5f)
        drawRect(g.best, Offset(x - wide / 2, base - tall), Size(wide, tall))
        drawCircle(g.best, 11f * p.ease(1.7f, 0.5f), Offset(x, base - tall - 26f))
    }
}

// ----- The records -----

internal class Feat(val icon: ImageVector, val name: String, val told: String)

private fun DrawScope.feats(p: Pen, at: Rect, rows: List<Feat>) {
    val g = p.ground
    val slot = min(at.height / rows.size, 220f)
    val first = at.top + (at.height - slot * rows.size) / 2
    rows.forEachIndexed { i, row ->
        val mid = first + slot * (i + 0.5f)
        val from = 0.3f + i * 0.12f
        val e = p.ease(from, 0.7f)
        if (e <= 0f) return@forEachIndexed
        val alpha = p.line(from, 0.3f)
        translate(top = (1f - e) * 56f) {
            p.icon(row.icon, at.left, mid - 38f, 76f, g.ink, alpha)
            p.text(row.name, Face.Heading, 49f, g.ink, at.left + 108f, mid - 8f, at.width - 108f, alpha = alpha)
            p.text(row.told, Face.Quiet, 46f, g.soft, at.left + 108f, mid + 52f, at.width - 108f, alpha = alpha)
        }
    }
}

// ----- The bands that close -----

/** What is written in the bands. */
internal class Bands(val title: String, val far: String, val unit: String, val places: String, val towns: String?, val moving: String, val line: String?, val day: String, val best: String) {
    val spoken: String get() = listOfNotNull(title, "$far $unit", places, towns, moving, line, day, best).filter { it.isNotEmpty() }.joinToString(", ")
}

private fun bands(res: Resources, model: AppModel, story: YearStory, locale: Locale): Bands {
    val y = story.year
    val num = model.graph.locale
    val (far, unit) = far(model, y.totals.allMeters)
    val spots = y.spots.size
    return Bands(
        res.getString(R.string.year_title, y.year), far, unit, res.getQuantityString(R.plurals.tale_spots, spots, whole(spots.toDouble(), num)),
        story.towns.size.takeIf { it > 1 }?.let { res.getQuantityString(R.plurals.year_towns, it, it) },
        "${whole(y.totals.allSeconds / 3600, num)} h ${res.getString(R.string.tale_moving)}",
        y.lines.firstOrNull()?.takeIf { it.times >= 5 }?.let { "${it.line.name} × ${it.times}" },
        y.longest?.let { dayOf(it.day, locale) }.orEmpty(), y.longest?.let { res.getString(R.string.tale_best, model.graph.format.distance(it.meters).toString()) }.orEmpty(),
    )
}

/**
 * The four bands, each with a figure of the year, which comes up from behind the band under it. [top] and [bottom]:
 * what the system draws over it. In a picture, it is signed.
 */
private fun DrawScope.closing(p: Pen, y: Year, w: Bands, top: Float, bottom: Float) {
    val wide = min(size.width - 2 * EDGE, COLUMN)
    val left = (size.width - wide) / 2
    val right = left + wide
    val heights = listOf(0.30f, 0.21f, 0.21f, 0.28f).map { it * (size.height - top - bottom) }
    var at = 0f
    fun text(t: String, face: Face, size: Float, color: Color, x: Float, base: Float, width: Float = wide, end: Boolean = false): Float =
        p.text(t, face, p.fit(t, face, size, width), color, x, base, at = if (end) Pen.END else Pen.START)
    heights.forEachIndexed { i, h ->
        val from = at
        val tall = h + (if (i == 0) top else 0f) + (if (i == 3) bottom else 0f)
        val ground = p.grounds[i]
        drawRect(ground.color, Offset(0f, from), Size(size.width, tall + 1))
        val foot = from + (if (i == 0) top else 0f) + h
        clipRect(0f, from, size.width, from + tall) {
            translate(top = (1f - p.ease(0.1f + i * 0.1f, 0.9f)) * tall) {
                when (i) {
                    0 -> {
                        text(w.title, Face.Title, 60f, ground.ink, left, foot - h + 96)
                        if (p.picture) text("BeyondMaps", Face.Title, 44f, ground.ink, right, foot - h + 96, end = true)
                        val end = text(w.far, Face.Giant, 300f, ground.ink, left - 12, foot - 56, min(wide, 1080f - 2 * EDGE) - 150)
                        text(w.unit, Face.Number, 84f, ground.ink, left + end + 4, foot - 56)
                    }
                    1 -> {
                        text(w.places, Face.Giant, 132f, ground.ink, left - 5, from + h / 2 + if (w.towns != null) 4 else 46)
                        w.towns?.let { text(it, Face.Title, 66f, ground.soft, left, from + h / 2 + 96) }
                    }
                    2 -> {
                        text(w.moving, Face.Giant, 132f, ground.ink, left - 5, from + h / 2 + if (w.line != null) 4 else 46)
                        w.line?.let { text(it, Face.Title, 66f, ground.ink, left, from + h / 2 + 96) }
                    }
                    else -> {
                        calendar(y, Rect(left - 8, from + 44, right + 8, foot - 150), p.line(0.5f, 1.5f), ground.mark, ground.faint, ground.ink, best = y.longest?.day)
                        text(w.day, Face.Title, 58f, ground.ink, left, foot - 62)
                        text(w.best, Face.Title, 40f, ground.soft, right, foot - 62, end = true)
                    }
                }
            }
        }
        at += tall
    }
}

private const val WORLD_M = 40_075_000.0

/** How many times around the world are drawn. */
private const val LAPS = 3

/** Home, in the middle of its rings. */
private const val CORE = 54f
