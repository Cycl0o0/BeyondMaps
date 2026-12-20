package org.beyondmaps.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Expected
import org.beyondmaps.core.Forecasts
import org.beyondmaps.core.Outlook
import org.beyondmaps.core.Reading
import org.beyondmaps.core.Sky
import org.beyondmaps.core.WeatherDay
import org.beyondmaps.core.WeatherHour
import org.beyondmaps.core.WeatherNow
import org.beyondmaps.core.WeatherPlace
import org.beyondmaps.data.Weather
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

// The weather is AccuWeather's. Its terms decide three things here: its logo, with a way to its site, is on every
// screen that shows one of its figures; its words and figures are written as they come; and nothing else is mixed in.

/**
 * The two drawings of AccuWeather's logo: in a line and, where a line has no room, stacked. Its guidelines keep the
 * first for widths of 110 and more and the second for 40 and more, and whoever places one leaves around it half the
 * height of its sun, or a quarter of the width of its sun when stacked (licenses/accuweather.txt).
 */
enum class Mark(val width: Dp, val day: Int, val night: Int) {
    Line(114.dp, R.drawable.aw_rgb_r, R.drawable.aw_white_r),
    Stacked(40.dp, R.drawable.aw_stacked_rgb_r, R.drawable.aw_stacked_white_r),
}

/** AccuWeather's logo, which leads to its site: its own drawing, in color on a light ground and in white on a dark one. */
@Composable
fun AccuWeatherMark(shape: Mark, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val label = stringResource(R.string.weather_site)
    Box(modifier.tap(shape = Corners.badge) { context.open(Intent(Intent.ACTION_VIEW, Weather.SITE.toUri())) }.semantics { contentDescription = label }, Alignment.Center) {
        Image(painterResource(if (tints.dark) shape.night else shape.day), null, Modifier.width(shape.width))
    }
}

/** The logo at the end of a panel's title, before the button that closes it: in a line, unless the title would have no room left. */
@Composable
fun HeadMark() {
    val density = LocalDensity.current
    val narrow = LocalWindowInfo.current.containerSize.width / density.density / density.fontScale < 360
    AccuWeatherMark(if (narrow) Mark.Stacked else Mark.Line, Modifier.padding(end = 2.dp).heightIn(min = 48.dp).padding(horizontal = 9.dp))
}

/** The logo at the end of a row of its figures, which need the width: it is touched apart from the row. */
@Composable
fun RowMark() = AccuWeatherMark(Mark.Stacked, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp))

private fun zoneOf(place: WeatherPlace?): ZoneId = place?.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

/** A figure before its unit, with the decimals that mean something: `4,8 km`, `996 mb`, `29.41 inHg`. */
private fun figure(r: Reading, locale: Locale): String {
    val digits = when {
        r.unit == "inHg" -> 2
        r.value >= 100 || r.value == Math.rint(r.value) -> 0
        else -> 1
    }
    return "${String.format(locale, "%.${digits}f", r.value)}\u00A0${r.unit}"
}

@Composable
private fun percent(value: Int) = stringResource(R.string.weather_percent, value)

/** The chance of rain or snow, with the drop that says what the figure is. */
@Composable
private fun Chance(value: Int?, modifier: Modifier = Modifier) {
    val told = value?.let { stringResource(R.string.weather_chance, it) }
    Row(modifier.semantics { if (told != null) contentDescription = told }, Arrangement.Center, Alignment.CenterVertically) {
        if (value != null) {
            Icon(Icons.Drop, null, Modifier.padding(end = 2.dp).size(11.dp), tints.soft)
            Text(percent(value), Modifier.clearAndSetSemantics { }, style = Type.small, color = tints.soft, maxLines = 1, softWrap = false)
        }
    }
}

// ----- On the map -----

/**
 * The weather of what the map looks at, under its controls: the sky, the temperature, and whose they are. The upper
 * half opens the forecast, the lower one AccuWeather's site.
 */
@Composable
fun WeatherChip(model: AppModel, sky: Load<Glance>) {
    val f = model.graph.format
    val told = when (sky) {
        Load.Busy -> stringResource(R.string.weather_waiting)
        is Load.Failed -> stringResource(R.string.weather_failed, stringResource(Words.failureText(sky.failure)))
        is Load.Ready -> sky.value.let { g -> stringResource(R.string.weather_told, g.place.label, g.now.temperature.degrees, g.now.text, stringResource(R.string.weather_observed, f.time(g.now.at, zoneOf(g.place)))) }
    }
    SkyChip(sky, told) { model.openWeather() }
}

