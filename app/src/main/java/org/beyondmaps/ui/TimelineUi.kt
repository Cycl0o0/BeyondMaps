package org.beyondmaps.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Format
import org.beyondmaps.core.Journal
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LineSign
import org.beyondmaps.core.Move
import org.beyondmaps.core.Totals
import org.beyondmaps.core.Trait
import org.beyondmaps.core.Travel
import org.beyondmaps.data.Role
import org.beyondmaps.data.Settings
import org.beyondmaps.history.DayStory
import org.beyondmaps.history.Episode
import org.beyondmaps.history.Haunt
import org.beyondmaps.history.Trip
import org.beyondmaps.history.Visit
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale

// ----- Words of the history -----

val Travel.label: Int
    get() = when (this) {
        Travel.Walk -> R.string.mode_walk
        Travel.Run -> R.string.travel_run
        Travel.Cycle -> R.string.mode_cycle
        Travel.Drive -> R.string.mode_drive
        Travel.Transit -> R.string.mode_transit
        Travel.Plane -> R.string.travel_plane
        Travel.Unknown -> R.string.travel_unknown
    }

val Travel.icon: ImageVector
    get() = when (this) {
        Travel.Walk -> Icons.Walk
        Travel.Run -> Icons.Run
        Travel.Cycle -> Icons.Bike
        Travel.Drive -> Icons.Car
        Travel.Transit -> Icons.Tram
        Travel.Plane -> Icons.Airport
        Travel.Unknown -> Icons.Question
    }

/** `Aujourd’hui`, `Hier`, `Mardi 15 décembre`; the year when it is another one. */
@Composable
fun dayName(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val today = LocalDate.now()
    return when (ChronoUnit.DAYS.between(date, today)) {
        0L -> stringResource(R.string.today)
        1L -> stringResource(R.string.yesterday)
        else -> {
            val year = if (date.year == today.year) "" else " yyyy"
            val order = if (locale.language == "fr") "d MMMM" else "MMMM d"
            val long = DateTimeFormatter.ofPattern("EEEE $order$year", locale).format(date)
            // A short weekday rather than two lines.
            (if (long.length <= 18) long else DateTimeFormatter.ofPattern("EEE $order$year", locale).format(date)).replaceFirstChar { it.uppercase() }
        }
    }
}

@Composable
private fun summary(model: AppModel, t: Totals): String = listOfNotNull(
    t.allMeters.takeIf { it > 0 }?.let { model.graph.format.distance(it).toString() },
    t.places.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.places, it, it) },
    t.allSeconds.takeIf { it > 0 }?.let { stringResource(R.string.on_the_way, Format.duration(it)) },
).joinToString(" · ")

@Composable
private fun Visit.title(): String = name ?: where ?: stringResource(R.string.unnamed_place)

private fun Visit.icon(): ImageVector = if (kind.isAddress || kind == Kind.Place) Icons.Pin else Icons.of(kind)

// ----- A day -----

@Composable
fun TimelineHead(model: AppModel, p: TimelinePanel) {
    val story = p.story
    var menu by remember { mutableStateOf(false) }
    val moment = p.moment
    val under = when {
        story == null -> " "
        moment != null -> {
            val e = story.episodes.firstOrNull { moment in it.stretch.from..it.stretch.to }
            val what = when (e) { is Visit -> e.title(); is Trip -> stringResource(e.stretch.travel.label); null -> null }
            listOfNotNull(model.graph.format.time(Instant.ofEpochMilli(moment)), what).joinToString(" · ")
        }
        story.empty -> stringResource(R.string.nothing_recorded)
        else -> summary(model, story.totals)
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(dayName(p.date), Modifier.weight(1f), style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            DiscButton(Icons.Calendar, stringResource(R.string.calendar), ink = tints.soft) { model.openCalendar(p) }
            Box {
                DiscButton(Icons.More, stringResource(R.string.more), ink = tints.soft) { menu = true }
                DayMenu(model, p, menu) { menu = false }
            }
            DiscButton(Icons.Close, stringResource(R.string.close), ink = tints.soft) { model.back() }
        }
        // While a finger reads the bar, the line tells the time and the place.
        Text(under, Modifier.padding(horizontal = 18.dp).padding(bottom = 4.dp), style = if (moment != null) Type.body.copy(fontWeight = Type.label.fontWeight) else Type.body, color = if (moment != null) tints.text else tints.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(horizontal = 6.dp).padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            DiscButton(Icons.Back, stringResource(R.string.day_before), ground = Color.Transparent, ink = tints.tint) { model.showDay(p, p.date.minusDays(1)) }
            DayBar(p.date, story, moment, Modifier.weight(1f)) { p.moment = it }
            val last = !p.date.isBefore(LocalDate.now())
            if (last) Spacer(Modifier.size(48.dp)) else DiscButton(Icons.Forward, stringResource(R.string.day_after), ground = Color.Transparent, ink = tints.tint) { model.showDay(p, p.date.plusDays(1)) }
        }
    }
}

