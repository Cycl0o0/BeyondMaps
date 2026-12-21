package org.beyondmaps.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.core.Feat
import org.beyondmaps.core.Format
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Travel
import org.beyondmaps.data.Settings
import org.beyondmaps.history.Haunt
import org.beyondmaps.history.YearStory
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

// ----- What the person asks of a year -----

fun AppModel.openYear(year: Int = yearToTell()) {
    if (guidance.value != null || !yearInSeason()) return
    val p = YearPanel(year)
    push(p)
    viewModelScope.launch { p.years = graph.days.years() }
    showYear(p, year)
}

/** The year one looks back on: the one that ends, and in January the one that just did. */
fun yearToTell(today: LocalDate = LocalDate.now()): Int = if (today.monthValue == 1) today.year - 1 else today.year

/**
 * When years are told: from the sixth of November to the sixth of January, both days included. Outside those dates the
 * year's story is nowhere in the app, neither offered nor opened.
 */
fun yearInSeason(today: LocalDate = LocalDate.now()): Boolean = when (today.month) {
    Month.NOVEMBER -> today.dayOfMonth >= 6
    Month.DECEMBER -> true
    Month.JANUARY -> today.dayOfMonth <= 6
    else -> false
}

fun AppModel.showYear(p: YearPanel, year: Int) {
    p.year = year
    p.story = null
    p.job?.cancel()
    p.job = viewModelScope.launch {
        graph.days.year(year).collect { story ->
            p.story = story
            if (story.read == null && p.framed != year && panel === p) {
                p.framed = year
                frame(story)
            }
        }
    }
}

/** The country one lives in fills the map; what is beyond it is a gesture away. */
private fun AppModel.frame(story: YearStory) {
    val home = story.year.home ?: return
    val near = story.year.spots.filter { Geodesy.quick(it.at, home) < 25_000 }.map { it.at }
    if (near.size > 1) map.fit(near, maxZoom = 13.5) else map.goTo(home, 11.0)
}

/** A month of the year in the calendar, with the last day something was recorded on. */
fun AppModel.openMonth(p: YearPanel, month: Int) {
    val day = p.story?.year?.days?.keys?.lastOrNull { it.monthValue == month } ?: return
    openCalendar(TimelinePanel(day))
}

// ----- The year in the card -----

@Composable
fun YearHead(model: AppModel, p: YearPanel) {
    val story = p.story
    val y = story?.year
    val locale = LocalConfiguration.current.locales[0]
    val under = when {
        y == null || story.read != null -> stringResource(R.string.year_reading)
        y.days.isEmpty() -> stringResource(R.string.nothing_recorded)
        else -> listOfNotNull(
            model.graph.format.distance(y.totals.allMeters).toString(),
            pluralStringResource(R.plurals.places, y.spots.size, y.spots.size),
            y.first?.takeIf { it.dayOfYear > 15 }?.let { stringResource(R.string.year_since, dayOf(it, locale)) },
        ).joinToString(" · ")
    }
    TitleHead(stringResource(R.string.year_title, p.year), under, onClose = { model.back() }) {
        val years = p.years
        if (years != null && p.year > years.first) DiscButton(Icons.Back, stringResource(R.string.year_before), ink = tints.tint) { model.showYear(p, p.year - 1) }
        if (years != null && p.year < years.last) DiscButton(Icons.Forward, stringResource(R.string.year_after), ink = tints.tint) { model.showYear(p, p.year + 1) }
    }
}

