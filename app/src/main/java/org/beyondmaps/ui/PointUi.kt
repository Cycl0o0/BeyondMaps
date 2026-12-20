package org.beyondmaps.ui

import android.hardware.GeomagneticField
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Address
import org.beyondmaps.core.Facts
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Grids
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.MapWords
import org.beyondmaps.core.Mercator
import org.beyondmaps.core.Nearby
import org.beyondmaps.core.Service
import org.beyondmaps.core.Sun
import org.beyondmaps.core.Trait
import org.beyondmaps.core.Verdict
import org.beyondmaps.core.folded
import org.beyondmaps.core.written
import org.beyondmaps.data.PointInfo
import org.beyondmaps.location.Fix
import org.beyondmaps.location.Satellite
import org.beyondmaps.location.satellites
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ----- A sheet of facts -----

/** A label and what it says, side by side. The text can be selected. */
@Composable
fun Fact(label: String, value: String, mark: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(start = 16.dp, end = 14.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.width(112.dp).padding(top = 1.dp), style = Type.small, color = tints.soft)
        Text(value, Modifier.weight(1f), style = Type.figures)
        mark?.invoke()
    }
}

/** Facts on a quiet ground, under their title. */
@Composable
fun FactSheet(title: String, trailing: (@Composable () -> Unit)? = null, rows: List<@Composable () -> Unit>) {
    Column {
        Heading(title, Modifier.padding(top = 18.dp)) { trailing?.invoke() }
        SelectionContainer {
            Column(Modifier.padding(horizontal = 14.dp).padding(top = 2.dp).fillMaxWidth().clip(Corners.group).background(tints.fill).padding(vertical = 4.dp)) {
                rows.forEachIndexed { i, row ->
                    if (i > 0) Rule(start = 16.dp, end = 0.dp)
                    row()
                }
            }
        }
    }
}

// ----- The address, part by part -----

/** Every part of the address of a point, voted on by the services; a part they do not agree on shows who says so. */
@Composable
fun AddressFacts(model: AppModel, found: Found, point: LatLon) {
    val by = found.by
    if (by.isEmpty()) return
    val format = model.graph.format
    fun part(get: (Address) -> String?): Verdict<String>? = Verdict.vote(by.mapNotNull { (s, p) -> get(p.address)?.let { s to it } }.toMap()) { it.folded() }
    val facts = remember(found) { Facts(by) }
    val match = found.best.kind.let { if (by.values.any { p -> p.kind == Kind.Address }) Kind.Address else it }
    val parts = listOf(
        // Without a number, the street says it all.
        R.string.address to facts.address.takeIf { match == Kind.Address }, R.string.street to part { it.street }, R.string.neighborhood to part { it.neighborhood }, R.string.postcode to part { it.postcode }, R.string.city to part { it.city },
        R.string.district to part { it.district }, R.string.region to part { it.region },
        R.string.country to part { a -> a.country?.let { c -> a.countryCode?.let { "$c ($it)" } ?: c } },
    )
    FactSheet(stringResource(R.string.address), { Stripes(facts.position?.agree.orEmpty(), differ = facts.position?.differ?.keys.orEmpty()) }, buildList {
        for ((label, verdict) in parts) if (verdict != null) add {
            Fact(stringResource(label), verdict.value, if (verdict.differ.isEmpty()) null else ({ Stripes(verdict.agree, differ = verdict.differ.keys) }))
        }
        found.best.fullAddress?.let { add { Fact(stringResource(R.string.full_address), it) } }
        add { Fact(stringResource(R.string.matched), stringResource(when (match) { Kind.Address -> R.string.matched_number; Kind.Street -> R.string.matched_street; else -> R.string.matched_area })) }
    })
    // An area holds the point: where its own point lies says nothing.
    val away = by.filterValues { it.kind == Kind.Address }.mapValues { Geodesy.quick(it.value.position, point) }.entries.sortedBy { it.value }
    if (away.isNotEmpty()) Text(
        stringResource(R.string.address_placed, away.joinToString { "${format.distance(it.value)} (${it.key.label})" }),
        Modifier.padding(start = 30.dp, end = 30.dp, top = 8.dp), style = Type.small, color = tints.soft,
    )
}

