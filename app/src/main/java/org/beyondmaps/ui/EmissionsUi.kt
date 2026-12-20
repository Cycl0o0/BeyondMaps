package org.beyondmaps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.beyondmaps.R
import org.beyondmaps.core.Emissions
import org.beyondmaps.core.Format
import org.beyondmaps.core.Route
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.Settings
import org.beyondmaps.data.Timing
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant

// What a way emits, as the decree of 2022 on route planners had it shown: under each route, the way that emits least
// when it is reasonable, and for a drive the awareness message with its hashtag. The figures are ADEME's.

/** The hashtag the awareness messages end with; the same in every language. */
const val HASHTAG = "#SeDéplacerMoinsPolluer"

/** Timing from now when the routes leave now: a ride's wait counts. */
@Composable
private fun startOf(p: DirectionsPanel): Instant? = if (p.timing == Timing.Now) rememberNow() else null

/** The grams of each route of a list, and which one emits clearly less than the others. */
fun gramsOf(routes: List<Route>, car: Emissions.Car): Pair<List<Double?>, Int> {
    val grams = routes.map { Emissions.of(it, car) }
    val known = grams.filterNotNull()
    if (known.size < 2) return grams to -1
    val (least, most) = known.min() to known.max()
    return grams to if (most - least >= maxOf(50.0, most * 0.1)) grams.indexOf(least) else -1
}

/** Under a route: what it emits, and whether it is the one of the list that emits least. */
@Composable
fun EmissionLine(model: AppModel, grams: Double?, least: Boolean, modifier: Modifier = Modifier) {
    if (grams == null) return
    val t = tints
    val color = if (least) t.open else t.soft
    val words = stringResource(R.string.co2_of, model.graph.format.carbon(grams).toString()) + if (least) " · ${stringResource(R.string.co2_least)}" else ""
    Row(modifier.clearAndSetSemantics { contentDescription = words }, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Leaf, null, Modifier.size(14.dp), color)
        Text(words, Modifier.padding(start = 5.dp), style = Type.small, color = color, maxLines = 1)
    }
}

/** Over the drives: the way of going that emits least, when it is not much longer. A touch shows it. */
@Composable
fun Greener(model: AppModel, p: DirectionsPanel, car: Emissions.Car) {
    val drive = p.routes[TravelMode.Drive].value?.firstOrNull() ?: return
    val others = listOf(TravelMode.Transit, TravelMode.Cycle, TravelMode.Walk).mapNotNull { p.routes[it].value?.firstOrNull() }
    val now = startOf(p)
    val (route, grams) = Emissions.greener(drive, others, car, now) ?: return
    val driving = Emissions.of(drive, car) ?: return
    val t = tints
    val f = model.graph.format
    val longer = Emissions.total(route, now) - Emissions.total(drive, now)
    Row(
        Modifier.padding(horizontal = 14.dp, vertical = 6.dp).fillMaxWidth().clip(Corners.group).background(t.fill).tap(shape = Corners.group) { model.setMode(p, route.mode) }
            .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.of(route.mode), null, Modifier.size(24.dp), t.open)
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(
                    when (route.mode) {
                        TravelMode.Transit -> R.string.greener_transit
                        TravelMode.Cycle -> R.string.greener_cycle
                        else -> R.string.greener_walk
                    },
                    f.carbon(grams).toString(), f.carbon(driving).toString(),
                ),
                style = Type.label,
            )
            Text(
                when {
                    longer >= 60 -> stringResource(R.string.greener_longer, Format.duration(longer))
                    longer <= -60 -> stringResource(R.string.greener_shorter, Format.duration(-longer))
                    else -> stringResource(R.string.greener_same)
                },
                style = Type.small, color = t.soft,
            )
        }
        Icon(Icons.Forward, null, Modifier.size(16.dp), t.soft)
    }
}

