package org.beyondmaps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Congestion
import org.beyondmaps.core.Format
import org.beyondmaps.core.Route
import org.beyondmaps.core.Router
import org.beyondmaps.core.Service
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.Avoid
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Timing
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import kotlin.math.abs

@Composable
fun modeName(mode: TravelMode): String = stringResource(
    when (mode) {
        TravelMode.Drive -> R.string.mode_drive
        TravelMode.Transit -> R.string.mode_transit
        TravelMode.Walk -> R.string.mode_walk
        TravelMode.Cycle -> R.string.mode_cycle
    },
)

@Composable
fun DirectionsHead(model: AppModel, p: DirectionsPanel) {
    Column {
        val context = androidx.compose.ui.platform.LocalContext.current
        TitleHead(stringResource(R.string.directions), null, onClose = { model.back() }) {
            if (p.route != null) DiscButton(Icons.Share, stringResource(R.string.share), ink = tints.soft) { model.shareRoute(p) { context.startActivity(it) } }
        }
        Modes(model, p)
    }
}

/** The four ways to go, each with how long it takes. */
@Composable
private fun Modes(model: AppModel, p: DirectionsPanel) {
    val t = tints
    Row(Modifier.padding(horizontal = 14.dp).padding(bottom = 10.dp).fillMaxWidth().clip(Corners.group).background(t.fill).padding(4.dp), Arrangement.spacedBy(4.dp)) {
        for (mode in TravelMode.entries) {
            val on = mode == p.mode
            val load = p.routes[mode]
            val name = modeName(mode)
            val time = when (load) {
                is Load.Ready -> load.value.firstOrNull()?.let { Format.duration(it.durationS) } ?: "–"
                is Load.Failed -> "–"
                Load.Busy -> "…"
                null -> ""
            }
            Column(
                Modifier.weight(1f).clip(Corners.button).background(if (on) t.action else Color.Transparent)
                    .tap(shape = Corners.button) { model.setMode(p, mode) }
                    .semantics(mergeDescendants = true) { contentDescription = "$name $time"; this[SemanticsProperties.Selected] = on }
                    .padding(vertical = 8.dp),
                Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally,
            ) {
                val ink = if (on) t.onAction else t.text
                Icon(Icons.of(mode), null, Modifier.size(23.dp), ink)
                Text(time, style = Type.small.copy(fontWeight = Type.label.fontWeight, fontFeatureSettings = "tnum"), color = if (on) t.onAction else t.soft, maxLines = 1)
            }
        }
    }
}

@Composable
fun DirectionsBody(model: AppModel, p: DirectionsPanel, avoid: Set<Avoid>, car: org.beyondmaps.core.Emissions.Car, padding: PaddingValues) {
    // One present for the whole panel: every arrival is told from the same minute.
    val now = rememberNow()
    LazyColumn(contentPadding = padding) {
        item("stops") { Stops(model, p) }
        item("options") { Options(model, p, avoid) }
        when (val load = p.routes[p.mode]) {
            null -> Unit
            Load.Busy -> item("busy") { Column(Modifier.padding(top = 10.dp)) { WaitingRows(3) } }
            is Load.Failed -> item("failed") {
                val none = load.failure == Failure.NotFound
                val text = if (load.failure == Failure.Forbidden && p.stops.any { it?.position == null }) stringResource(R.string.allow_location_route)
                else if (none) stringResource(if (p.mode == TravelMode.Transit) R.string.no_transit else R.string.no_route) else stringResource(Words.failureText(load.failure))
                Notice(text, Modifier.padding(top = 12.dp), if (none) Icons.Info else Icons.Offline, stringResource(R.string.retry)) { model.compute(p) }
            }
            is Load.Ready -> {
                val (grams, least) = gramsOf(load.value, car)
                if (p.mode == TravelMode.Drive) item("greener") { Greener(model, p, car) }
                itemsIndexed(load.value, key = { i, _ -> "${p.mode}$i" }) { i, route ->
                    if (i > 0) Rule()
                    if (route.mode == TravelMode.Transit) TripRow(model, p, route, i, grams[i], least == i) else RouteRow(model, p, route, i, grams[i], least == i, now)
                }
                item("sky") { ArrivalSky(model, p, now) }
                if (p.mode == TravelMode.Drive) item("aware") { Awareness(model, p, car) }
                p.stops.lastOrNull()?.name?.let { to -> item("topo") { TopoAsk(model, listOf(stringResource(R.string.ask_q_compare, to), stringResource(R.string.ask_q_leave, to)), Modifier.padding(top = 8.dp)) } }
                if (routers(load.value).size > 1) item("opinions") { Opinions(model, p.route ?: load.value.first(), load.value) }
                p.profile?.let { (route, profile) ->
                    if (profile != null && route === p.route) item("hills") {
                        val f = model.graph.format
                        val told = stringResource(R.string.climb, f.elevation(profile.climb).toString(), f.elevation(profile.descent).toString())
                        Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp)) {
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                                Text(stringResource(R.string.hills), style = Type.heading)
                                Text(told, style = Type.figures, color = tints.soft)
                            }
                            HillChart(profile, f, told, Modifier.padding(top = 6.dp))
                        }
                    }
                }
                item("by") { Credit(routers(load.value), p.asked[p.mode]) }
                item("co2") { EmissionsCredit(model, p) }
            }
        }
    }
}