@Composable
private fun DayMenu(model: AppModel, p: TimelinePanel, open: Boolean, onClose: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    val create = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri -> uri?.let { model.exportDays(it, p.date, p.date) } }
    DropdownMenu(open, onClose, shape = Corners.button, containerColor = tints.card) {
        if (p.date != LocalDate.now()) DropdownMenuItem({ Text(stringResource(R.string.today)) }, { onClose(); model.showDay(p, LocalDate.now()) }, leadingIcon = { Icon(Icons.Clock, null, Modifier.size(19.dp)) })
        DropdownMenuItem({ Text(stringResource(R.string.export_day)) }, { onClose(); create.launch("${p.date}.gpx") }, leadingIcon = { Icon(Icons.Export, null, Modifier.size(19.dp)) }, enabled = p.story?.empty == false)
        DropdownMenuItem({ Text(stringResource(R.string.history_settings)) }, { onClose(); model.openHistorySettings() }, leadingIcon = { Icon(Icons.Gear, null, Modifier.size(19.dp)) })
        DropdownMenuItem({ Text(stringResource(R.string.erase_day), color = tints.closed) }, { onClose(); sure = true }, leadingIcon = { Icon(Icons.Trash, null, Modifier.size(19.dp), tints.closed) }, enabled = p.story?.empty == false)
    }
    if (sure) Sure(stringResource(R.string.erase_day_sure, dayName(p.date)), onDismiss = { sure = false }) { sure = false; model.eraseDay(p) }
}

/** Asks before something that cannot be undone. [yes]: the word for doing it. */
@Composable
fun Sure(question: String, onDismiss: () -> Unit, yes: String = stringResource(R.string.erase), onYes: () -> Unit) {
    val t = tints
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = t.card,
        text = { Text(question, style = Type.body) },
        confirmButton = { TextButton(onYes) { Text(yes, color = t.closed, style = Type.label) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = t.tint, style = Type.label) } },
    )
}

/**
 * A day drawn to the scale of its hours: places as blocks, rides as blocks of the other color, walks as dots. A finger on
 * it reads the time, and shows on the map where one was.
 */