// ----- What is around -----

private val Trait.label: Int
    get() = when (this) {
        Trait.LandUse, Trait.LandCover -> R.string.trait_land
        Trait.Building -> R.string.trait_building
        Trait.Road -> R.string.trait_road
        Trait.Water -> R.string.trait_water
        Trait.Waterway -> R.string.trait_waterway
        Trait.Nature -> R.string.trait_nature
        Trait.Stop -> R.string.trait_stop
        Trait.Place -> R.string.trait_place
        Trait.Airport -> R.string.trait_airport
        Trait.Locality -> R.string.trait_locality
    }

private fun icon(n: Nearby): ImageVector = when (n.trait) {
    Trait.LandUse, Trait.LandCover -> Icons.Ground
    Trait.Building -> Icons.Services
    Trait.Road -> if (n.kind in setOf("footway", "path", "pedestrian", "steps", "sidewalk", "living street", "walkway")) Icons.Walk else if (n.kind == "cycleway") Icons.Bike else if (n.kind?.contains("rail") == true || n.kind == "tram") Icons.Rail else Icons.Street
    Trait.Water, Trait.Waterway -> Icons.Water
    Trait.Nature -> Icons.Park
    Trait.Stop -> if (n.kind?.contains("tram") == true) Icons.Tram else if (n.kind?.contains("rail") == true || n.kind?.contains("train") == true) Icons.Rail else Icons.Bus
    Trait.Place -> Icons.Pin
    Trait.Airport -> Icons.Airport
    Trait.Locality -> Icons.Area
}

/** How high the point is, and what is at and around it, with who says so. */
@Composable
fun AroundFacts(model: AppModel, info: PointInfo?) {
    val format = model.graph.format
    val language = model.graph.language()
    var all by remember { mutableStateOf(false) }
    var heights by remember { mutableStateOf(false) }
    val t = tints
    Heading(stringResource(R.string.surroundings), Modifier.padding(top = 18.dp)) {
        if (info?.waiting != false) LiveStripes(info?.heard.orEmpty(), emptySet(), emptySet(), checking = true)
    }
    if (info == null || (info.waiting && info.around.isEmpty() && info.height == null)) return WaitingRows(3)
    Column(Modifier.padding(horizontal = 14.dp).padding(top = 2.dp).fillMaxWidth().clip(Corners.group).background(t.fill)) {
        // What the ground is used for has as many names as there are services: one line for them all.
        val land = info.around.filter { it.here && (it.trait == Trait.LandUse || it.trait == Trait.LandCover) }
        val ground = if (land.isEmpty()) null else land[0].copy(kind = null, by = land.flatMap { it.by }.toSet())
        val list = listOfNotNull(ground) + (info.around - land.toSet())
        info.height?.let { h ->
            val band = info.band
            Column(Modifier.tap(shape = RectangleShape) { heights = !heights }) {
                AroundRow(Icons.Mountain, stringResource(R.string.elevation), null, "≈\u00A0${format.elevation(h.value)}", { Stripes(h.agree, differ = h.differ.keys) })
                if (heights) Column(Modifier.padding(start = 96.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(4.dp)) {
                    for (s in Service.entries) {
                        val said = if (s == Service.Mapbox) band?.let { "${format.elevation(it.first.toDouble()).value}–${format.elevation(it.last.toDouble())}" } else info.heights[s]?.let { format.elevation(it).toString() }
                        if (said != null) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Text(s.label, style = Type.small, color = t.soft)
                            Text(said, style = Type.figures)
                        }
                    }
                }
            }
        }
        if (list.isEmpty() && !info.waiting) Text(stringResource(if (info.failed.size >= 4) Words.failureText(info.failed.values.first()) else R.string.nothing_around), Modifier.padding(16.dp), style = Type.small, color = t.soft)
        val shown = if (all) list else list.take(7)
        shown.forEachIndexed { i, n ->
            if (i > 0 || info.height != null) Rule(start = 96.dp, end = 0.dp)
            val kind = if (n === ground) land.mapNotNull { it.kind }.distinct().joinToString { MapWords.of(it, language) } else n.kind?.let { MapWords.of(it, language) }
            val more = listOfNotNull(kind?.takeIf { it.isNotEmpty() && it != n.name?.lowercase() }, n.heightM?.let { stringResource(R.string.tall, format.elevation(it).toString()) }).joinToString(" · ")
            Box(if (n.at != null && !n.here) Modifier.tap(shape = RectangleShape) { model.openAround(n) } else Modifier) {
                AroundRow(icon(n), n.name ?: stringResource(n.trait.label), more.ifEmpty { null }, if (n.here) stringResource(R.string.at_the_point) else format.distance(n.distance).toString(), { Stripes(n.by) })
            }
        }
        if (list.size > 7) Box(Modifier.fillMaxWidth().tap(shape = RectangleShape) { all = !all }.heightIn(min = 48.dp), Alignment.Center) {
            Text(if (all) stringResource(R.string.less) else stringResource(R.string.see_all, list.size), style = Type.label, color = t.tint)
        }
    }
}

