package org.beyondmaps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Agreement
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Place
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.transitKind
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Reached
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.map.Markers
import org.beyondmaps.map.ReachPainter
import org.beyondmaps.map.Trace
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import kotlin.math.abs
import kotlin.math.cos

// ----- What can be done from a point -----

/** The tools that start from a point of the map. */
@Composable
fun PointTools(model: AppModel, at: LatLon, name: String?) {
    Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp), Arrangement.spacedBy(8.dp)) {
        WordButton(stringResource(R.string.reach), Modifier.weight(1f), Icons.Timer) { model.openReach(at, name) }
        WordButton(stringResource(R.string.measure), Modifier.weight(1f), Icons.Ruler) { model.openMeasure(at) }
    }
}

fun AppModel.openReach(at: LatLon, name: String?) {
    val p = ReachPanel(at, name, TravelMode.Transit)
    push(p)
    reach(p)
}

/** Asks again for another way of travelling, or another time. */
fun AppModel.reach(p: ReachPanel) {
    p.job?.cancel()
    p.reach = Load.Busy
    p.job = viewModelScope.launch {
        attempt(20_000) { graph.reach.find(p.from, p.mode, p.minutes) }
            .onSuccess { r ->
                p.reach = Load.Ready(r)
                if (panel === p) r.bounds?.let { b -> map.fit(if (p.mode == TravelMode.Transit) near(r.from, r.stops.map { it.at }) else listOf(LatLon(b.south, b.west), LatLon(b.north, b.east)), extraDp = 20) }
            }
            .onFailure { p.reach = Load.Failed(it.failure) }
    }
}

/** A train may go very far: the map shows what is around. */
private fun near(from: LatLon, stops: List<LatLon>): List<LatLon> = stops.sortedBy { Geodesy.quick(it, from) }.let { s -> s.take((s.size * 0.93).toInt().coerceAtLeast(1)) + from }

fun AppModel.openMeasure(at: LatLon) = push(MeasurePanel(at))

fun AppModel.measureTo(p: MeasurePanel, at: LatLon) {
    p.points += at
    profile(p)
}

fun AppModel.measureBack(p: MeasurePanel) {
    if (p.points.size > 1) p.points.removeAt(p.points.lastIndex)
    profile(p)
}

/** The hills along the line, once it has stopped growing. */
private fun AppModel.profile(p: MeasurePanel) {
    p.job?.cancel()
    p.profile = null
    p.job = viewModelScope.launch {
        delay(1_200)
        if (p.points.size > 1) p.profile = attempt(8_000) { graph.terrain.profile(p.points.toList()) }.getOrNull()
    }
}

internal fun measured(p: MeasurePanel, color: Int): Trace = Trace(if (p.points.size > 1) listOf(Trace.Way(p.points.toList(), onFoot = false, known = true, color = color, faded = false)) else emptyList(), p.points.toList())

/** Square meters inside a closed line (shoelace formula on a plane around its first point). */
internal fun area(points: List<LatLon>): Double {
    if (points.size < 3) return 0.0
    val o = points.first()
    val k = cos(Math.toRadians(o.lat))
    val xy = points.map { (it.lon - o.lon) * k * Geodesy.METERS_PER_DEGREE to (it.lat - o.lat) * Geodesy.METERS_PER_DEGREE }
    return abs(xy.indices.sumOf { i -> xy[i].let { (x, y) -> xy[(i + 1) % xy.size].let { (u, v) -> x * v - u * y } } }) / 2
}

// ----- How far -----

@Composable
fun ReachHead(model: AppModel, p: ReachPanel) = TitleHead(stringResource(R.string.reach), stringResource(R.string.reach_from, p.name ?: stringResource(R.string.my_position)), onClose = { model.back() })