/** `3 janvier`, `January 3`; in French the first of a month is written `1er`. */
internal fun dayOf(date: LocalDate, locale: java.util.Locale): String = DateTimeFormatter.ofPattern(if (locale.language != "fr") "MMMM d" else if (date.dayOfMonth == 1) "d'er' MMMM" else "d MMMM", locale).format(date)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YearBody(model: AppModel, p: YearPanel, s: Settings, padding: PaddingValues) {
    val story = p.story
    val t = tints
    val f = model.graph.format
    val locale = LocalConfiguration.current.locales[0]
    LazyColumn(contentPadding = padding) {
        if (story == null) {
            item("wait") { WaitingRows(4) }
            return@LazyColumn
        }
        val y = story.year
        if (story.read == null && !y.full) item("short") {
            val since = y.first
            Notice(
                if (since == null) stringResource(R.string.year_empty, p.year) else stringResource(R.string.year_short, dayOf(since, locale)),
                Modifier.padding(top = 4.dp, bottom = 8.dp), Icons.Past, stringResource(R.string.year_import),
            ) { model.openHistorySettings() }
        }
        if (story.read != null || y.full) item("play") {
            val ready = story.read == null
            WordButton(stringResource(R.string.year_play), Modifier.padding(horizontal = 18.dp).padding(top = 2.dp, bottom = 8.dp).fillMaxWidth(), Icons.Play, ground = if (ready) t.action else t.fill, ink = if (ready) t.onAction else t.soft, enabled = ready) { model.telling = story }
        }
        if (story.read == null && y.full) item("glance") { Glance(model, y) }
        if (story.read != null || y.days.isNotEmpty()) item("months") {
            MonthChart(y.months, story.read, { f.distance(it).toString() }, Modifier.padding(horizontal = 18.dp).padding(top = 6.dp)) { model.openMonth(p, it) }
        }
        val ways = y.totals.meters.entries.filter { it.key != Travel.Unknown && it.value >= 100 }.sortedByDescending { it.value }
        if (ways.isNotEmpty()) item("ways") {
            Heading(stringResource(R.string.ways), Modifier.padding(top = 16.dp))
            val most = ways.first().value
            for ((way, meters) in ways) Amount(way.icon, stringResource(way.label), f.distance(meters).toString(), hours(y.totals.seconds[way] ?: 0.0, model.graph.locale), (meters / most).toFloat())
        }
        if (story.read == null) {
            val feats = listOfNotNull(
                y.longest?.let { Triple(Icons.Calendar, R.string.year_longest, it) }, y.walked?.let { Triple(Icons.Walk, R.string.year_walked, it) }, y.farthest?.let { Triple(Icons.Globe, R.string.year_far, it) },
            )
            val records = records(y)
            if (feats.isNotEmpty() || records.isNotEmpty()) item("feats") {
                Heading(stringResource(R.string.year_feats), Modifier.padding(top = 16.dp))
                for ((icon, name, feat) in feats) FeatRow(model, icon, stringResource(name), feat, if (name == R.string.year_far) story.far else null)
                y.streak?.let { DayRow(model, Icons.Trophy, stringResource(R.string.year_streak), pluralStringResource(R.plurals.year_days, it.days, it.days), null, it.first) }
                // Told from the evening it began, not the morning after.
                y.sojourn?.let { DayRow(model, Icons.Hotel, stringResource(R.string.year_sojourn), pluralStringResource(R.plurals.year_nights, it.nights, it.nights), story.sojourn, it.first.minusDays(1)) }
                for (r in records) RecordRow(model, r)
            }
            if (y.trips >= HABITS || y.usual != null) item("habits") { Habits(model, story) }
            if (y.lines.isNotEmpty()) item("lines") {
                Heading(stringResource(R.string.year_lines), Modifier.padding(top = 16.dp))
                FlowRow(Modifier.padding(horizontal = 18.dp, vertical = 4.dp), Arrangement.spacedBy(16.dp), Arrangement.spacedBy(10.dp)) {
                    for (r in y.lines.take(12)) Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        LineBadge(r.line.name, null, r.line.color, r.line.ink)
                        Text(pluralStringResource(R.plurals.times, r.times, r.times), style = Type.figures, color = t.soft)
                    }
                }
            }
        }
        if (story.haunts.isNotEmpty()) {
            item("places") { Heading(stringResource(R.string.places_seen), Modifier.padding(top = 16.dp)) }
            items(story.haunts, key = { it.at.latLon() }) { h: Haunt -> HauntRow(model, h) { model.openHaunt(h) } }
        }
        if (story.towns.size > 1) item("towns") {
            Heading(pluralStringResource(R.plurals.year_towns, story.towns.size, story.towns.size), Modifier.padding(top = 16.dp))
            Text(story.towns.joinToString(" · "), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = Type.body)
        }
    }
}

/** Trips enough for habits to show. */
internal const val HABITS = 20

/** A record of the year: what it is, its figure in words, and its day. */
internal class Record(val icon: androidx.compose.ui.graphics.vector.ImageVector, val name: Int, val best: org.beyondmaps.core.Best)