@Composable
private fun AroundRow(icon: ImageVector, title: String, more: String?, distance: String, mark: @Composable () -> Unit) {
    val t = tints
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(distance, Modifier.width(60.dp).padding(start = 8.dp), style = Type.figures, color = t.soft, textAlign = TextAlign.End, maxLines = 1)
        Icon(icon, null, Modifier.padding(start = 10.dp, end = 8.dp).size(18.dp), t.tint)
        Text(
            buildAnnotatedString {
                append(title)
                if (more != null) withStyle(SpanStyle(color = t.soft, fontWeight = Type.small.fontWeight)) { append("  $more") }
            },
            Modifier.weight(1f).padding(end = 10.dp), style = Type.figures, color = t.text,
        )
        mark()
    }
}

// ----- Numbers of the point -----

/** Eight directions, in the language of the app. */
@Composable
fun compass(degrees: Double): String = stringResource(R.string.compass_points).split(' ')[((degrees + 22.5) % 360 / 45).toInt().coerceIn(0, 7)]

/** The point on every grid, and what depends on where it is. */
@Composable
fun CoordinateFacts(model: AppModel, point: LatLon, mine: Boolean) {
    val format = model.graph.format
    val copy = rememberCopy(model)
    val zoom = model.map.zoom.toInt().coerceIn(0, 22)
    val fix by model.fix.collectAsStateWithLifecycle()
    val here = fix?.position.takeIf { !mine }
    fun decimal(v: Double, digits: Int) = String.format(model.graph.locale, "%.${digits}f", v)
    val (e, n) = Mercator.meters(point)
    val declination = remember(point) { GeomagneticField(point.lat.toFloat(), point.lon.toFloat(), 0f, System.currentTimeMillis()).declination.toDouble() }
    val sun = remember(point) { Sun.on(LocalDate.now(), point) }
    FactSheet(stringResource(R.string.coordinates), { DiscButton(Icons.Copy, stringResource(R.string.copy), ground = androidx.compose.ui.graphics.Color.Transparent, ink = tints.soft) { copy(point.decimal()) } }, buildList {
        add { Fact(stringResource(R.string.latitude), String.format(Locale.ROOT, "%.6f", point.lat)) }
        add { Fact(stringResource(R.string.longitude), String.format(Locale.ROOT, "%.6f", point.lon)) }
        add { Fact("DMS", point.dms()) }
        here?.let { from -> add { Fact(stringResource(R.string.from_you), Geodesy.bearing(from, point).let { "${format.distance(Geodesy.distance(from, point))} · ${it.roundToInt()}° ${compass(it)}" }) } }
        add { Fact("Plus Code", Grids.plusCode(point)) }
        Grids.lambert93(point)?.let { g -> add { Fact("Lambert-93", g.written()) } }
        Grids.utm(point)?.let { g -> add { Fact("UTM ${g.zone}", g.written()) } }
        add { Fact("EPSG:3857", org.beyondmaps.core.Grid("", e, n).written()) }
        add { Fact(stringResource(R.string.tile), "${Mercator.tile(point, zoom)}") }
        add { Fact(stringResource(R.string.ground_resolution), stringResource(R.string.per_pixel, decimal(Mercator.metersPerPixel(point.lat, zoom.toDouble()), if (zoom > 12) 2 else 0), zoom)) }
        add { Fact(stringResource(R.string.declination), "${decimal(abs(declination), 1)}° ${compass(if (declination >= 0) 90.0 else 270.0)}") }
        add {
            Fact(stringResource(R.string.sun), when {
                sun.rise != null && sun.set != null -> "${format.time(sun.rise)} – ${format.time(sun.set)}"
                sun.alwaysUp -> stringResource(R.string.sun_up)
                else -> stringResource(R.string.sun_down)
            })
        }
    })
}

