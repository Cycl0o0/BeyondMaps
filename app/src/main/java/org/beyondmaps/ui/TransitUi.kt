package org.beyondmaps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Departure
import org.beyondmaps.core.Format
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Route
import org.beyondmaps.data.Timing
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant

/** The present, renewed every ten seconds: minutes count down without asking anyone. */
@Composable
fun rememberNow(): Instant {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            now = System.currentTimeMillis()
        }
    }
    return Instant.ofEpochMilli(now)
}

/** How old an answer is: `à l’instant`, `il y a 2 min`. */
@Composable
fun age(since: Long): String {
    val seconds = (rememberNow().toEpochMilli() - since) / 1000
    return if (seconds < 25) stringResource(R.string.just_now) else if (seconds < 60) stringResource(R.string.seconds_ago, seconds) else stringResource(R.string.ago, Format.duration(seconds.toDouble()))
}

private fun minutesTo(time: Instant, now: Instant): Long = Math.floorDiv(time.epochSecond - now.epochSecond, 60L)

/** A line and where it goes, with the minutes to its next vehicles. */
@Composable
fun LineRow(model: AppModel, l: LineBoard, onClick: () -> Unit) {
    val now = rememberNow()
    val t = tints
    val coming = l.next.filter { minutesTo(it.time, now) >= 0 || it.cancelled }.ifEmpty { return }
    val first = coming.first()
    Row(
        Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape, onClick = onClick).heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.widthIn(min = 40.dp)) { LineBadge(l.line, l.kind, l.color, l.textColor) }
        Text(
            l.headsign ?: l.line.orEmpty(), Modifier.weight(1f), style = Type.row, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (first.cancelled) t.soft else t.text, textDecoration = if (first.cancelled) TextDecoration.LineThrough else null,
        )
        if (l.told.here.isNotEmpty()) Icon(Icons.WarningFill, stringResource(R.string.alerts_mark), Modifier.size(17.dp), t.late)
        Column(horizontalAlignment = Alignment.End) {
            Minutes(model, first, now)
            coming.getOrNull(1)?.let { second ->
                val m = minutesTo(second.time, now).coerceAtLeast(0)
                Text(
                    stringResource(R.string.then_at, if (m >= 60) model.graph.format.time(second.time) else "$m min"),
                    style = Type.small.copy(textDecoration = if (second.cancelled) TextDecoration.LineThrough else null), color = t.soft, maxLines = 1,
                )
            }
        }
    }
}

/** When the next vehicle leaves: minutes when it is near, the time when it is not; green when it is a real-time forecast. */
@Composable
private fun Minutes(model: AppModel, d: Departure, now: Instant) {
    val t = tints
    val m = minutesTo(d.time, now)
    if (d.cancelled) return Text(stringResource(R.string.cancelled), style = Type.label, color = t.closed)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (d.realtime) Icon(Icons.Live, stringResource(R.string.live), Modifier.padding(end = 5.dp).size(15.dp), if ((d.delay ?: 0) >= 3) t.late else t.open)
        Text(
            when {
                m >= 60 -> model.graph.format.time(d.time)
                m <= 0 -> stringResource(R.string.now)
                else -> "$m"
            },
            style = if (m in 1..59) Type.minutes else Type.strong,
        )
        if (m in 1..59) Text(" min", style = Type.small, color = t.soft)
    }
}

@Composable
fun StopHead(model: AppModel, p: StopPanel) = TitleHead(p.name, listOfNotNull(model.graph.location.distanceTo(p.position)?.let { model.graph.format.distance(it).toString() }, p.asked?.let { age(it) }).joinToString(" · ").ifEmpty { null }, onClose = { model.back() }) {
    DiscButton(Icons.Directions, stringResource(R.string.directions), ground = tints.action, ink = tints.onAction) {
        model.directionsTo(org.beyondmaps.core.Place(p.name, p.position, p.kind, null))
    }
}

@Composable
fun StopBody(model: AppModel, p: StopPanel, padding: PaddingValues) {
    val t = tints
    LazyColumn(contentPadding = padding) {
        when (val load = p.departures) {
            Load.Busy -> item { WaitingRows(6) }
            is Load.Failed -> item { Notice(stringResource(Words.failureText(load.failure)), Modifier.padding(top = 8.dp), Icons.Offline, stringResource(R.string.retry)) { model.retry(p) } }
            is Load.Ready -> {
                val lines = model.lines(load.value)
                if (lines.isEmpty()) item { Notice(stringResource(R.string.no_departures), Modifier.padding(top = 8.dp), Icons.Clock) }
                itemsIndexed(lines, key = { _, l -> "${l.kind}${l.line}${l.headsign}" }) { i, l ->
                    if (i > 0) Rule(start = 70.dp)
                    LineBlock(model, l)
                }
                if (lines.isNotEmpty()) item("topo") { TopoAsk(model, listOf(stringResource(R.string.ask_q_disrupted, p.name), stringResource(R.string.ask_q_home_from, p.name)), Modifier.padding(top = 6.dp)) }
                if (lines.isNotEmpty()) item {
                    Text(
                        stringResource(if (load.value.any { it.realtime }) R.string.live_explained else R.string.timetable_only) + " · transitous.org/sources",
                        Modifier.padding(horizontal = 18.dp, vertical = 14.dp), style = Type.small, color = t.soft,
                    )
                }
            }
        }
    }
}