/** Who computed what is shown, as the services ask to be named. */
@Composable
private fun Credit(routers: List<Router>, asked: Long?) = Text(
    stringResource(R.string.routes_by, routers.joinToString { it.label }) +
        listOfNotNull(
            when {
                Router.Mapbox in routers -> "© Mapbox © OpenStreetMap"
                Router.Valhalla in routers -> "© OpenStreetMap"
                else -> null
            },
            if (Router.Transitous in routers) "transitous.org/sources" else null,
        ).joinToString("") { " · $it" } + asked?.let { " · ${age(it)}" }.orEmpty(),
    Modifier.padding(horizontal = 18.dp, vertical = 14.dp), style = Type.small, color = tints.soft,
)

/** The services that answered, in the order of their stripes, then the others. */
private fun routers(ways: List<Route>): List<Router> = ways.flatMap { r -> r.said.map { it.router } }.toSet().sortedBy { it.ordinal }

@Composable
private fun Stops(model: AppModel, p: DirectionsPanel) {
    val t = tints
    Row(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(Corners.group).background(t.fill), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            p.stops.forEachIndexed { i, stop ->
                if (i > 0) Rule(start = 46.dp, end = 0.dp)
                Row(
                    Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.openSearch(Purpose.Stop(p, i)) }.heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    val end = i == 0 || i == p.stops.lastIndex
                    Box(Modifier.size(16.dp), Alignment.Center) {
                        if (i == p.stops.lastIndex) Icon(Icons.Pin, null, Modifier.size(18.dp), t.tint)
                        else Box(Modifier.size(if (end) 12.dp else 9.dp).background(if (end) t.mark else t.soft, CircleShape))
                    }
                    Text(
                        if (stop == null) stringResource(R.string.choose_place) else stop.name ?: stop.position?.decimal() ?: stringResource(R.string.my_position),
                        Modifier.weight(1f), style = Type.row, color = if (stop == null) t.soft else t.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (p.stops.size > 2) DiscButton(Icons.Close, stringResource(R.string.remove), ground = Color.Transparent, ink = t.soft, size = 28.dp) { model.removeStop(p, i) }
                }
            }
            if (p.mode != TravelMode.Transit && p.stops.size < 8) {
                Rule(start = 46.dp, end = 0.dp)
                Row(Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.addStop(p) }.heightIn(min = 46.dp).padding(start = 16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    Icon(Icons.Plus, null, Modifier.size(16.dp), t.tint)
                    Text(stringResource(R.string.add_stop), style = Type.row, color = t.tint)
                }
            }
        }
        if (p.stops.size == 2) DiscButton(Icons.Swap, stringResource(R.string.swap), Modifier.padding(end = 4.dp), ground = t.card, ink = t.tint) { model.swap(p) }
    }
}