internal fun records(y: org.beyondmaps.core.Year): List<Record> = listOfNotNull(
    y.farthestTrip?.let { Record(Icons.Path, R.string.year_farthest_trip, it) },
    y.longestWalk?.let { Record(Icons.Walk, R.string.year_longest_walk, it) },
    y.longestRide?.let { Record(Icons.Bike, R.string.year_longest_ride, it) },
    y.fastest?.let { Record(Icons.Gauge, R.string.year_fastest, it) },
    y.highest?.let { Record(Icons.Mountain, R.string.year_highest, it) },
    y.earliest?.let { Record(Icons.SunHorizon, R.string.year_earliest, it) },
    y.latest?.let { Record(Icons.Moon, R.string.year_latest, it) },
)

/** The figure of a record: `612 km`, `298 km/h`, `1 853 m`, `05:12`. */
@Composable
internal fun recordFigure(model: AppModel, r: Record): String {
    val f = model.graph.format
    val v = r.best.value
    return when (r.name) {
        R.string.year_farthest_trip, R.string.year_longest_walk, R.string.year_longest_ride -> f.distance(v).toString()
        R.string.year_fastest -> f.speed(v).toString()
        R.string.year_highest -> height(model, v)
        else -> clock(v)
    }
}

/** How a record was made, when it says something: `en train`, `à vélo`. */
@Composable
internal fun recordWay(r: Record): String? = when (r.name) {
    R.string.year_farthest_trip, R.string.year_fastest -> r.best.travel?.let { by(it, r.best.value.takeIf { r.name == R.string.year_fastest }) }
    else -> null
}

/** `en train`, `à pied`: a trip by public transport faster than 150 km/h is one by train. */
@Composable
internal fun by(travel: Travel, speed: Double? = null): String = stringResource(byWord(travel, speed))

internal fun byWord(travel: Travel, speed: Double? = null): Int = when (travel) {
    Travel.Walk -> R.string.by_walk
    Travel.Run -> R.string.by_run
    Travel.Cycle -> R.string.by_cycle
    Travel.Drive -> R.string.by_drive
    Travel.Transit -> if ((speed ?: 0.0) > 42) R.string.by_train else R.string.by_transit
    Travel.Plane, Travel.Unknown -> R.string.by_plane
}

/** `05:12`, from minutes of the day. */
internal fun clock(minutes: Double): String = String.format(java.util.Locale.ROOT, "%02d:%02d", (minutes / 60).toInt() % 24, minutes.toInt() % 60)

/** `1 853 m`, or feet: as high as it is, with the thousands apart. */
internal fun height(model: AppModel, meters: Double): String =
    if (model.graph.format.units == org.beyondmaps.core.Units.Imperial) String.format(model.graph.locale, "%,d\u00A0ft", (meters / 0.3048).toLong()) else String.format(model.graph.locale, "%,d\u00A0m", meters.toLong())

/** `8 h`, `8:00`: the hour one sets off at most. */
@Composable
internal fun hourWord(hour: Int): String = hourWord(hour, LocalConfiguration.current.locales[0])

internal fun hourWord(hour: Int, locale: java.util.Locale): String = if (locale.language == "fr") "$hour\u00A0h" else "$hour:00"

/** The weekday one goes farthest on, from Monday at 0; null when every day is the same. */
internal fun bestWeekday(y: org.beyondmaps.core.Year): Int? = y.weekdays.indices.maxByOrNull { y.weekdays[it] }?.takeIf { y.weekdays[it] > 0 }

/** The hour most trips begin at. */
internal fun peakHour(y: org.beyondmaps.core.Year): Int? = y.departures.indices.maxByOrNull { y.departures[it] }?.takeIf { y.departures[it] > 0 }

@Composable
private fun RecordRow(model: AppModel, r: Record) {
    val locale = LocalConfiguration.current.locales[0]
    ListRow(
        stringResource(r.name), under = { Under(listOfNotNull(recordFigure(model, r), recordWay(r), dayOf(r.best.day, locale)).joinToString(" · ")) },
        lead = { IconDisc(r.icon, ground = tints.fill, ink = tints.tint) }, onClick = { model.openTimeline(r.best.day) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) },
    )
}

/** A record that lasted: how long, where when it is known, and the day it began, which a touch opens. */
@Composable
private fun DayRow(model: AppModel, icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, figure: String, where: String?, from: LocalDate) {
    val locale = LocalConfiguration.current.locales[0]
    ListRow(
        name, under = { Under(listOfNotNull(figure, where, stringResource(R.string.year_from, dayOf(from, locale))).joinToString(" · ")) },
        lead = { IconDisc(icon, ground = tints.fill, ink = tints.tint) }, onClick = { model.openTimeline(from) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) },
    )
}