/** The chip itself: what it shows, what is read out of it, and what its upper half does. */
@Composable
fun SkyChip(sky: Load<Glance>, told: String, onOpen: () -> Unit) {
    val t = tints
    // A control of the map keeps its size: its figure does not grow with the text of the phone, and is read out in full.
    val figure = Type.label.copy(fontSize = with(LocalDensity.current) { 15.dp.toSp() }, lineHeight = with(LocalDensity.current) { 18.dp.toSp() })
    // As wide as the logo and the room around it ask: a little more than the controls above it.
    Column(Modifier.width(56.dp).shadow(10.dp, Corners.pill).clip(Corners.pill).background(t.card), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.size(56.dp, 58.dp).tap(stringResource(R.string.weather_open), RectangleShape, onClick = onOpen).padding(top = 6.dp).clearAndSetSemantics { contentDescription = told },
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            when (sky) {
                Load.Busy -> {
                    Waiting(24.dp, 24.dp, Modifier.clip(CircleShape))
                    Spacer(Modifier.height(5.dp))
                    Waiting(26.dp, 11.dp)
                }
                is Load.Failed -> {
                    Icon(Icons.NoSky, null, Modifier.size(24.dp), t.soft)
                    Text("—", style = figure, color = t.soft)
                }
                is Load.Ready -> {
                    Icon(Icons.of(Sky.of(sky.value.now.icon)), null, Modifier.size(24.dp), t.tint)
                    Text(sky.value.now.temperature.degrees, style = figure, color = t.text, maxLines = 1, softWrap = false)
                }
            }
        }
        Box(Modifier.height(1.dp).width(30.dp).background(t.line))
        // Higher than the middle: the round end of the chip would come too near the ends of its name.
        AccuWeatherMark(Mark.Stacked, Modifier.size(56.dp, 62.dp).padding(bottom = 12.dp))
    }
}

// ----- The panel -----

@Composable
fun WeatherHead(model: AppModel, p: WeatherPanel) {
    TitleHead(stringResource(R.string.weather), p.place.value?.label, onClose = { model.back() }) { HeadMark() }
}

@Composable
fun WeatherBody(model: AppModel, p: WeatherPanel, padding: PaddingValues) {
    val place = p.place
    if (place is Load.Failed) {
        Notice(stringResource(R.string.weather_failed, stringResource(Words.failureText(place.failure))), Modifier.padding(top = 6.dp), Icons.NoSky, stringResource(R.string.retry)) { model.loadWeather(p) }
        return
    }
    val zone = zoneOf(place.value)
    val now = rememberNow()
    // Elsewhere in the world, hours are those of the place: it is said once.
    val there = zone.rules.getOffset(now) != ZoneId.systemDefault().rules.getOffset(now)
    LazyColumn(contentPadding = padding) {
        item("now") { Now(model, p.now, zone, there) { model.loadWeather(p) } }
        item("hours") { Hours(model, p.hours, zone, now) }
        item("days") { Days(model, p.days, now) }
        (p.now.value?.link ?: p.days.value?.link)?.let { link ->
            item("more") {
                val context = LocalContext.current
                ListRow(
                    stringResource(R.string.weather_more), Modifier.padding(top = 6.dp),
                    lead = { IconDisc(Icons.Open, ground = tints.fill, ink = tints.tint) },
                    onClick = { context.open(Intent(Intent.ACTION_VIEW, link.toUri())) },
                )
            }
        }
    }
}