// ----- Where the person is -----

@Composable
fun HereHead(model: AppModel, p: HerePanel) {
    val context = LocalContext.current
    val best = p.found?.best
    val fix by model.fix.collectAsStateWithLifecycle()
    val title = stringResource(R.string.my_position)
    TitleHead(title, best?.where?.homely(best.address.country, best.address.countryCode), onClose = { model.back() }) {
        fix?.let { f -> DiscButton(Icons.Share, stringResource(R.string.share), ink = tints.soft) { context.startActivity(model.share(best?.name ?: title, f.position)) } }
    }
}

@Composable
fun HereBody(model: AppModel, p: HerePanel, fix: Fix?, parked: Boolean, padding: PaddingValues) {
    val format = model.graph.format
    val context = LocalContext.current
    if (fix == null) return Notice(stringResource(R.string.waiting_position), Modifier.padding(top = 6.dp), Icons.Target)
    val heading by model.graph.location.heading.collectAsStateWithLifecycle()
    val sky by produceState<List<Satellite>?>(null) { satellites(context).collect { value = it } }
    LazyColumn(contentPadding = padding) {
        item("actions") {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                ActionButton(Icons.Search, stringResource(R.string.nearby), primary = true) { model.openSearch() }
                ActionButton(Icons.Parking, stringResource(if (parked) R.string.forget else R.string.park_here)) { model.park(fix.position, p.found?.best?.where) }
                ActionButton(Icons.Plus, stringResource(R.string.save)) { model.keepHere(fix.position, p.found) }
                ActionButton(Icons.Past, stringResource(R.string.history_short)) { model.openTimeline() }
            }
        }
        item("glance") {
            Cells(buildList {
                fix.accuracyM?.let { a -> add(stringResource(R.string.accuracy) to { Text("±\u00A0${format.distance(a)}", style = Type.strong, maxLines = 1) }) }
                fix.altitudeM?.let { a -> add(stringResource(R.string.elevation) to { Text(format.elevation(a).toString(), style = Type.strong, maxLines = 1) }) }
                fix.speed?.let { v -> add(stringResource(R.string.speed) to { Text(format.speed(v).toString(), style = Type.strong, maxLines = 1) }) }
                (fix.course ?: heading)?.let { h -> add(stringResource(R.string.heading) to { Text("${h.roundToInt() % 360}° ${compass(h)}", style = Type.strong, maxLines = 1) }) }
            })
        }
        item("live") { LiveRows(model, model.settings.collectAsStateWithLifecycle().value) }
        item("tools") { PointTools(model, fix.position, null) }
        item("topo") { TopoAsk(model, listOf(stringResource(R.string.ask_try_here), stringResource(R.string.ask_q_bike_near))) }
        p.found?.let { f -> item("address") { AddressFacts(model, f, p.at ?: fix.position) } } ?: p.failure?.let { item("failure") { Notice(stringResource(Words.failureText(it)), Modifier.padding(top = 14.dp), Icons.Offline) } }
        if (p.looking) item("around") { AroundFacts(model, p.info) }
        item("coordinates") { CoordinateFacts(model, fix.position, mine = true) }
        item("signal") { Signal(model, fix, sky) }
    }
}