@Composable
fun DayBar(date: LocalDate, story: DayStory?, moment: Long?, modifier: Modifier = Modifier, onMoment: (Long?) -> Unit) {
    val t = tints
    val zone = ZoneId.systemDefault()
    val start = remember(date) { date.atStartOfDay(zone).toInstant().toEpochMilli() }
    val length = remember(date) { date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - start }
    val place = t.mark
    val ride = t.other
    val described = story?.episodes.orEmpty().let { l -> "${l.count { it is Visit }} / ${l.count { it is Trip }}" }
    Column(modifier.semantics { contentDescription = described }) {
        Canvas(
            Modifier.fillMaxWidth().height(34.dp).pointerInput(date) {
                awaitEachGesture {
                    fun read(x: Float) = onMoment(start + (length * (x / size.width).coerceIn(0f, 1f)).toLong())
                    val down = awaitFirstDown()
                    read(down.position.x)
                    horizontalDrag(down.id) { change -> read(change.position.x); change.consume() }
                    onMoment(null)
                }
            },
        ) {
            val tall = 16.dp.toPx()
            val top = (size.height - tall) / 2
            val round = CornerRadius(4.dp.toPx())
            fun x(time: Long) = ((time - start).toFloat() / length).coerceIn(0f, 1f) * size.width
            drawRoundRect(t.fill, Offset(0f, top), Size(size.width, tall), round)
            for (h in listOf(6, 12, 18)) drawLine(t.line, Offset(size.width * h / 24, top), Offset(size.width * h / 24, top + tall), 1.dp.toPx())
            for (e in story?.episodes.orEmpty()) {
                val a = x(e.stretch.from)
                val b = x(e.stretch.to)
                val travel = (e as? Trip)?.stretch?.travel
                if (travel == Travel.Walk || travel == Travel.Run) {
                    var dot = a + 1.5.dp.toPx()
                    do {
                        drawCircle(ride, 1.5.dp.toPx(), Offset(dot, size.height / 2))
                        dot += 5.dp.toPx()
                    } while (dot < b - 1.dp.toPx())
                } else if (travel == Travel.Unknown) drawLine(t.soft, Offset(a + 2.dp.toPx(), size.height / 2), Offset(b - 1.dp.toPx(), size.height / 2), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
                else drawRoundRect(if (travel == null) place else ride, Offset(a + 0.5.dp.toPx(), top), Size((b - a - 1.dp.toPx()).coerceAtLeast(2.dp.toPx()), tall), round)
            }
            moment?.let { m ->
                drawLine(t.card, Offset(x(m), 0f), Offset(x(m), size.height), 6.dp.toPx(), StrokeCap.Round)
                drawLine(t.text, Offset(x(m), 1.dp.toPx()), Offset(x(m), size.height - 1.dp.toPx()), 2.5.dp.toPx(), StrokeCap.Round)
            }
        }
        // Each hour under its tick; the first and the last stay within the bar.
        Layout({ for (h in 0..24 step 6) Text("$h", style = Type.small.copy(fontSize = Type.small.fontSize * 0.85f, lineHeight = Type.small.fontSize), color = t.soft) }, Modifier.fillMaxWidth().clearAndSetSemantics { }) { hours, room ->
            val placed = hours.map { it.measure(Constraints()) }
            layout(room.maxWidth, placed.maxOf { it.height }) { placed.forEachIndexed { i, p -> p.place((room.maxWidth * i / 4 - p.width / 2).coerceIn(0, room.maxWidth - p.width), 0) } }
        }
    }
}

@Composable
fun TimelineBody(model: AppModel, p: TimelinePanel, settings: Settings, always: Boolean, padding: PaddingValues, onEnable: () -> Unit) {
    val story = p.story
    LazyColumn(contentPadding = padding) {
        if (!settings.history) item("off") { HistoryOffer(onEnable, full = story == null || story.empty) }
        else if (!always) item("always") { Notice(stringResource(R.string.history_always), Modifier.padding(top = 4.dp, bottom = 6.dp), Icons.Warning, stringResource(R.string.allow), onEnable) }
        if (story == null) item("wait") { WaitingRows(4) }
        else {
            itemsIndexed(story.episodes, key = { _, e -> "${e.stretch.from}${e is Visit}" }) { i, e ->
                when (e) {
                    is Visit -> VisitRow(model, e, i == 0, i == story.episodes.lastIndex) { model.openVisit(p, e) }
                    is Trip -> TripLine(model, e) { model.openTrip(p, e) }
                }
            }
            if (!story.empty) item("topo") { TopoAsk(model, listOf(stringResource(R.string.ask_q_day, dayOf(p.date, model.graph.locale))), Modifier.padding(top = 6.dp)) }
            if (story.empty && settings.history) item("none") { Notice(stringResource(if (p.date == LocalDate.now()) R.string.history_starts else R.string.nothing_recorded_day), Modifier.padding(top = 4.dp), Icons.Past) }
        }
    }
}

/** What the history is, before it is turned on. */
@Composable
private fun HistoryOffer(onEnable: () -> Unit, full: Boolean) {
    Column(Modifier.padding(horizontal = 18.dp).padding(top = 6.dp, bottom = 12.dp)) {
        if (full) {
            Text(stringResource(R.string.history_offer), style = Type.body)
            Text(stringResource(R.string.history_offer_private), Modifier.padding(top = 8.dp), style = Type.small.copy(lineHeight = Type.body.lineHeight), color = tints.soft)
        } else Text(stringResource(R.string.history_paused), style = Type.body)
        WordButton(stringResource(R.string.history_enable), Modifier.padding(top = 14.dp).fillMaxWidth(), Icons.Past, ground = tints.action, ink = tints.onAction, onClick = onEnable)
    }
}

@Composable
private fun VisitRow(model: AppModel, v: Visit, first: Boolean, last: Boolean, onClick: () -> Unit) {
    val t = tints
    val f = model.graph.format
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).tap(shape = RectangleShape, onClick = onClick).heightIn(min = 58.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(f.time(Instant.ofEpochMilli(v.stretch.from)), Modifier.width(52.dp), style = Type.figures, color = t.soft)
        Box(Modifier.width(34.dp).fillMaxHeight().drawBehind {
            // The thread of the day, from the first place to the last.
            val x = size.width / 2
            if (!first) drawLine(t.line, Offset(x, 0f), Offset(x, size.height / 2), 2.dp.toPx())
            if (!last) drawLine(t.line, Offset(x, size.height / 2), Offset(x, size.height), 2.dp.toPx())
        }, Alignment.Center) {
            if (v.role != null) RoleDisc(v.role, v.kind, 34.dp)
            else IconDisc(v.icon(), size = 34.dp, ground = if (v.told) t.go else t.black, ink = if (v.told) t.onGo else Paper)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Text(v.title(), style = Type.row, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Under(listOfNotNull(Format.duration(v.stretch.durationS), v.where?.takeIf { it != v.title() }).joinToString(" · "))
        }
    }
}

@Composable
private fun TripLine(model: AppModel, trip: Trip, onClick: () -> Unit) {
    val t = tints
    val m = trip.stretch
    val ride = trip.line?.color?.let(::Color) ?: t.other
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).tap(shape = RectangleShape, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(52.dp))
        Box(Modifier.width(34.dp).fillMaxHeight().drawBehind {
            val x = size.width / 2
            val (a, b) = Offset(x, 4.dp.toPx()) to Offset(x, size.height - 4.dp.toPx())
            when (m.travel) {
                Travel.Walk, Travel.Run -> drawLine(ride, a, b, 4.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(0.1f, 9.dp.toPx())))
                Travel.Unknown -> drawLine(t.soft, a, b, 2.dp.toPx(), StrokeCap.Butt, PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))
                else -> drawLine(ride, a, b, 6.dp.toPx(), StrokeCap.Round)
            }
        })
        Icon(m.travel.icon, null, Modifier.padding(start = 12.dp).size(19.dp), t.soft)
        if (trip.line != null) Box(Modifier.padding(start = 8.dp)) { LineBadge(trip.line.name, null, trip.line.color, trip.line.ink, small = true) }
        Text(
            listOfNotNull(stringResource(m.travel.label).takeIf { trip.line == null }, model.graph.format.distance(m.meters).toString(), Format.duration(m.durationS)).joinToString(" · "),
            Modifier.weight(1f).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), style = Type.figures, color = t.soft,
        )
        if (m.travel != Travel.Unknown) Text(model.graph.format.speed(m.speed).toString(), style = Type.small, color = t.soft)
    }
}