/** The figures of the year side by side: trips, days out, the time at home, and the nights away. */
@Composable
private fun Glance(model: AppModel, y: org.beyondmaps.core.Year) {
    val locale = model.graph.locale
    fun n(v: Int) = String.format(locale, "%,d", v)
    val home = y.atHome?.let { java.text.NumberFormat.getPercentInstance(locale).format(it) }
    val tiles = listOfNotNull(
        n(y.trips) to pluralStringResource(R.plurals.year_trips, y.trips, n(y.trips)),
        n(y.out) to pluralStringResource(R.plurals.year_out, y.out, n(y.out)),
        home?.let { it to stringResource(R.string.year_home_share, it) },
        y.nightsAway.takeIf { it > 0 }?.let { n(it) to pluralStringResource(R.plurals.year_nights_away, it, n(it)) },
    )
    BoxWithConstraints(Modifier.padding(horizontal = 14.dp, vertical = 6.dp).fillMaxWidth()) {
        // Four of them go two by two where they would not hold side by side.
        val across = if (tiles.size == 4 && maxWidth < 520.dp) 2 else tiles.size
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in tiles.chunked(across)) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                for ((figure, words) in row) Stat(figure, words, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

/** A figure set large, and the words that go with it, which begin with it. */
@Composable
private fun Stat(figure: String, words: String, modifier: Modifier) {
    val t = tints
    Column(modifier.clip(org.beyondmaps.ui.theme.Corners.button).background(t.fill).padding(horizontal = 12.dp, vertical = 10.dp).semantics(mergeDescendants = true) { contentDescription = words }) {
        Text(figure, style = Type.number, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
        Text(words.removePrefix(figure).trim(), style = Type.small, color = t.soft, maxLines = 2, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** The days of the week and the hours of the day, as far as one goes and as often as one sets off. */
@Composable
private fun Habits(model: AppModel, story: YearStory) {
    val t = tints
    val y = story.year
    val locale = LocalConfiguration.current.locales[0]
    Column {
        Heading(stringResource(R.string.year_habits), Modifier.padding(top = 16.dp))
        // The trip made the most: how often, between which places, and how.
        y.usual?.let { u ->
            val told = listOfNotNull(pluralStringResource(R.plurals.times, u.times, u.times), story.usual?.let { "${it.first} ↔ ${it.second}" }, by(u.travel)).joinToString(" · ")
            ListRow(stringResource(R.string.year_usual), under = { Under(told, lines = 2) }, lead = { IconDisc(Icons.Swap, ground = t.fill, ink = t.tint) })
        }
        if (y.trips < HABITS) return@Column
        val day = bestWeekday(y)
        val names = java.time.DayOfWeek.entries.map { it.getDisplayName(TextStyle.NARROW_STANDALONE, locale).uppercase(locale) }
        Bars(y.weekdays, day, names, 1, Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
        if (day != null) Text(
            stringResource(R.string.year_weekday, java.time.DayOfWeek.of(day + 1).getDisplayName(TextStyle.FULL, locale).let { if (locale.language == "fr") it else it.replaceFirstChar { c -> c.uppercase() } }, model.graph.format.distance(y.weekdays[day]).toString()),
            Modifier.padding(horizontal = 18.dp), style = Type.body,
        )
        val hour = peakHour(y)
        Bars(y.departures.map { it.toDouble() }, hour, (0 until 24 step 6).map { hourWord(it) }, 6, Modifier.padding(horizontal = 18.dp).padding(top = 16.dp, bottom = 6.dp))
        if (hour != null) Text(stringResource(R.string.year_hour, hourWord(hour)), Modifier.padding(horizontal = 18.dp), style = Type.body, color = t.text)
    }
}

/**
 * Bars side by side, the one that stands out in the accent. A name under each bar, or, [every] bars, one that starts under
 * the first of them: the hours of a day are told every six.
 */
@Composable
private fun Bars(values: List<Double>, best: Int?, names: List<String>, every: Int, modifier: Modifier = Modifier) {
    val t = tints
    val quiet = t.absent
    val top = values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    Column(modifier.fillMaxWidth().clearAndSetSemantics { }) {
        Canvas(Modifier.fillMaxWidth().height(64.dp)) {
            val slot = size.width / values.size
            val bar = minOf(slot - (if (values.size > 12) 2 else 5).dp.toPx(), 26.dp.toPx())
            drawLine(t.line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            values.forEachIndexed { i, v ->
                if (v <= 0) return@forEachIndexed
                val tall = (size.height * (v / top)).toFloat().coerceAtLeast(3.dp.toPx())
                val r = CornerRadius(minOf(4.dp.toPx(), bar / 2))
                val x = i * slot + (slot - bar) / 2
                drawPath(Path().apply { addRoundRect(RoundRect(x, size.height - tall, x + bar, size.height, r, r, CornerRadius.Zero, CornerRadius.Zero)) }, if (i == best) t.mark else quiet)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            for (n in names) Text(n, Modifier.weight(every.toFloat()), style = Type.small, color = t.soft, textAlign = if (every == 1) TextAlign.Center else TextAlign.Start, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun FeatRow(model: AppModel, icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, feat: Feat, where: String?) {
    val locale = LocalConfiguration.current.locales[0]
    val far = model.graph.format.distance(feat.meters).toString()
    ListRow(
        name, under = { Under(listOfNotNull(where, far, dayOf(feat.day, locale)).joinToString(" · ")) },
        lead = { IconDisc(icon, ground = tints.fill, ink = tints.tint) }, onClick = { model.openTimeline(feat.day) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) },
    )
}

/**
 * The twelve months side by side, as tall as one went far. Those still being read grow as they come. A touch names a
 * month; another one on the same month opens it.
 */
@Composable
fun MonthChart(months: List<Double>, read: Float?, say: (Double) -> String, modifier: Modifier = Modifier, onOpen: (Int) -> Unit) {
    val t = tints
    val locale = LocalConfiguration.current.locales[0]
    val quiet = t.absent
    val top = months.max().coerceAtLeast(1.0)
    val best = months.indexOf(top).takeIf { top > 1 && read == null }
    var picked by remember { mutableStateOf<Int?>(null) }
    val told = picked ?: best
    fun name(m: Int) = Month.of(m + 1).getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.uppercase() }
    Column(modifier.semantics { contentDescription = months.indices.filter { months[it] > 0 }.joinToString { "${name(it)} ${say(months[it])}" } }) {
        Row(Modifier.fillMaxWidth().height(24.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(told?.let { "${name(it)} · ${say(months[it])}" } ?: "", style = Type.figures)
            if (picked != null && months[picked!!] > 0) Icon(Icons.Forward, null, Modifier.size(14.dp), t.tint)
        }
        Canvas(
            Modifier.fillMaxWidth().height(84.dp).padding(top = 6.dp).pointerInput(months) {
                detectTapGestures { at -> (at.x / size.width * 12).toInt().coerceIn(0, 11).let { m -> if (m == picked && months[m] > 0) onOpen(m + 1) else picked = m } }
            },
        ) {
            val slot = size.width / 12
            val bar = minOf(slot - 5.dp.toPx(), 26.dp.toPx())
            drawLine(t.line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            months.forEachIndexed { m, meters ->
                // Square roots, as in the calendar: one journey does not flatten the other months.
                val tall = (size.height * kotlin.math.sqrt(meters / top)).toFloat()
                if (meters <= 0) return@forEachIndexed
                val r = CornerRadius(5.dp.toPx())
                val x = m * slot + (slot - bar) / 2
                drawPath(Path().apply { addRoundRect(RoundRect(x, size.height - tall.coerceAtLeast(4.dp.toPx()), x + bar, size.height, r, r, CornerRadius.Zero, CornerRadius.Zero)) }, if (m == told) t.mark else quiet)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp).clearAndSetSemantics { }) {
            for (m in 1..12) Text(Month.of(m).getDisplayName(TextStyle.NARROW_STANDALONE, locale).uppercase(locale), Modifier.weight(1f), style = Type.small, color = t.soft, textAlign = TextAlign.Center)
        }
    }
}

/** At the turn of the year, on the home card: the year is ready to be told. */
@Composable
fun YearRow(model: AppModel, onHide: () -> Unit) {
    val year = yearToTell()
    ListRow(
        stringResource(R.string.year_title, year), under = { Under(stringResource(R.string.year_about)) }, lead = { IconDisc(Icons.Play) }, onClick = { model.openYear(year) },
        trailing = { DiscButton(Icons.Close, stringResource(R.string.year_hide), ground = Color.Transparent, ink = tints.soft, size = 28.dp, onClick = onHide) },
    )
}