/** A line at a stop: its next vehicle, and the times of those after it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineBlock(model: AppModel, l: LineBoard) {
    val now = rememberNow()
    val t = tints
    val coming = l.next.filter { minutesTo(it.time, now) >= 0 || it.cancelled }
    if (coming.isEmpty()) return
    val first = coming.first()
    Column(Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.openRun(first) }.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.widthIn(min = 40.dp)) { LineBadge(l.line, l.kind, l.color, l.textColor) }
            Column(Modifier.weight(1f)) {
                Text(l.headsign ?: l.line.orEmpty(), style = Type.row, maxLines = 2, overflow = TextOverflow.Ellipsis, textDecoration = if (first.cancelled) TextDecoration.LineThrough else null)
                val delay = first.delay ?: 0
                val about = listOfNotNull(first.stop.platform?.let { stringResource(R.string.platform, it) }, if (!first.cancelled && delay >= 1) pluralStringResource(R.plurals.late, delay, delay) else null)
                if (about.isNotEmpty()) Text(about.joinToString(" · "), style = Type.small, color = if (delay >= 1) t.late else t.soft)
            }
            Minutes(model, first, now)
        }
        val later = coming.drop(1).take(5)
        if (later.isNotEmpty()) FlowRow(Modifier.padding(start = 52.dp, top = 4.dp), Arrangement.spacedBy(14.dp)) {
            for (d in later) Text(model.graph.format.time(d.time), style = Type.figures.copy(textDecoration = if (d.cancelled) TextDecoration.LineThrough else null), color = if (d.cancelled) t.closed else t.soft)
        }
        AlertLine(l.told.here, Modifier.padding(start = 44.dp)) { model.openAlerts(l) }
    }
}

// ----- Trips -----

/** A trip in the list: its times, its lines, and its parts drawn to the scale of their minutes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TripRow(model: AppModel, p: DirectionsPanel, route: Route, index: Int, grams: Double? = null, least: Boolean = false) {
    val t = tints
    val f = model.graph.format
    val now = rememberNow()
    val departure = route.departure ?: return
    val arrival = route.arrival ?: return
    val ride = route.legs.firstOrNull { !it.isWalk }
    val cancelled = route.legs.any { it.cancelled }
    Column(
        Modifier.fillMaxWidth().background(if (p.chosen == index) t.fill.copy(alpha = 0.55f) else Color.Transparent)
            .tap(shape = androidx.compose.ui.graphics.RectangleShape) { if (p.chosen != index) model.choose(p, index); model.openSteps(p) }.padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(Format.duration(route.durationS), style = Type.number, textDecoration = if (cancelled) TextDecoration.LineThrough else null)
                Text("${f.time(departure)} – ${f.time(arrival)}", style = Type.figures)
            }
            if (ride != null && p.timing == Timing.Now) {
                val m = minutesTo(ride.departure, now)
                Column(horizontalAlignment = Alignment.End) {
                    if (cancelled) Text(stringResource(R.string.cancelled), style = Type.label, color = t.closed)
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ride.realtime) Icon(Icons.Live, stringResource(R.string.live), Modifier.padding(end = 5.dp).size(15.dp), if ((ride.delay ?: 0) >= 3) t.late else t.open)
                        Text(if (m <= 0) stringResource(R.string.now) else if (m < 60) stringResource(R.string.in_minutes, m) else f.time(ride.departure), style = Type.strong)
                    }
                    Text(ride.from.name, Modifier.widthIn(max = 170.dp), style = Type.small, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            val parts = route.legs.filter { !it.isWalk || it.seconds >= 90 }
            parts.forEachIndexed { i, leg ->
                if (i > 0) Icon(Icons.Forward, null, Modifier.size(11.dp), t.soft)
                if (leg.isWalk) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Walk, stringResource(R.string.mode_walk), Modifier.size(17.dp), t.soft)
                    Text("${Format.minutes(leg.seconds)}", style = Type.small, color = t.soft)
                } else LineBadge(leg.line, leg.kind, leg.color, leg.textColor, small = true)
            }
        }
        TripBar(parts(route, t.other), Modifier.padding(top = 10.dp))
        EmissionLine(model, grams, least, Modifier.padding(top = 8.dp))
        AlertLine(route.legs.flatMap { it.told.here }.distinctBy { it.alert }, Modifier.padding(top = 6.dp))
    }
}

/** Walks, waits and rides, each with its length. [plain]: the color of a line that has none. */
private fun parts(route: Route, plain: Color): List<TripPart> = buildList {
    var last: Instant? = null
    for (leg in route.legs) {
        last?.let { l -> (leg.departure.epochSecond - l.epochSecond).toDouble().takeIf { it > 20 }?.let { add(TripPart(it, null)) } }
        add(TripPart(leg.seconds, if (leg.isWalk) null else leg.color?.let(::Color) ?: plain))
        last = leg.arrival
    }
}

