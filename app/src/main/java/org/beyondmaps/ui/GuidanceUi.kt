package org.beyondmaps.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Units
import org.beyondmaps.data.VoiceChoice
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.map.TripMap
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Dressed
import org.beyondmaps.ui.theme.Ink
import org.beyondmaps.ui.theme.OverRed
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.SignRed
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.nightTints
import org.beyondmaps.ui.theme.tints

/**
 * A trip under way, on the dark by day too: the arrow in the signal of the theme, white words, the road in its accent.
 * The banner says what to do next; the card below, when one arrives.
 */
@Composable
fun BoxScope.GuidanceLayer(model: AppModel, g: Guidance, voice: VoiceChoice, units: Units, wide: Boolean, top: Dp, bottom: Dp, small: Boolean, onMeasured: (banner: Int, card: Int) -> Unit) = Dressed(nightTints) {
    var banner by remember { mutableStateOf(0) }
    var card by remember { mutableStateOf(0) }
    val side = if (wide) Modifier.width(400.dp) else Modifier.fillMaxWidth()
    Column(Modifier.align(Alignment.TopStart).then(side).padding(start = 8.dp, end = 8.dp, top = top + 6.dp).onSizeChanged { banner = it.height; onMeasured(banner, card) }) {
        Banner(model, g, small)
        if (g.preview && !small && g.phase != Phase.Arrived) Row(
            Modifier.padding(top = 6.dp).heightIn(min = 48.dp).clip(Corners.pill).background(tints.go).tap(shape = Corners.pill) { model.graph.conductor.skip() }.padding(start = 16.dp, end = 12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.preview_next), color = tints.onGo, style = Type.label)
            Icon(Icons.Forward, null, Modifier.size(16.dp), tints.onGo)
        }
        val alone by model.graph.network.gone.collectAsStateWithLifecycle()
        val kept by model.graph.offline.trip.collectAsStateWithLifecycle()
        AnimatedVisibility(alone && !small && g.phase != Phase.Arrived) {
            Row(
                Modifier.padding(top = 6.dp).clip(Corners.pill).background(tints.card).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.padding(start = 14.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
                Arrangement.spacedBy(9.dp), Alignment.CenterVertically,
            ) {
                Icon(Icons.Offline, null, Modifier.size(17.dp), tints.go)
                Text(stringResource(if (kept == TripMap.Here) R.string.no_network_kept else R.string.no_network), style = Type.label)
            }
        }
    }
    if (small) return@Dressed
    Column(Modifier.align(Alignment.TopEnd).padding(end = 12.dp, top = if (wide) top + 10.dp else top + 14.dp + with(androidx.compose.ui.platform.LocalDensity.current) { banner.toDp() }), Arrangement.spacedBy(10.dp)) {
        val (icon, label) = when (voice) {
            VoiceChoice.Full -> Icons.VoiceOn to R.string.voice_on
            VoiceChoice.Alerts -> Icons.VoiceAlerts to R.string.voice_alerts
            VoiceChoice.Off -> Icons.VoiceOff to R.string.voice_off
        }
        Float(icon, stringResource(label)) {
            val next = VoiceChoice.entries[(voice.ordinal + 1) % 3]
            model.graph.conductor.setVoice(next)
            model.message = model.graph.context.getString(when (next) { VoiceChoice.Full -> R.string.voice_on; VoiceChoice.Alerts -> R.string.voice_alerts; VoiceChoice.Off -> R.string.voice_off })
        }
        if (model.away) Float(Icons.Locate, stringResource(R.string.recenter), tints.go, tints.onGo) { model.recenter() }
        else Float(Icons.Overview, stringResource(R.string.overview)) { model.overview() }
    }
    Column(Modifier.align(Alignment.BottomStart).then(side).padding(start = 8.dp, end = 8.dp, bottom = 8.dp).onSizeChanged { card = it.height; onMeasured(banner, card) }) {
        Speed(g, units, model.graph.format)
        Spacer(Modifier.height(8.dp))
        TripCard(model, g, bottom)
    }
}

@Composable
private fun Float(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, ground: Color = Ink, ink: Color = Paper, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).shadow(8.dp, CircleShape).background(ground, CircleShape).tap(shape = CircleShape, onClick = onClick), Alignment.Center) { Icon(icon, label, Modifier.size(25.dp), ink) }
}

