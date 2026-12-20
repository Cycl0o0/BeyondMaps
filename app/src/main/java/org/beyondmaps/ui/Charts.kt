package org.beyondmaps.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.beyondmaps.core.Format
import org.beyondmaps.data.Profile
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import kotlin.math.roundToInt

// One series each: no legend, the line and the bars in the accent of the theme, everything else in the inks of the text.

@Composable
private fun mark(): Color = tints.mark

/** The bars beside the one that stands out. */
@Composable
internal fun quiet(): Color = tints.absent

/**
 * The hills of a route: meters from its start across, meters above the sea up. A finger on it reads the height there,
 * and [onPoint] shows the place on the map.
 */
@Composable
fun HillChart(profile: Profile, format: Format, described: String, modifier: Modifier = Modifier, onPoint: (Double?) -> Unit = {}) =
    // A flat route stays flat: the scale covers at least 40 m.
    Curve(profile.points, modifier, described, { format.elevation(it).toString() }, { format.distance(it).toString() }, floor = profile.min - 4, least = 40.0, onPoint = onPoint)

/**
 * One measure along a way. [title] writes it, [across] writes what runs under it. The scale starts at [floor] and covers
 * at least [least].
 */
@Composable
fun Curve(points: List<Pair<Double, Double>>, modifier: Modifier, described: String, title: (Double) -> String, across: (Double) -> String, floor: Double, least: Double, onPoint: (Double?) -> Unit = {}) {
    val line = mark()
    val t = tints
    var at by remember(points) { mutableStateOf<Int?>(null) }
    val first = points.first().first
    val length = (points.last().first - first).coerceAtLeast(1e-9)
    val top = points.maxOf { it.second }
    val span = maxOf((top - floor) * 1.06, least)
    Column(modifier.semantics { contentDescription = described }) {
        Row(Modifier.fillMaxWidth().height(22.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            val point = at?.let { points[it] }
            Text(title(point?.second ?: top), style = Type.figures.copy(fontWeight = Type.strong.fontWeight), color = t.text)
            if (point != null) Text(across(point.first), style = Type.figures, color = t.soft)
        }
        Canvas(
            Modifier.fillMaxWidth().height(92.dp).pointerInput(points) {
                awaitEachGesture {
                    fun read(x: Float) {
                        val wanted = first + (x / size.width).coerceIn(0f, 1f) * length
                        val i = points.binarySearchBy(wanted) { it.first }.let { if (it >= 0) it else (-it - 1).coerceIn(0, points.lastIndex) }
                        if (i != at) {
                            at = i
                            onPoint(points[i].first)
                        }
                    }
                    val down = awaitFirstDown()
                    read(down.position.x)
                    horizontalDrag(down.id) { change -> read(change.position.x); change.consume() }
                    at = null
                    onPoint(null)
                }
            },
        ) {
            fun place(p: Pair<Double, Double>) = Offset(((p.first - first) / length).toFloat() * size.width, size.height - ((p.second - floor) / span).toFloat() * (size.height - 6.dp.toPx()))
            for (k in 0..2) drawLine(t.line, Offset(0f, size.height * k / 2f), Offset(size.width, size.height * k / 2f), 1.dp.toPx())
            val path = Path().apply { points.forEachIndexed { i, p -> place(p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
            val area = Path().apply { addPath(path); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
            drawPath(area, line.copy(alpha = 0.12f))
            drawPath(path, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            at?.let { i ->
                val o = place(points[i])
                drawLine(t.soft, Offset(o.x, 0f), Offset(o.x, size.height), 1.dp.toPx())
                drawCircle(t.card, 7.dp.toPx(), o)
                drawCircle(line, 5.dp.toPx(), o)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.SpaceBetween) {
            Text(across(points.first().first), style = Type.small, color = t.soft)
            Text(across(points.last().first), style = Type.small, color = t.soft)
        }
    }
}

/** How busy a place usually is, hour by hour, for one day. The current hour stands out; touching a bar names it. */
@Composable
fun CrowdChart(hours: List<Int>, now: Int?, level: (Int) -> String, modifier: Modifier = Modifier) {
    val strong = mark()
    val t = tints
    val quiet = quiet()
    val first = hours.indexOfFirst { it > 0 }.coerceAtLeast(0)
    val last = hours.indexOfLast { it > 0 }.coerceAtLeast(first)
    val shown = first..last
    var picked by remember(hours) { mutableStateOf<Int?>(null) }
    val told = picked ?: now?.takeIf { it in shown }
    Column(modifier.semantics { contentDescription = shown.joinToString { "$it h: ${level(hours[it])}" } }) {
        Text(told?.let { "$it h · ${level(hours[it])}" } ?: "", style = Type.figures, color = t.text)
        Canvas(
            Modifier.fillMaxWidth().height(72.dp).padding(top = 6.dp).pointerInput(hours) {
                awaitEachGesture {
                    fun read(x: Float) { picked = first + (x / size.width * shown.count()).toInt().coerceIn(0, shown.count() - 1) }
                    val down = awaitFirstDown()
                    read(down.position.x)
                    horizontalDrag(down.id) { change -> read(change.position.x); change.consume() }
                }
            },
        ) {
            val slot = size.width / shown.count()
            val bar = minOf(slot - 2.dp.toPx(), 22.dp.toPx())
            drawLine(t.line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            for (h in shown) {
                val tall = size.height * hours[h] / 100f
                if (tall <= 0) continue
                val x = (h - first) * slot + (slot - bar) / 2
                val r = CornerRadius(4.dp.toPx())
                val box = RoundRect(x, size.height - tall, x + bar, size.height, topLeftCornerRadius = r, topRightCornerRadius = r, bottomLeftCornerRadius = CornerRadius.Zero, bottomRightCornerRadius = CornerRadius.Zero)
                drawPath(Path().apply { addRoundRect(box) }, if (h == told) strong else quiet)
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 4.dp).clearAndSetSemantics { }) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                for (h in listOf(first, (first + last) / 2, last).distinct()) Text("$h h", style = Type.small, color = t.soft)
            }
        }
    }
}

/**
 * A public transport trip drawn to the scale of its minutes: each ride as long as it lasts, in the color of its line;
 * walks and waits as thin dotted stretches between them.
 */
@Composable
fun TripBar(parts: List<TripPart>, modifier: Modifier = Modifier) {
    val t = tints
    Canvas(modifier.fillMaxWidth().height(10.dp).clearAndSetSemantics { }) {
        val total = parts.sumOf { it.seconds }.coerceAtLeast(1.0)
        val gap = 2.dp.toPx()
        var x = 0f
        val room = size.width - gap * (parts.size - 1)
        for (p in parts) {
            val w = (p.seconds / total).toFloat() * room
            if (p.color == null) {
                val y = size.height / 2
                var dot = x + 2.dp.toPx()
                while (dot < x + w - 1.dp.toPx()) {
                    drawCircle(t.soft, 1.5.dp.toPx(), Offset(dot, y))
                    dot += 6.dp.toPx()
                }
            } else {
                drawRoundRect(p.color, Offset(x, 0f), Size(w.coerceAtLeast(4.dp.toPx()), size.height), CornerRadius(5.dp.toPx()))
                if (contrast(p.color, t.card) < 1.5f) drawRoundRect(t.soft, Offset(x, 0f), Size(w, size.height), CornerRadius(5.dp.toPx()), style = Stroke(1.dp.toPx()))
            }
            x += w + gap
        }
    }
}

data class TripPart(val seconds: Double, val color: Color?)