@Composable
fun TripDetail(model: AppModel, route: Route, padding: PaddingValues) {
    LazyColumn(contentPadding = padding) {
        items(route.legs) { leg -> if (leg.isWalk) WalkPart(model, leg) else RidePart(model, leg) }
        item("end") {
            val last = route.legs.last()
            Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(model.graph.format.time(last.arrival), Modifier.width(56.dp), style = Type.figures.copy(fontWeight = Type.strong.fontWeight))
                Box(Modifier.width(24.dp), Alignment.Center) { Icon(Icons.Trophy, null, Modifier.size(22.dp), tints.tint) }
                Text(last.to.name, Modifier.padding(start = 10.dp), style = Type.strong)
            }
        }
        item("by") { Text("Transitous · transitous.org/sources", Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = tints.soft) }
    }
}

@Composable
private fun WalkPart(model: AppModel, leg: Leg) {
    val t = tints
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.showLine(leg.geometry) }.padding(horizontal = 18.dp)) {
        Text(model.graph.format.time(leg.departure), Modifier.width(56.dp).padding(vertical = 14.dp), style = Type.figures)
        Box(Modifier.width(24.dp).fillMaxHeight().drawBehind {
            drawLine(t.soft, Offset(size.width / 2, 4.dp.toPx()), Offset(size.width / 2, size.height - 2.dp.toPx()), 4.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(0.1f, 9.dp.toPx())))
        })
        Row(Modifier.padding(start = 10.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Walk, null, Modifier.size(20.dp), t.soft)
            Text(stringResource(R.string.walk_part, Format.duration(leg.seconds), model.graph.format.distance(leg.distanceM ?: 0.0).toString()), Modifier.padding(start = 8.dp), style = Type.body, color = t.soft)
        }
    }
}