// ----- A place one was at -----

@Composable
private fun span(model: AppModel, e: Episode): String = model.graph.format.let { f -> "${f.time(Instant.ofEpochMilli(e.stretch.from))} – ${f.time(Instant.ofEpochMilli(e.stretch.to))} · ${Format.duration(e.stretch.durationS)}" }

@Composable
fun VisitHead(model: AppModel, p: VisitPanel) = TitleHead(p.visit.title(), span(model, p.visit), onClose = { model.back() })

@Composable
fun VisitBody(model: AppModel, p: VisitPanel, padding: PaddingValues) {
    val v = p.visit
    val t = tints
    var naming by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = padding) {
        item("actions") {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                ActionButton(Icons.Directions, stringResource(R.string.directions), primary = true, weight = 1.35f) { model.directionsTo(org.beyondmaps.core.Place(v.name ?: v.where.orEmpty(), v.stretch.at, v.kind, null)) }
                ActionButton(Icons.Pin, stringResource(R.string.open_place)) { model.openVisited(v) }
                ActionButton(Icons.Edit, stringResource(R.string.rename)) { naming = true }
                ActionButton(Icons.Trash, stringResource(R.string.erase)) { sure = true }
            }
        }
        if (v.role == null) {
            item("where") { Heading(stringResource(R.string.where_was_it), Modifier.padding(top = 16.dp)) { if (p.info?.waiting != false) Waiting(27.dp, 18.dp) } }
            val places = p.info?.around.orEmpty().filter { it.trait == Trait.Place || it.trait == Trait.Stop || it.trait == Trait.Building && it.name != null }.take(8)
            items(places, key = { "${it.trait}${it.name}" }) { n ->
                ListRow(
                    n.name!!, Modifier.animateItem(),
                    under = { Under(listOfNotNull(model.graph.format.distance(n.distance).toString(), n.kind?.let { k -> org.beyondmaps.core.MapWords.of(k, model.graph.language()) }).joinToString(" · ")) },
                    lead = { IconDisc(if (n.trait == Trait.Stop) Icons.Bus else Icons.Pin, ground = if (n.name == v.name) t.action else t.fill, ink = if (n.name == v.name) t.onAction else t.tint) },
                    onClick = { model.wasAt(p, n.name, if (n.trait == Trait.Stop) Kind.Bus else Kind.Place) },
                    trailing = if (n.name == v.name) ({ Icon(Icons.Check, null, Modifier.size(20.dp), t.tint) }) else null,
                )
            }
            if (places.isEmpty() && p.info?.waiting == false) item("none") { Notice(stringResource(R.string.no_place_near), Modifier.padding(top = 2.dp), Icons.Pin) }
        }
        p.address?.let { a -> item("address") { AddressFacts(model, a, v.stretch.at) } }
        item("coordinates") { CoordinateFacts(model, v.stretch.at, mine = false) }
    }
    if (naming) NameDialog(v.name.orEmpty(), { naming = false }) { name -> naming = false; model.wasAt(p, name, v.kind) }
    if (sure) Sure(stringResource(R.string.erase_visit_sure), { sure = false }) { sure = false; model.erase(p.timeline, v) }
}