@Composable
private fun Now(model: AppModel, load: Load<WeatherNow>, zone: ZoneId, there: Boolean, onRetry: () -> Unit) {
    val t = tints
    val f = model.graph.format
    when (load) {
        Load.Busy -> Column(Modifier.padding(start = 18.dp, top = 6.dp).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Waiting(92.dp, 46.dp)
            Waiting(150.dp, 18.dp)
            Waiting(190.dp, 13.dp)
        }
        is Load.Failed -> Notice(stringResource(R.string.weather_failed, stringResource(Words.failureText(load.failure))), Modifier.padding(top = 6.dp), Icons.NoSky, stringResource(R.string.retry), onRetry)
        is Load.Ready -> {
            val now = load.value
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(now.temperature.degrees, style = Type.huge)
                        Text(now.text, style = Type.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        now.feels?.let { Text(stringResource(R.string.weather_feels, it.degrees), style = Type.body, color = t.soft) }
                    }
                    Icon(Icons.of(Sky.of(now.icon)), null, Modifier.size(76.dp), t.mark)
                }
                // An observation, not this minute: its hour, and how long ago that was.
                Text(
                    stringResource(if (there) R.string.weather_observed_there else R.string.weather_observed, f.time(now.at, zone)) + " · " + age(now.at.toEpochMilli()),
                    Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp), style = Type.small, color = t.soft,
                )
                val locale = model.graph.locale
                Cells(buildList<Pair<String, @Composable () -> Unit>> {
                    fun cell(label: String, value: String) = add(label to { Text(value, style = Type.strong, maxLines = 1) })
                    now.wind?.let { w -> cell(stringResource(R.string.weather_wind), listOfNotNull(w.speed.whole, w.from).joinToString(" ")) }
                    now.gust?.let { cell(stringResource(R.string.weather_gusts), it.whole) }
                    now.humidity?.let { cell(stringResource(R.string.weather_humidity), percent(it)) }
                    now.uv?.let { cell(stringResource(R.string.weather_uv), listOfNotNull("$it", now.uvText).joinToString(" · ")) }
                    now.visibility?.let { cell(stringResource(R.string.weather_visibility), figure(it, locale)) }
                    now.cloud?.let { cell(stringResource(R.string.weather_cloud), percent(it)) }
                    now.pressure?.let { cell(stringResource(R.string.weather_pressure), figure(it, locale)) }
                })
            }
        }
    }
}