@Composable
private fun Signal(model: AppModel, fix: Fix, sky: List<Satellite>?) {
    val format = model.graph.format
    val age by produceState(0L, fix) { while (true) { value = (android.os.SystemClock.elapsedRealtime() - fix.elapsedMs) / 1000; delay(1_000) } }
    FactSheet(stringResource(R.string.signal), rows = buildList {
        add { Fact(stringResource(R.string.source), stringResource(when (fix.provider) { "gps" -> R.string.source_gps; "network" -> R.string.source_network; else -> R.string.source_fused })) }
        add { Fact(stringResource(R.string.age), if (age < 3) stringResource(R.string.just_now) else stringResource(R.string.seconds_ago, age)) }
        fix.altitudeAccuracyM?.let { a -> add { Fact(stringResource(R.string.accuracy_height), "±\u00A0${format.elevation(a)}") } }
        if (!sky.isNullOrEmpty()) add { Fact(stringResource(R.string.satellites), stringResource(R.string.satellites_used, sky.count { it.used }, sky.size)) }
    })
    if (!sky.isNullOrEmpty()) SkyPlot(sky)
}

/** The sky as seen from below, north up: the zenith in the middle, the horizon at the edge. Filled: used for the position. */
@Composable
private fun SkyPlot(sky: List<Satellite>) {
    val t = tints
    val systems = sky.groupBy { it.system }.toList().sortedByDescending { it.second.size }
    val words = systems.joinToString { (name, l) -> "$name ${l.count { it.used }}/${l.size}" }
    val used = if (t.dark) t.go else t.mark
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp).clearAndSetSemantics { contentDescription = words }, Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        Box(Modifier.size(168.dp), Alignment.TopCenter) {
            Canvas(Modifier.size(168.dp)) {
                val r = size.minDimension / 2 - 10.dp.toPx()
                for (ring in 1..3) drawCircle(t.line, r * ring / 3, style = Stroke(1.dp.toPx()))
                drawLine(t.line, Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1.dp.toPx())
                drawLine(t.line, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1.dp.toPx())
                // Those in use are drawn last, on top.
                for (s in sky.filter { it.elevation >= 0 }.sortedBy { it.used }) {
                    val far = r * (1 - s.elevation.coerceIn(0f, 90f) / 90)
                    val a = Math.toRadians(s.azimuth.toDouble())
                    val at = Offset(center.x + (far * sin(a)).toFloat(), center.y - (far * cos(a)).toFloat())
                    if (s.used) {
                        drawCircle(t.card, 6.5.dp.toPx(), at)
                        drawCircle(used, 5.dp.toPx(), at)
                    } else drawCircle(t.soft, 3.5.dp.toPx(), at, style = Stroke(1.5.dp.toPx()))
                }
            }
            Text(stringResource(R.string.compass_points).substringBefore(' '), Modifier.background(t.card).padding(horizontal = 4.dp), style = Type.label, color = t.soft)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            for ((name, l) in systems.take(6)) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(name, style = Type.small, color = t.soft)
                Text("${l.count { it.used }}\u00A0/\u00A0${l.size}", style = Type.figures)
            }
        }
    }
}