@Composable
private fun NameDialog(current: String, onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    val t = tints
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = t.card,
        title = { Text(stringResource(R.string.rename), style = Type.heading) },
        text = { BasicTextField(name, { name = it }, Modifier.fillMaxWidth().clip(Corners.button).background(t.fill).padding(16.dp), textStyle = Type.row.copy(color = t.text), singleLine = true, cursorBrush = SolidColor(t.tint)) },
        confirmButton = { TextButton({ onName(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.done), color = t.tint, style = Type.label) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = t.tint, style = Type.label) } },
    )
}

// ----- The way between two places -----

@Composable
fun TripHead(model: AppModel, p: TripPanel) = TitleHead(p.trip.line?.let { stringResource(R.string.line_named, it.name) } ?: stringResource(p.trip.stretch.travel.label), span(model, p.trip), onClose = { model.back() })

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TripBody(model: AppModel, p: TripPanel, padding: PaddingValues) {
    val m = p.trip.stretch
    val f = model.graph.format
    val t = tints
    var sure by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = padding) {
        item("figures") {
            Cells(buildList {
                add(stringResource(R.string.distance) to { Text(f.distance(m.meters).toString(), style = Type.strong, maxLines = 1) })
                add(stringResource(R.string.average) to { Text(f.speed(m.speed).toString(), style = Type.strong, maxLines = 1) })
                if (m.travel != Travel.Unknown) add(stringResource(R.string.top_speed) to { Text(f.speed(m.topSpeed).toString(), style = Type.strong, maxLines = 1) })
                val heights = m.line.mapNotNull { it.altitudeM }
                if (heights.size > 4) add(stringResource(R.string.elevation) to { Text("${f.elevation(heights.min().toDouble()).value}–${f.elevation(heights.max().toDouble())}", style = Type.strong, maxLines = 1) })
            })
        }
        if (m.line.size > 5) item("speeds") {
            val speeds = remember(m) { speeds(m) }
            Curve(
                speeds, Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp), described = "${stringResource(R.string.speed)} · ${f.speed(m.topSpeed)}",
                title = { f.speed(it).toString() }, across = { f.time(Instant.ofEpochMilli(m.from + (it * 1000).toLong())) }, floor = 0.0, least = 2.0,
            ) { s -> p.timeline.moment = s?.let { m.from + (it * 1000).toLong() } }
        }
        item("how") {
            Heading(stringResource(R.string.how_was_it), Modifier.padding(top = 16.dp))
            FlowRow(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                for (way in listOf(Travel.Walk, Travel.Run, Travel.Cycle, Travel.Drive, Travel.Transit, Travel.Plane)) Choice(stringResource(way.label), m.travel == way, icon = way.icon) { model.wentBy(p, way, null) }
            }
        }
        if (m.travel == Travel.Transit || m.travel == Travel.Drive) item("line") {
            Heading(stringResource(R.string.which_line), Modifier.padding(top = 16.dp))
            when (val found = p.lines) {
                null -> WordButton(stringResource(R.string.find_line), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), Icons.Tram) { model.findLine(p) }
                Load.Busy -> WaitingRows(2)
                is Load.Failed -> Notice(stringResource(Words.failureText(found.failure)), Modifier.padding(top = 2.dp), Icons.Offline, stringResource(R.string.retry)) { model.findLine(p) }
                is Load.Ready -> if (found.value.isEmpty()) Notice(stringResource(R.string.no_line_found), Modifier.padding(top = 2.dp), Icons.Tram) else Column {
                    for (leg in found.value) ListRow(
                        "${leg.from.name} → ${leg.to.name}",
                        under = { Under("${f.time(leg.departure)} – ${f.time(leg.arrival)} · ${leg.headsign.orEmpty()}") },
                        lead = { LineBadge(leg.line, leg.kind, leg.color, leg.textColor) },
                        onClick = { model.wentBy(p, Travel.Transit, LineSign(leg.line!!, leg.color, leg.textColor)) },
                        trailing = if (leg.line == p.trip.line?.name) ({ Icon(Icons.Check, null, Modifier.size(20.dp), t.tint) }) else null,
                    )
                }
            }
        }
        item("erase") { WordButton(stringResource(R.string.erase_trip), Modifier.padding(horizontal = 18.dp, vertical = 18.dp), Icons.Trash, ink = t.closed) { sure = true } }
    }
    if (sure) Sure(stringResource(R.string.erase_trip_sure), { sure = false }) { sure = false; model.erase(p.timeline, p.trip) }
}