@Composable
private fun Options(model: AppModel, p: DirectionsPanel, avoid: Set<Avoid>) {
    var menu by remember { mutableStateOf(false) }
    var avoiding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val f = model.graph.format
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
        Box {
            val words = when (val timing = p.timing) {
                Timing.Now -> stringResource(R.string.leave_now)
                is Timing.DepartAt -> stringResource(R.string.leave_at, moment(timing.at, f))
                is Timing.ArriveBy -> stringResource(R.string.arrive_by, moment(timing.at, f))
            }
            Choice(words, p.timing != Timing.Now, icon = Icons.Clock) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = Corners.button, containerColor = tints.card) {
                DropdownMenuItem({ Text(stringResource(R.string.leave_now)) }, { menu = false; model.setTiming(p, Timing.Now) })
                DropdownMenuItem({ Text(stringResource(R.string.leave_later)) }, { menu = false; picking = false })
                DropdownMenuItem({ Text(stringResource(R.string.arrive_before)) }, { menu = false; picking = true })
            }
        }
        if (p.mode != TravelMode.Transit) Box {
            Choice(if (avoid.isEmpty()) stringResource(R.string.avoid) else stringResource(R.string.avoiding, avoid.size), avoid.isNotEmpty(), icon = Icons.Filter) { avoiding = true }
            DropdownMenu(avoiding, { avoiding = false }, shape = Corners.button, containerColor = tints.card) {
                for (a in Avoid.entries) {
                    if (p.mode != TravelMode.Drive && a != Avoid.Ferries) continue
                    DropdownMenuItem(
                        { Text(stringResource(avoidName(a))) },
                        { model.setAvoid(p, if (a in avoid) avoid - a else avoid + a) },
                        trailingIcon = { if (a in avoid) Icon(Icons.Check, null, Modifier.size(18.dp), tints.tint) },
                    )
                }
            }
        }
    }
    picking?.let { arrive -> MomentPicker(arrive, { picking = null }) { at -> picking = null; model.setTiming(p, if (arrive) Timing.ArriveBy(at) else Timing.DepartAt(at)) } }
}

fun avoidName(a: Avoid): Int = when (a) {
    Avoid.Tolls -> R.string.avoid_tolls
    Avoid.Motorways -> R.string.avoid_motorways
    Avoid.Ferries -> R.string.avoid_ferries
}

/** `18:30`, with the day when it is not today. */
@Composable
private fun moment(at: Instant, f: Format): String {
    val zoned = at.atZone(ZoneId.systemDefault())
    val locale = LocalConfiguration.current.locales[0]
    return if (zoned.toLocalDate() == ZonedDateTime.now().toLocalDate()) f.time(at) else "${zoned.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)} ${f.time(at)}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MomentPicker(arrive: Boolean, onDismiss: () -> Unit, onPick: (Instant) -> Unit) {
    val now = remember { LocalTime.now().plusMinutes(15) }
    val time = rememberTimePickerState(now.hour, now.minute / 5 * 5, is24Hour = true)
    var day by remember { mutableIntStateOf(0) }
    val locale = LocalConfiguration.current.locales[0]
    val today = remember { ZonedDateTime.now() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onPick(today.plusDays(day.toLong()).with(LocalTime.of(time.hour, time.minute)).toInstant()) }) { Text(stringResource(R.string.done), color = tints.tint) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = tints.tint) } },
        title = { Text(stringResource(if (arrive) R.string.arrive_before else R.string.leave_later), style = Type.heading) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 18.dp), Arrangement.spacedBy(6.dp)) {
                    for (d in 0..6) Choice(
                        when (d) {
                            0 -> stringResource(R.string.today)
                            1 -> stringResource(R.string.tomorrow)
                            else -> today.plusDays(d.toLong()).let { "${it.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)} ${it.dayOfMonth}" }
                        }, day == d,
                    ) { day = d }
                }
                TimePicker(time)
            }
        },
        containerColor = tints.card,
    )
}