@Composable
private fun Banner(model: AppModel, g: Guidance, small: Boolean) {
    val t = tints
    Column(
        Modifier.fillMaxWidth().shadow(12.dp, Corners.card).clip(Corners.card).background(t.card).animateContentSize(tween(220))
            .semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 20.dp, vertical = if (small) 12.dp else 18.dp),
    ) {
        when (g.phase) {
            Phase.Arrived -> Say(Icons.Trophy, stringResource(R.string.arrived), g.to)
            Phase.Rerouting -> Say(Icons.Refresh, stringResource(R.string.rerouting), g.to)
            Phase.Lost -> {
                val online by model.graph.network.online.collectAsStateWithLifecycle()
                Say(Icons.WarningFill, stringResource(R.string.off_route), stringResource(if (online) R.string.off_route_about else R.string.off_route_alone))
            }
            Phase.Waiting -> Say(Icons.Locate, stringResource(R.string.waiting_position), g.route.steps.firstOrNull()?.instruction ?: g.to)
            Phase.OnRoute -> if (g.leg != null) RideBanner(model, g) else TurnBanner(model, g, small)
        }
    }
}

@Composable
private fun Say(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(46.dp), tints.go)
        Column {
            Text(title, style = Type.title)
            Text(text, style = Type.body, color = tints.soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TurnBanner(model: AppModel, g: Guidance, small: Boolean) {
    val t = tints
    val next = g.next ?: g.step ?: return
    val d = model.graph.format.approach(g.progress.toNextM)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (small) 10.dp else 18.dp), Alignment.CenterVertically) {
        AnimatedContent(next.maneuver, transitionSpec = { (fadeIn(tween(180)) + slideInVertically { it / 3 }) togetherWith fadeOut(tween(120)) }, label = "maneuver") {
            ManeuverGlyph(it, tints.go, Modifier.size(if (small) 40.dp else 78.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(d.value, style = if (small) Type.number else Type.huge)
                Text(" ${d.unit}", Modifier.padding(bottom = if (small) 2.dp else 6.dp), style = if (small) Type.strong else Type.title)
            }
            Text(next.road ?: next.instruction, style = if (small) Type.strong else Type.heading.copy(fontSize = Type.title.fontSize * 0.86f, lineHeight = Type.title.lineHeight), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (next.sign != null && !small) Text(next.sign, style = Type.body, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (small) return
    // Lanes matter once the maneuver is near enough to choose one.
    val near = g.progress.toNextM < if (g.route.mode == TravelMode.Drive && (g.speed ?: 0.0) > 20) 1_500 else 500
    AnimatedVisibility(next.lanes.size >= 2 && near) {
        Column {
            Box(Modifier.padding(top = 14.dp, bottom = 10.dp).fillMaxWidth().height(1.dp).background(t.line))
            val described = stringResource(R.string.lanes, next.lanes.mapIndexedNotNull { i, l -> if (l.use != null) i + 1 else null }.joinToString(), next.lanes.size)
            Row(Modifier.fillMaxWidth().semantics { contentDescription = described }, Arrangement.spacedBy(8.dp)) {
                for (lane in next.lanes.take(8)) LaneGlyph(lane, tints.go, tints.absent, Modifier.size(36.dp))
            }
        }
    }
    // The maneuver after, when it follows closely.
    val after = g.after
    val between = g.next?.distanceM ?: 0.0
    AnimatedVisibility(after != null && between < 250 && g.progress.toNextM < 400 && after.maneuver.type != "arrive") {
        if (after != null) Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(stringResource(R.string.then), style = Type.strong, color = t.soft)
            ManeuverGlyph(after.maneuver, Paper, Modifier.size(28.dp))
            Text(after.road.orEmpty(), style = Type.row, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** On a public transport trip: the walk or the ride under way, and what comes after. */
@Composable
private fun RideBanner(model: AppModel, g: Guidance) {
    val t = tints
    val leg = g.leg ?: return
    val f = model.graph.format
    val now = rememberNow()
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        if (leg.isWalk) Icon(Icons.Walk, null, Modifier.size(52.dp), tints.go) else LineBadge(leg.line, leg.kind, leg.color, leg.textColor)
        Column(Modifier.weight(1f)) {
            if (leg.isWalk) {
                val d = f.approach(g.progress.toNextM)
                Text("${d.value} ${d.unit}", style = Type.number)
                Text(g.step?.instruction.orEmpty(), style = Type.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                val boarding = now < leg.departure
                Text(stringResource(if (boarding) R.string.board_at else R.string.get_off_at, f.time(if (boarding) leg.departure else leg.arrival)), style = Type.number)
                Text(if (boarding) "${leg.from.name} → ${leg.headsign.orEmpty()}" else leg.to.name, style = Type.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val after = g.route.legs.getOrNull(g.progress.step + 1)
    if (after != null) Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(stringResource(R.string.then), style = Type.strong, color = t.soft)
        if (after.isWalk) Icon(Icons.Walk, null, Modifier.size(20.dp), t.soft) else LineBadge(after.line, after.kind, after.color, after.textColor, small = true)
        Text(if (after.isWalk) after.to.name else "${f.time(after.departure)} · ${after.from.name}", style = Type.row, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The speed, and the limit as on its road sign. */
@Composable
private fun Speed(g: Guidance, units: Units, f: Format) {
    if (g.route.mode == TravelMode.Walk || g.route.mode == TravelMode.Transit || g.phase == Phase.Arrived) return
    val speed = g.speed ?: return
    val t = tints
    Row(Modifier.shadow(8.dp, Corners.pill).clip(Corners.pill).background(if (g.speeding) OverRed else t.card).padding(5.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        g.limit?.let { limit ->
            val text = stringResource(R.string.limit, f.limit(limit))
            Box(Modifier.size(52.dp).background(Paper, CircleShape).border(5.5.dp, SignRed, CircleShape).semantics { contentDescription = text }, Alignment.Center) {
                Text(f.limit(limit), style = Type.heading.copy(letterSpacing = Type.number.letterSpacing), color = Ink)
            }
        }
        val s = f.speed(speed)
        Column(Modifier.padding(start = if (g.limit == null) 14.dp else 0.dp, end = 16.dp, top = 2.dp, bottom = 2.dp)) {
            Text(s.value, style = Type.title.copy(fontFeatureSettings = "tnum"))
            Text(if (units == Units.Imperial) "mph" else "km/h", style = Type.small, color = if (g.speeding) Color.White else t.soft)
        }
    }
}

/** When one arrives, and the way out. Pulled open, the steps ahead. */
@Composable
private fun TripCard(model: AppModel, g: Guidance, bottom: Dp) {
    val t = tints
    val f = model.graph.format
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().shadow(12.dp, Corners.card).clip(Corners.card).background(t.card).animateContentSize(tween(240)).tap(shape = Corners.card) { open = !open }
            .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = bottom.coerceAtLeast(12.dp) + 2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (g.phase == Phase.Arrived) Text(g.to, Modifier.weight(1f), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            else {
                Figure(f.time(g.arrival), stringResource(R.string.arrival), Modifier.weight(1.15f))
                val left = g.progress.remainingS
                if (left < 3600) Figure("${Format.minutes(left)}", "min", Modifier.weight(0.8f)) else Figure(Format.duration(left).replace("\u00A0h\u00A0", ":"), "h", Modifier.weight(0.95f))
                f.distance(g.progress.remainingM).let { Figure(it.value, it.unit, Modifier.weight(0.85f)) }
            }
            // Going back once only asks: a trip is not lost by a wrong gesture.
            val asks = g.phase == Phase.Arrived || model.leaving
            Box(Modifier.heightIn(min = 54.dp).clip(Corners.pill).background(if (asks) t.go else t.fill).tap(shape = Corners.pill) { model.endTrip() }.padding(horizontal = 20.dp), Alignment.Center) {
                Text(stringResource(if (g.phase == Phase.Arrived) R.string.done else if (model.leaving) R.string.end_sure else R.string.end), style = Type.strong, color = if (asks) t.onGo else t.text)
            }
        }
        if (open && g.phase != Phase.Arrived) LazyColumn(Modifier.padding(top = 10.dp).heightIn(max = 300.dp)) {
            if (!g.preview) item {
                val context = LocalContext.current
                WordButton(stringResource(R.string.share_arrival), Modifier.padding(bottom = 6.dp), Icons.Share, ink = t.text) { model.sendTrip(g) { context.open(it) } }
            }
            itemsIndexed(g.route.steps.drop(g.progress.step + 1)) { _, s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    ManeuverGlyph(s.maneuver, Paper, Modifier.size(28.dp))
                    Text(s.instruction, Modifier.weight(1f), style = Type.body)
                    if (s.distanceM > 0) Text(f.distance(s.distanceM).toString(), style = Type.figures, color = t.soft)
                }
            }
        }
    }
}

@Composable
private fun Figure(value: String, label: String, modifier: Modifier) = Column(modifier.semantics(mergeDescendants = true) { }) {
    Text(value, style = Type.number, maxLines = 1)
    Text(label, style = Type.small, color = tints.soft, textAlign = TextAlign.Start)
}