/** Seconds from the start, and meters per second, thinned to what a screen can show. */
private fun speeds(m: Move): List<Pair<Double, Double>> {
    val v = Journal.speeds(m.line)
    val all = v.indices.map { i -> (m.line[i + 1].time - m.from) / 1000.0 to v[i] }
    val step = (all.size / 160).coerceAtLeast(1)
    return all.chunked(step).map { c -> c.map { it.first }.average() to c.map { it.second }.average() }
}

// ----- Months -----

@Composable
fun CalendarHead(model: AppModel, p: CalendarPanel) {
    val locale = LocalConfiguration.current.locales[0]
    Column {
        TitleHead(DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(p.month).replaceFirstChar { it.uppercase() }, p.story?.let { summary(model, it.totals) }?.ifEmpty { null } ?: " ", onClose = { model.back() }) {
            DiscButton(Icons.Back, stringResource(R.string.month_before), ink = tints.tint) { model.showMonth(p, p.month.minusMonths(1)) }
            if (p.month < YearMonth.now()) DiscButton(Icons.Forward, stringResource(R.string.month_after), ink = tints.tint) { model.showMonth(p, p.month.plusMonths(1)) }
        }
    }
}

@Composable
fun CalendarBody(model: AppModel, p: CalendarPanel, padding: PaddingValues) {
    val story = p.story
    val f = model.graph.format
    LazyColumn(contentPadding = padding) {
        item("month") { MonthGrid(model, p) }
        if (story != null && story.totals.meters.isNotEmpty()) {
            item("ways") {
                Heading(stringResource(R.string.ways), Modifier.padding(top = 16.dp))
                val most = story.totals.meters.values.max()
                for ((way, meters) in story.totals.meters.entries.sortedByDescending { it.value }) if (way != Travel.Unknown) Amount(way.icon, stringResource(way.label), f.distance(meters).toString(), Format.duration(story.totals.seconds[way] ?: 0.0), (meters / most).toFloat())
            }
        }
        if (story != null && story.haunts.isNotEmpty()) {
            item("places") { Heading(stringResource(R.string.places_seen), Modifier.padding(top = 16.dp)) }
            items(story.haunts.take(12), key = { it.at.latLon() }) { h -> HauntRow(model, h) { model.openHaunt(h) } }
        }
        if (yearInSeason()) item("year") {
            ListRow(stringResource(R.string.year_title, p.month.year), Modifier.padding(top = 10.dp), lead = { IconDisc(Icons.Calendar, ground = tints.fill, ink = tints.tint) }, onClick = { model.openYear(p.month.year) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
        }
    }
}

@Composable
private fun MonthGrid(model: AppModel, p: CalendarPanel) {
    val t = tints
    val locale = LocalConfiguration.current.locales[0]
    val first = WeekFields.of(Locale.Builder().setLocale(locale).setRegion(homeCountry()).build()).firstDayOfWeek
    val start = p.month.atDay(1)
    val lead = (start.dayOfWeek.value - first.value + 7) % 7
    val days = p.story?.days.orEmpty()
    val most = days.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
    val today = LocalDate.now()
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            for (i in 0L..6L) Text(first.plus(i).getDisplayName(java.time.format.TextStyle.NARROW_STANDALONE, locale).uppercase(locale), Modifier.weight(1f), style = Type.small, color = t.soft, textAlign = TextAlign.Center)
        }
        for (week in 0 until (lead + p.month.lengthOfMonth() + 6) / 7) Row(Modifier.fillMaxWidth()) {
            for (d in 0..6) {
                val n = week * 7 + d - lead + 1
                if (n !in 1..p.month.lengthOfMonth()) {
                    Spacer(Modifier.weight(1f))
                    continue
                }
                val date = p.month.atDay(n)
                val meters = days[date]
                val chosen = date == p.timeline.date
                val name = dayName(date)
                val said = meters?.let { model.graph.format.distance(it).toString() }
                Box(
                    Modifier.weight(1f).aspectRatio(1f).padding(2.dp).clip(Corners.button).background(if (chosen) t.action else Color.Transparent)
                        .then(if (!date.isAfter(today)) Modifier.tap(shape = Corners.button) { model.pickDay(p, date) } else Modifier)
                        .semantics { contentDescription = listOfNotNull(name, said).joinToString() },
                    Alignment.Center,
                ) {
                    Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$n", style = if (date == today) Type.strong else Type.figures, color = if (chosen) t.onAction else if (date.isAfter(today)) t.soft.copy(alpha = 0.5f) else if (meters != null) t.text else t.soft)
                        // How far one went that day. Square roots: one day trip does not flatten the other days.
                        Box(Modifier.padding(top = 4.dp).height(4.dp).width(26.dp), Alignment.Center) {
                            if (meters != null) Box(Modifier.fillMaxWidth(kotlin.math.sqrt(meters / most).toFloat().coerceIn(0.16f, 1f)).height(4.dp).clip(Corners.pill).background(if (chosen) t.onAction else t.mark))
                        }
                    }
                }
            }
        }
    }
}

/** An amount as a bar, named and measured beside it. */
@Composable
internal fun Amount(icon: ImageVector, name: String, amount: String, more: String, share: Float) {
    val t = tints
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 7.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), t.tint)
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(name, style = Type.body)
                Text("$amount · $more", style = Type.figures, color = t.soft)
            }
            Box(Modifier.padding(top = 5.dp).fillMaxWidth(share.coerceIn(0.015f, 1f)).height(6.dp).clip(Corners.pill).background(t.mark))
        }
    }
}

@Composable
internal fun HauntRow(model: AppModel, h: Haunt, onClick: () -> Unit) {
    val v = Visit(org.beyondmaps.core.Stay(0, 0, h.at), h.name, null, h.kind, h.role)
    ListRow(
        h.name ?: h.at.decimal(), under = { Under("${pluralStringResource(R.plurals.times, h.times, h.times)} · ${Format.duration(h.seconds)}") },
        lead = { if (h.role != null) RoleDisc(h.role, h.kind) else IconDisc(v.icon(), ground = tints.fill, ink = tints.tint) },
        onClick = onClick,
    )
}