/** Go, on the signal of the theme: what starts a trip. */
@Composable
private fun GoButton(text: String, onClick: () -> Unit) {
    Box(Modifier.clip(Corners.pill).background(tints.go).tap(shape = Corners.pill, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 20.dp), Alignment.Center) {
        Text(text, style = Type.heading, color = tints.onGo)
    }
}

@Composable
private fun RouteRow(model: AppModel, p: DirectionsPanel, route: Route, index: Int, grams: Double?, least: Boolean, now: Instant) {
    val t = tints
    val f = model.graph.format
    val on = p.chosen == index
    Row(
        Modifier.fillMaxWidth().background(if (on && p.shown.size > 1) t.fill.copy(alpha = 0.55f) else Color.Transparent)
            .tap(shape = androidx.compose.ui.graphics.RectangleShape) { if (on) model.openSteps(p) else model.choose(p, index) }.padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Format.duration(route.durationS), style = Type.number)
                // Who gives this way, and who gives others: the stripes, once more than one service answered.
                val answered = p.shown.flatMap { r -> r.said.mapNotNull { it.router.service } }.toSet()
                if (answered.size > 1) {
                    val near = route.said.mapNotNull { it.router.service }.toSet()
                    Stripes(near, Modifier.padding(start = 10.dp), differ = answered - near)
                }
            }
            val arrival = when (val timing = p.timing) {
                is Timing.ArriveBy -> stringResource(R.string.leave_before, f.time(timing.at.minusSeconds(route.durationS.toLong())))
                is Timing.DepartAt -> stringResource(R.string.arrival_at, f.time(timing.at.plusSeconds(route.durationS.toLong())))
                Timing.Now -> stringResource(R.string.arrival_at, f.time(now.plusSeconds(route.durationS.toLong())))
            }
            Text("${f.distance(route.distanceM)} · $arrival", style = Type.body, color = t.text, maxLines = 1)
            if (route.quiet) Row(Modifier.padding(top = 2.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                Icon(Icons.Leaf, null, Modifier.size(14.dp), t.open)
                Text(stringResource(R.string.bike_quiet), style = Type.small, color = t.open, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (route.summary.isNotEmpty()) Text(stringResource(R.string.via, route.summary), style = Type.small, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Conditions(model, route)
            EmissionLine(model, grams, least, Modifier.padding(top = 3.dp))
        }
        if (on) GoButton(stringResource(if (model.startsHere(p)) R.string.go else R.string.preview)) { model.go(p) }
    }
}

/** Traffic, tolls, ferries and incidents of a route, in words. */
@Composable
private fun Conditions(model: AppModel, route: Route) {
    val t = tints
    val late = route.typicalS?.let { route.durationS - it } ?: 0.0
    val jammed = route.congestion.filter { it.value >= Congestion.Heavy }.sumOf { it.to - it.from }
    val traffic: Pair<String, Color>? = when {
        route.mode != TravelMode.Drive || route.congestion.isEmpty() -> null
        late > 240 -> stringResource(R.string.traffic_slower, Format.minutes(late)) to t.closed
        late < -240 -> stringResource(R.string.traffic_faster, Format.minutes(-late)) to t.open
        jammed > route.geometry.size / 20 -> stringResource(R.string.traffic_some) to t.late
        else -> stringResource(R.string.traffic_usual) to t.open
    }
    val toll = route.toll?.let { String.format(model.graph.locale, "%.2f %s", it.amount, if (it.currency == "EUR") "€" else it.currency) }
    val more = listOfNotNull(
        when {
            toll != null -> stringResource(R.string.toll_of, toll)
            route.hasToll -> stringResource(R.string.toll)
            else -> null
        },
        if (route.hasFerry) stringResource(R.string.ferry) else null,
        if (route.incidents.isNotEmpty()) pluralStringResource(R.plurals.incidents, route.incidents.size, route.incidents.size) else null,
    )
    if (traffic == null && more.isEmpty()) return
    Text(
        androidx.compose.ui.text.buildAnnotatedString {
            traffic?.let { (words, color) -> pushStyle(androidx.compose.ui.text.SpanStyle(color = color)); append(words); pop() }
            if (more.isNotEmpty()) append((if (traffic != null) " · " else "") + more.joinToString(" · "))
        },
        style = Type.small.copy(fontWeight = Type.label.fontWeight), color = t.text,
    )
}

private fun sameTime(route: Route, seconds: Double) = abs(seconds - route.durationS) <= maxOf(180.0, route.durationS * 0.15)

/**
 * The way looked at, as each service times it: those that give it, with their time; those that give another, with the
 * time of their quickest, in the color of what differs.
 */
@Composable
private fun Opinions(model: AppModel, route: Route, ways: List<Route>) {
    val t = tints
    val f = model.graph.format
    Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp)) {
        Text(stringResource(R.string.others_say), style = Type.heading)
        for (router in routers(ways)) {
            val own = route.said.firstOrNull { it.router == router }
            val e = own ?: ways.mapNotNull { w -> w.said.firstOrNull { it.router == router } }.minByOrNull { it.durationS } ?: continue
            Row(Modifier.padding(vertical = 5.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                val service = router.service
                // Valhalla and Transitous have no stripe of their own: an empty frame of the same size.
                if (service != null) Stripes(setOf(service), described = false)
                else Box(Modifier.size(22.dp, 18.dp).border(1.dp, t.line, RoundedCornerShape(3.dp)))
                Text(router.label, Modifier.width(74.dp), style = Type.label)
                Text(Format.duration(e.durationS), Modifier.width(84.dp), style = Type.figures.copy(fontWeight = Type.label.fontWeight), color = if (own != null && sameTime(route, e.durationS)) t.text else t.late)
                Text(f.distance(e.distanceM).toString(), Modifier.weight(1f), style = Type.figures, color = if (own != null) t.soft else t.late)
                if (own == null) Text(stringResource(R.string.other_way), style = Type.small, color = t.late)
            }
        }
    }
}