@Composable
fun ReachBody(model: AppModel, p: ReachPanel, padding: PaddingValues) {
    val t = tints
    val settings by model.settings.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = padding) {
        item("mode") {
            Row(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(Corners.group).background(t.fill).padding(4.dp), Arrangement.spacedBy(4.dp)) {
                for ((mode, label) in listOf(TravelMode.Transit to R.string.mode_transit, TravelMode.Walk to R.string.mode_walk, TravelMode.Cycle to R.string.mode_cycle, TravelMode.Drive to R.string.mode_drive)) {
                    val on = p.mode == mode
                    val words = stringResource(label)
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp).clip(Corners.button).background(if (on) t.action else t.fill).tap(role = Role.RadioButton) { p.mode = mode; model.reach(p) }
                            .semantics { contentDescription = words; this[SemanticsProperties.Selected] = on },
                        Alignment.Center,
                    ) { Icon(Icons.of(mode), null, Modifier.size(24.dp), if (on) t.onAction else t.text) }
                }
            }
        }
        item("time") { Pick(stringResource(R.string.reach_time), listOf(15, 30, 45, 60).map { it to "$it min" }, p.minutes) { p.minutes = it; model.reach(p) } }
        when (val load = p.reach) {
            Load.Busy -> item("wait") { WaitingRows(3) }
            is Load.Failed -> item("failed") { Notice(stringResource(Words.failureText(load.failure)), Modifier.padding(top = 8.dp), Icons.Offline, stringResource(R.string.retry)) { model.reach(p) } }
            is Load.Ready -> {
                val r = load.value
                item("bands") {
                    val shades = ReachPainter.shown(t.shades, model.graph.styles.shown(settings.base) == BaseMap.Mapbox)
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
                        r.bands.forEachIndexed { i, m ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.padding(end = 7.dp).size(18.dp).clip(Corners.badge).background(androidx.compose.ui.graphics.Color(shades[i])).border(1.dp, t.soft, Corners.badge))
                                Text("$m min", style = Type.figures)
                            }
                        }
                    }
                }
                if (p.mode == TravelMode.Transit) {
                    val far = notable(r.stops)
                    item("stops") { Heading(pluralStringResource(R.plurals.stops_reached, r.stops.size, r.stops.size), Modifier.padding(top = 4.dp)) }
                    items(far, key = { it.name + it.at.latLon() }) { s ->
                        ListRow(
                            s.name, lead = { IconDisc(Icons.of(kind(s.modes)), ground = t.fill, ink = t.tint) },
                            onClick = { model.directionsFrom(p.from, p.name, Place(s.name, s.at, kind(s.modes), null), TravelMode.Transit) },
                            trailing = { Text("${s.minutes} min", style = Type.figures) },
                        )
                    }
                    item("by") { Text(stringResource(R.string.reach_transit_note) + " · transitous.org/sources", Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = t.soft) }
                } else item("by") { Text(stringResource(if (p.mode == TravelMode.Drive) R.string.reach_drive_note else R.string.reach_note), Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = t.soft) }
            }
        }
    }
}

/** The stops worth naming: the busiest, each station once whatever its operators call it. */
private fun notable(stops: List<Reached>): List<Reached> {
    val kept = ArrayList<Reached>()
    for (s in stops.filter { it.minutes > 4 }.sortedByDescending { it.importance }) {
        if (kept.size == 14) break
        if (kept.none { k -> Geodesy.quick(k.at, s.at) < 400 && Agreement.similarity(k.name, s.name) >= 0.5 }) kept += s
    }
    return kept.sortedBy { it.minutes }
}

/** The busiest way to travel a stop offers. */
private fun kind(modes: List<String>): Kind = modes.mapNotNull(::transitKind).minByOrNull { listOf(Kind.Rail, Kind.Metro, Kind.Tram, Kind.Ferry, Kind.Bus).indexOf(it).let { i -> if (i < 0) 9 else i } } ?: Kind.Bus

// ----- Measuring -----

@Composable
fun MeasureHead(model: AppModel, p: MeasurePanel) = TitleHead(
    if (p.points.size > 1) model.graph.format.distance(Geodesy.length(p.points)).toString() else stringResource(R.string.measure),
    if (p.points.size > 1) pluralStringResource(R.plurals.points, p.points.size, p.points.size) else stringResource(R.string.measure_how), onClose = { model.back() },
)

@Composable
fun MeasureBody(model: AppModel, p: MeasurePanel, padding: PaddingValues) {
    val f = model.graph.format
    LazyColumn(contentPadding = padding) {
        if (p.points.size > 1) {
            item("actions") {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                    WordButton(stringResource(R.string.undo), Modifier.weight(1f), Icons.Back) { model.measureBack(p) }
                    WordButton(stringResource(R.string.directions), Modifier.weight(1f), Icons.Directions) { model.directionsFrom(p.points.first(), null, Place(p.points.last().decimal(), p.points.last(), Kind.Place, null), TravelMode.Walk) }
                }
            }
            item("figures") {
                val direct = Geodesy.distance(p.points.first(), p.points.last())
                val bearing = Geodesy.bearing(p.points.first(), p.points.last())
                Cells(buildList {
                    if (p.points.size > 2) add(stringResource(R.string.straight) to { Text(f.distance(direct).toString(), style = Type.strong, maxLines = 1) })
                    add(stringResource(R.string.heading) to { Text("${Math.round(bearing)}° ${compass(bearing)}", style = Type.strong, maxLines = 1) })
                    if (p.points.size > 2) add(stringResource(R.string.area) to { Text(surface(area(p.points), model.graph.locale), style = Type.strong, maxLines = 1) })
                })
            }
            p.profile?.let { profile ->
                item("hills") {
                    HillChart(profile, f, "${stringResource(R.string.hills)}: ${stringResource(R.string.climb, f.elevation(profile.climb), f.elevation(profile.descent))}", Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp))
                    Text(stringResource(R.string.climb, f.elevation(profile.climb), f.elevation(profile.descent)), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = Type.small, color = tints.soft)
                }
            }
        }
    }
}

private fun surface(m2: Double, locale: java.util.Locale): String = when {
    m2 < 10_000 -> String.format(locale, "%,.0f\u00A0m²", m2)
    m2 < 1_000_000 -> String.format(locale, "%.1f\u00A0ha", m2 / 10_000)
    else -> String.format(locale, "%.2f\u00A0km²", m2 / 1_000_000)
}