@Composable
private fun Hours(model: AppModel, load: Load<List<WeatherHour>>, zone: ZoneId, now: Instant) {
    val t = tints
    val f = model.graph.format
    Heading(stringResource(R.string.weather_hours), Modifier.padding(top = 16.dp))
    when (load) {
        Load.Busy -> Row(Modifier.padding(horizontal = 18.dp).clearAndSetSemantics { }, Arrangement.spacedBy(20.dp)) {
            repeat(6) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Waiting(34.dp, 12.dp)
                    Waiting(26.dp, 26.dp, Modifier.clip(CircleShape))
                    Waiting(28.dp, 14.dp)
                }
            }
        }
        is Load.Failed -> Notice(stringResource(R.string.weather_hours_failed, stringResource(Words.failureText(load.failure))), icon = Icons.NoSky)
        is Load.Ready -> LazyRow(contentPadding = PaddingValues(horizontal = 9.dp)) {
            items(Forecasts.ahead(load.value, now), key = { it.at.epochSecond }) { h ->
                val hour = f.time(h.at, zone)
                val told = listOfNotNull(hour, h.text, h.temperature.degrees, h.chance?.let { stringResource(R.string.weather_chance, it) }).joinToString(", ")
                Column(Modifier.width(60.dp).padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = told }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(hour, style = Type.small, color = t.soft, maxLines = 1, softWrap = false)
                    Icon(Icons.of(Sky.of(h.icon)), null, Modifier.padding(top = 7.dp, bottom = 5.dp).size(26.dp), t.tint)
                    Text(h.temperature.degrees, style = Type.strong, maxLines = 1, softWrap = false)
                    Chance(h.chance, Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun Days(model: AppModel, load: Load<Outlook>, now: Instant) {
    val t = tints
    Heading(stringResource(R.string.weather_days), Modifier.padding(top = 14.dp))
    when (load) {
        Load.Busy -> WaitingRows(3)
        is Load.Failed -> Notice(stringResource(R.string.weather_days_failed, stringResource(Words.failureText(load.failure))), icon = Icons.NoSky)
        is Load.Ready -> {
            val days = Forecasts.ahead(load.value.days, now)
            val current = Forecasts.day(days, now)
            // AccuWeather's own sentence about them, before the days themselves.
            load.value.headline?.let { Text(it, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 4.dp), style = Type.body, color = t.soft) }
            val least = days.minOfOrNull { it.low.value } ?: 0.0
            val most = days.maxOfOrNull { it.high.value } ?: 0.0
            days.forEachIndexed { i, day ->
                if (i > 0) Rule()
                DayRow(day, if (day === current) day.half(now) else day.day, dayName(day, current, now, model.graph.locale), least, most, strong = day === current)
            }
        }
    }
}

@Composable
private fun dayName(day: WeatherDay, current: WeatherDay?, now: Instant, locale: Locale): String = when {
    day === current -> stringResource(if (day.half(now) === day.night) R.string.weather_tonight else R.string.today)
    current != null && day.date == current.date.plusDays(1) -> stringResource(R.string.tomorrow)
    else -> day.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale).replaceFirstChar { it.titlecase(locale) }
}

@Composable
private fun DayRow(day: WeatherDay, half: org.beyondmaps.core.HalfDay, name: String, least: Double, most: Double, strong: Boolean) {
    val t = tints
    val told = listOfNotNull(name, half.text, stringResource(R.string.weather_low_high, day.low.degrees, day.high.degrees), half.chance?.let { stringResource(R.string.weather_chance, it) }).joinToString(", ")
    Column(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 9.dp).clearAndSetSemantics { contentDescription = told }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = Type.row, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.of(Sky.of(half.icon)), null, Modifier.size(24.dp), t.tint)
            Chance(half.chance, Modifier.width(60.dp))
            Text(day.low.degrees, Modifier.width(38.dp), style = Type.figures, color = t.soft, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
            Span(day.low.value, day.high.value, least, most, strong, Modifier.padding(horizontal = 8.dp))
            Text(day.high.degrees, Modifier.width(38.dp), style = Type.figures, textAlign = TextAlign.Start, maxLines = 1, softWrap = false)
        }
        Text(half.text, Modifier.padding(top = 1.dp), style = Type.small, color = t.soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** From the coldest to the warmest of a day, on the scale of all the days shown: today's in the accent. */
@Composable
private fun Span(low: Double, high: Double, least: Double, most: Double, strong: Boolean, modifier: Modifier = Modifier) {
    val track = tints.line
    val ink = if (strong) tints.mark else quiet()
    Canvas(modifier.size(54.dp, 6.dp)) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        val scale = (most - least).takeIf { it > 0 } ?: 1.0
        val from = ((low - least) / scale).toFloat().coerceIn(0f, 1f) * size.width
        val to = ((high - least) / scale).toFloat().coerceIn(0f, 1f) * size.width
        // Never less than a dot.
        val width = maxOf(to - from, size.height)
        drawRoundRect(ink, Offset(from.coerceAtMost(size.width - width), 0f), Size(width, size.height), round)
    }
}

// ----- Beside other things -----

/** A place's weather in one row, with whose it is: in a conversation with Topo. */
@Composable
fun SkyRow(model: AppModel, glance: Glance, onClick: () -> Unit) {
    val f = model.graph.format
    ListRow(
        "${glance.now.temperature.degrees} · ${glance.now.text}",
        under = { Under("${glance.place.label} · ${stringResource(R.string.weather_observed, f.time(glance.now.at, zoneOf(glance.place))).replaceFirstChar { it.lowercase(model.graph.locale) }}", lines = 2) },
        lead = { IconDisc(Icons.of(Sky.of(glance.now.icon)), ground = tints.fill, ink = tints.tint) },
        trailing = { RowMark() },
        onClick = onClick,
    )
}

/** What is forecast where the way ends, for when it gets there. */
@Composable
fun ArrivalSky(model: AppModel, p: DirectionsPanel, now: Instant) {
    val skies = p.skies ?: return
    val route = p.route ?: return
    val f = model.graph.format
    val locale = model.graph.locale
    val at = p.arrival(route, now)
    val expected = Forecasts.expected(skies.hours, skies.days, at) ?: return
    val title = when (expected) {
        is Expected.AtHour -> "${expected.hour.temperature.degrees} · ${expected.text}"
        is Expected.OnDay -> "${expected.day.low.degrees} / ${expected.day.high.degrees} · ${expected.text}"
    }
    val moment = when (expected) {
        is Expected.AtHour -> stringResource(R.string.weather_arrival, f.time(at))
        is Expected.OnDay -> stringResource(R.string.weather_arrival_day, expected.day.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale))
    }
    ListRow(
        title, Modifier.padding(top = 4.dp),
        under = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(moment, Modifier.weight(1f, fill = false), style = Type.small, color = tints.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (expected.chance != null) Text(" · ", style = Type.small, color = tints.soft)
                Chance(expected.chance)
            }
        },
        lead = { IconDisc(Icons.of(Sky.of(expected.icon)), ground = tints.fill, ink = tints.tint) },
        trailing = { RowMark() },
        onClick = { model.openWeather(skies.at) },
    )
}