// ----- Steps -----

@Composable
fun StepsHead(model: AppModel, p: StepsPanel) {
    val route = p.directions.route
    TitleHead(route?.let { Format.duration(it.durationS) } ?: stringResource(R.string.steps), route?.let { "${model.graph.format.distance(it.distanceM)} · ${p.directions.stops.last().let { e -> e?.name ?: e?.position?.decimal() ?: stringResource(R.string.my_position) }}" }, onClose = { model.back() }) {
        if (route != null) Box(Modifier.padding(end = 2.dp, top = 2.dp)) { GoButton(stringResource(if (model.startsHere(p.directions)) R.string.go else R.string.preview)) { model.go(p.directions) } }
    }
}

@Composable
fun StepsBody(model: AppModel, p: StepsPanel, padding: PaddingValues) {
    val route = p.directions.route ?: return
    if (route.mode == TravelMode.Transit) return TripDetail(model, route, padding)
    val f = model.graph.format
    val t = tints
    LazyColumn(contentPadding = padding) {
        itemsIndexed(route.steps) { i, step ->
            if (i > 0) Rule(start = 72.dp)
            Row(
                Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.showStep(step.at) }.heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 9.dp),
                Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
            ) {
                ManeuverGlyph(step.maneuver, t.tint, Modifier.size(38.dp))
                Column(Modifier.weight(1f)) {
                    Text(step.instruction, style = Type.row)
                    if (step.distanceM > 0) Text(f.distance(step.distanceM).toString(), style = Type.figures, color = t.soft)
                }
            }
        }
        if (route.notices.isNotEmpty()) item { Notice(route.notices.joinToString("\n"), Modifier.padding(top = 10.dp)) }
        item { Spacer(Modifier.height(8.dp)) }
    }
}