@Composable
private fun RidePart(model: AppModel, leg: Leg) {
    val t = tints
    val f = model.graph.format
    val color = leg.color?.let(::Color) ?: t.other
    var open by remember(leg) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 18.dp)) {
        Box(Modifier.width(56.dp).fillMaxHeight()) {
            Column(Modifier.padding(top = 9.dp)) {
                Text(f.time(leg.departure), style = Type.figures.copy(fontWeight = Type.strong.fontWeight, textDecoration = if (leg.cancelled) TextDecoration.LineThrough else null))
                val scheduled = leg.scheduledDeparture
                if (scheduled != null && (leg.delay ?: 0) != 0) Text(f.time(scheduled), style = Type.small.copy(textDecoration = TextDecoration.LineThrough), color = t.soft)
            }
            Text(f.time(leg.arrival), Modifier.align(Alignment.BottomStart).padding(bottom = 9.dp), style = Type.figures)
        }
        Box(Modifier.width(24.dp).fillMaxHeight().drawBehind {
            val x = size.width / 2
            drawLine(color, Offset(x, 19.dp.toPx()), Offset(x, size.height - 19.dp.toPx()), 8.dp.toPx(), StrokeCap.Round)
            for (y in listOf(19.dp.toPx(), size.height - 19.dp.toPx())) {
                drawCircle(color, 8.dp.toPx(), Offset(x, y))
                drawCircle(Paper, 4.dp.toPx(), Offset(x, y))
            }
        })
        Column(Modifier.weight(1f).tap(shape = Corners.badge) { if (leg.stops.isEmpty()) model.showLine(leg.geometry) else open = !open }.padding(start = 10.dp, top = 7.dp, bottom = 7.dp)) {
            Text(leg.from.name, style = Type.strong)
            leg.from.platform?.let { Text(stringResource(R.string.platform, it), style = Type.small, color = t.soft) }
            Row(Modifier.padding(vertical = 7.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                LineBadge(leg.line, leg.kind, leg.color, leg.textColor, small = true)
                Text(leg.headsign.orEmpty(), style = Type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (leg.cancelled) Text(stringResource(R.string.cancelled), style = Type.label, color = t.closed)
            else if (leg.realtime) Row(verticalAlignment = Alignment.CenterVertically) {
                val delay = leg.delay ?: 0
                Icon(Icons.Live, null, Modifier.padding(end = 5.dp).size(14.dp), if (delay >= 3) t.late else t.open)
                Text(if (delay >= 1) pluralStringResource(R.plurals.late, delay, delay) else stringResource(R.string.on_time), style = Type.small, color = if (delay >= 3) t.late else t.open)
            }
            if (leg.told.here.isNotEmpty()) AlertLine(leg.told.here, Modifier.offset(x = (-8).dp)) { model.openAlerts(leg) }
            else if (leg.told.isNotEmpty()) Text(pluralStringResource(R.plurals.alerts_few, leg.told.size, leg.told.size), Modifier.offset(x = (-8).dp).tap(shape = Corners.badge) { model.openAlerts(leg) }.padding(horizontal = 8.dp, vertical = 12.dp), style = Type.small, color = t.tint)
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${pluralStringResource(R.plurals.stops, leg.stops.size + 1, leg.stops.size + 1)} · ${Format.duration(leg.seconds)}", style = Type.small, color = t.soft)
                if (leg.stops.isNotEmpty()) Icon(if (open) Icons.Up else Icons.Down, null, Modifier.padding(start = 6.dp).size(13.dp), t.soft)
            }
            if (open) for (s in leg.stops) Row(Modifier.padding(vertical = 3.dp), Arrangement.spacedBy(10.dp)) {
                Text(s.time?.let(f::time).orEmpty(), style = Type.figures, color = t.soft)
                Text(s.name, style = Type.small)
            }
            Text(leg.to.name, Modifier.padding(top = 6.dp), style = Type.strong)
        }
    }
}

// ----- One vehicle's run -----

@Composable
fun RunHead(model: AppModel, p: RunPanel) {
    val d = p.departure
    Row(Modifier.padding(start = 18.dp, end = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        LineBadge(d.line, d.kind, d.color, d.textColor)
        Text(d.headsign ?: d.line.orEmpty(), Modifier.weight(1f), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        DiscButton(Icons.Close, stringResource(R.string.close), ink = tints.soft) { model.back() }
    }
}

@Composable
fun RunBody(model: AppModel, p: RunPanel, padding: PaddingValues) {
    val t = tints
    val now = rememberNow()
    LazyColumn(contentPadding = padding) {
        when (val load = p.run) {
            Load.Busy -> item { WaitingRows(6) }
            is Load.Failed -> item { Notice(stringResource(Words.failureText(load.failure)), Modifier.padding(top = 8.dp), Icons.Offline) }
            is Load.Ready -> {
                val leg = load.value
                val stops = listOf(leg.from) + leg.stops + leg.to
                // A run that goes back and forth all day passes the same stop many times: the passing nearest its own time.
                val here = stops.indices.filter { org.beyondmaps.core.Geodesy.quick(stops[it].position, p.departure.stop.position) < 200 }
                    .minByOrNull { i -> stops[i].time?.let { kotlin.math.abs(it.epochSecond - p.departure.time.epochSecond) } ?: Long.MAX_VALUE } ?: 0
                val color = leg.color?.let(::Color) ?: t.other
                if (leg.told.isNotEmpty()) item("told") {
                    if (leg.told.here.isNotEmpty()) AlertLine(leg.told.here, Modifier.padding(horizontal = 10.dp)) { model.openAlerts(leg) }
                    else Text(pluralStringResource(R.plurals.alerts_few, leg.told.size, leg.told.size), Modifier.padding(horizontal = 10.dp).tap(shape = Corners.badge) { model.openAlerts(leg) }.padding(horizontal = 8.dp, vertical = 14.dp), style = Type.label, color = t.tint)
                }
                itemsIndexed(stops.drop(here)) { i, s ->
                    val last = i == stops.size - here - 1
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.showStep(s.position) }.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        val past = s.time?.let { it < now } == true
                        Text(s.time?.let(model.graph.format::time).orEmpty(), Modifier.width(56.dp).padding(vertical = 12.dp), style = Type.figures, color = if (past) t.soft else t.text)
                        Box(Modifier.width(24.dp).fillMaxHeight().drawBehind {
                            val x = size.width / 2
                            drawLine(color, Offset(x, if (i == 0) size.height / 2 else 0f), Offset(x, if (last) size.height / 2 else size.height), 8.dp.toPx())
                            drawCircle(color, 7.dp.toPx(), center)
                            drawCircle(Paper, 3.5.dp.toPx(), center)
                        })
                        Text(s.name, Modifier.padding(start = 10.dp), style = if (i == 0 || last) Type.strong else Type.body, color = if (past) t.soft else t.text)
                    }
                }
                item("by") { Text(listOfNotNull("Transitous", p.asked?.let { age(it) }).joinToString(" · "), Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = t.soft) }
            }
        }
    }
}