/** Under the drives: the awareness message the decree chose for them, and what 110 instead of 130 would change here. */
@Composable
fun Awareness(model: AppModel, p: DirectionsPanel, car: Emissions.Car) {
    val route = p.route?.takeIf { it.mode == TravelMode.Drive } ?: return
    val t = tints
    val hint = Emissions.hint(route, p.routes[TravelMode.Transit].value?.firstOrNull(), car, startOf(p))
    val slower = if (hint == Emissions.Hint.Slower) Emissions.slower(route, car) else null
    Column(
        Modifier.padding(horizontal = 14.dp, vertical = 10.dp).fillMaxWidth().clip(Corners.group).background(t.fill).tap(shape = Corners.group) { model.openEmissions(p) }
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Leaf, null, Modifier.padding(top = 2.dp).size(20.dp), t.open)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        when (hint) {
                            Emissions.Hint.Slower -> R.string.hint_slower
                            Emissions.Hint.Short -> R.string.hint_short
                            Emissions.Hint.Transit -> R.string.hint_transit
                            Emissions.Hint.Share -> R.string.hint_share
                        },
                    ),
                    style = Type.body,
                )
                Text(HASHTAG, style = Type.strong.copy(fontSize = Type.body.fontSize))
                slower?.let { s -> Text(stringResource(R.string.hint_slower_here, Format.duration(s.seconds), model.graph.format.carbon(s.grams).toString()), Modifier.padding(top = 6.dp), style = Type.small, color = t.soft) }
                Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.co2_compare), style = Type.label, color = t.tint)
                    Icon(Icons.Forward, null, Modifier.padding(start = 4.dp).size(14.dp), t.tint)
                }
            }
        }
    }
}

/** After every list of routes: where the figures come from, and the comparison of the ways. */
@Composable
fun EmissionsCredit(model: AppModel, p: DirectionsPanel) {
    Row(
        Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.openEmissions(p) }.heightIn(min = 48.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Leaf, null, Modifier.size(14.dp), tints.soft)
        Text(stringResource(R.string.co2_credit), Modifier.weight(1f).padding(start = 6.dp), style = Type.small, color = tints.soft)
        Icon(Icons.Forward, null, Modifier.size(14.dp), tints.soft)
    }
}

/** Each way of going for this trip, its grams to scale; the one shown in the accent. Then how it is counted. */
@Composable
fun EmissionsBody(model: AppModel, e: EmissionsPanel, settings: Settings, padding: PaddingValues) {
    val p = e.directions
    val t = tints
    val f = model.graph.format
    val car = settings.car
    val ways = TravelMode.entries.mapNotNull { mode ->
        val route = if (mode == p.mode) p.route else p.routes[mode].value?.firstOrNull()
        route?.let { r -> Emissions.of(r, car)?.let { mode to it } }
    }
    val most = ways.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1.0
    val quiet = t.absent
    LazyColumn(contentPadding = padding) {
        item("ways") {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                for ((mode, grams) in ways) {
                    val words = "${modeName(mode)} : ${stringResource(R.string.co2_of, f.carbon(grams).toString())}"
                    Row(Modifier.heightIn(min = 44.dp).clearAndSetSemantics { contentDescription = words }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Icon(Icons.of(mode), null, Modifier.size(22.dp), if (mode == p.mode) t.text else t.soft)
                        BoxWithConstraints(Modifier.weight(1f)) {
                            // A way that emits nothing is a dot at the start.
                            val width = maxOf(10.dp, maxWidth * (grams / most).toFloat())
                            Box(Modifier.width(width).height(10.dp).clip(RoundedCornerShape(4.dp)).background(if (mode == p.mode) t.mark else quiet))
                        }
                        Text(f.carbon(grams).toString(), Modifier.width(72.dp), style = Type.figures, color = if (mode == p.mode) t.text else t.soft, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
        }
        item("car") {
            Pick(stringResource(R.string.co2_car), listOf(Emissions.Car.Combustion to stringResource(R.string.co2_car_combustion), Emissions.Car.Electric to stringResource(R.string.co2_car_electric)), car) { v ->
                model.graph.settings.change { it.copy(car = v) }
            }
        }
        item("how") { Text(stringResource(R.string.co2_how), Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = Type.body, color = t.soft) }
        item("source") { Text(stringResource(R.string.co2_source), Modifier.padding(horizontal = 18.dp, vertical = 8.dp), style = Type.small, color = t.soft) }
    }
}
