package org.beyondmaps.ui

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import org.beyondmaps.core.Lane
import org.beyondmaps.core.Maneuver
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The arrows of guidance, all drawn the same way: a stem from below, a bend, and a head pointing where to go. One
 * drawing serves the banner, the lanes, the steps and the notification.
 */
object Glyphs {
    /** Degrees to turn, clockwise from straight ahead. */
    fun angle(modifier: String?): Float = when (modifier) {
        "slight right" -> 45f
        "right" -> 90f
        "sharp right" -> 135f
        "uturn" -> -180f
        "sharp left" -> -135f
        "left" -> -90f
        "slight left" -> -45f
        else -> 0f
    }

    private fun paint(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun draw(canvas: android.graphics.Canvas, size: Float, maneuver: Maneuver, color: Int, faint: Int = color) {
        val type = maneuver.type
        when {
            type == "arrive" -> flag(canvas, size, color)
            type.startsWith("roundabout") || type == "rotary" || type == "exit roundabout" || type == "exit rotary" ->
                roundabout(canvas, size, angle(maneuver.modifier), maneuver.exit, color, faint)
            type == "fork" || type == "off ramp" || (type == "on ramp" && maneuver.modifier != "straight") -> fork(canvas, size, angle(maneuver.modifier), color, faint)
            type == "merge" -> arrow(canvas, size, 0f, color, size * 0.13f, mergeFrom = angle(maneuver.modifier))
            else -> arrow(canvas, size, angle(maneuver.modifier), color, size * 0.13f)
        }
    }

    private fun head(path: android.graphics.Path, x: Float, y: Float, degrees: Float, reach: Float) {
        val a = Math.toRadians(degrees.toDouble())
        for (side in listOf(-1, 1)) {
            val b = a + Math.PI - side * Math.PI / 4
            path.moveTo(x, y)
            path.lineTo(x + (reach * sin(b)).toFloat(), y - (reach * cos(b)).toFloat())
        }
    }

    fun arrow(canvas: android.graphics.Canvas, s: Float, degrees: Float, color: Int, width: Float, mergeFrom: Float? = null) {
        val path = android.graphics.Path()
        val paint = paint(color, width)
        if (degrees == -180f) {
            // Back the way one came.
            path.moveTo(s * 0.70f, s * 0.88f)
            path.lineTo(s * 0.70f, s * 0.38f)
            path.arcTo(s * 0.30f, s * 0.16f, s * 0.70f, s * 0.56f, 0f, -180f, false)
            path.lineTo(s * 0.30f, s * 0.72f)
            head(path, s * 0.30f, s * 0.74f, 180f, s * 0.21f)
            canvas.drawPath(path, paint)
            return
        }
        val a = Math.toRadians(degrees.toDouble())
        // The stem stands away from the side one turns to, so that every arrow sits in the middle of its square.
        val x = s * (0.5f - 0.22f * sin(a).toFloat())
        val pivot = s * when {
            degrees == 0f -> 0.5f
            kotlin.math.abs(degrees) < 90 -> 0.54f
            kotlin.math.abs(degrees) == 90f -> 0.40f
            else -> 0.30f
        }
        val reach = s * if (degrees == 0f) 0.38f else 0.46f
        val ex = x + reach * sin(a).toFloat()
        val ey = pivot - reach * cos(a).toFloat()
        val bend = s * 0.14f
        path.moveTo(x, s * 0.88f)
        if (degrees == 0f) path.lineTo(ex, ey) else {
            path.lineTo(x, pivot + bend)
            path.quadTo(x, pivot, x + bend * sin(a).toFloat(), pivot - bend * cos(a).toFloat())
            path.lineTo(ex, ey)
        }
        if (mergeFrom != null && mergeFrom != 0f) {
            val side = if (mergeFrom > 0) -1 else 1
            path.moveTo(x + side * s * 0.26f, s * 0.88f)
            path.quadTo(x + side * s * 0.24f, s * 0.62f, x, s * 0.50f)
        }
        head(path, ex, ey, degrees, s * 0.23f)
        canvas.drawPath(path, paint)
    }

    /** Two ways part: the one to take in full, the other faint. */
    private fun fork(canvas: android.graphics.Canvas, s: Float, degrees: Float, color: Int, faint: Int) {
        val side = if (degrees < 0) -1 else 1
        val straight = degrees == 0f
        val other = android.graphics.Path().apply {
            moveTo(s * 0.5f, s * 0.60f)
            quadTo(s * 0.5f, s * 0.44f, s * (0.5f - side * 0.24f), s * 0.20f)
        }
        canvas.drawPath(other, paint(faint, s * 0.10f))
        val path = android.graphics.Path().apply {
            moveTo(s * 0.5f, s * 0.88f)
            lineTo(s * 0.5f, s * 0.60f)
            if (straight) lineTo(s * 0.5f, s * 0.14f) else quadTo(s * 0.5f, s * 0.44f, s * (0.5f + side * 0.26f), s * 0.18f)
        }
        if (straight) head(path, s * 0.5f, s * 0.14f, 0f, s * 0.23f) else head(path, s * (0.5f + side * 0.26f), s * 0.18f, side * 42f, s * 0.23f)
        canvas.drawPath(path, paint(color, s * 0.13f))
    }

    private fun roundabout(canvas: android.graphics.Canvas, s: Float, degrees: Float, exit: Int?, color: Int, faint: Int) {
        val c = s * 0.5f
        val r = s * 0.21f
        canvas.drawCircle(c, s * 0.46f, r, paint(faint, s * 0.10f))
        // Driven anticlockwise from the bottom to the exit, as where one drives on the right.
        val out = if (degrees == -180f) -165f else degrees
        val sweep = -(180f - out).let { if (it <= 20f) it + 360f else it }
        val oval = android.graphics.RectF(c - r, s * 0.46f - r, c + r, s * 0.46f + r)
        val path = android.graphics.Path().apply {
            moveTo(c, s * 0.92f)
            lineTo(c, s * 0.46f + r)
            arcTo(oval, 90f, sweep, false)
            val a = Math.toRadians(out.toDouble())
            val x = c + (s * 0.42f * sin(a)).toFloat()
            val y = s * 0.46f - (s * 0.42f * cos(a)).toFloat()
            lineTo(x, y)
            head(this, x, y, out, s * 0.18f)
        }
        canvas.drawPath(path, paint(color, s * 0.11f))
        if (exit != null && exit in 1..9) {
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = s * 0.24f
                textAlign = Paint.Align.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            canvas.drawText("$exit", c, s * 0.46f - (text.ascent() + text.descent()) / 2, text)
        }
    }

    /** The end of the way: a flag on its pole. */
    private fun flag(canvas: android.graphics.Canvas, s: Float, color: Int) {
        canvas.drawLine(s * 0.28f, s * 0.14f, s * 0.28f, s * 0.90f, paint(color, s * 0.11f))
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val path = android.graphics.Path().apply {
            moveTo(s * 0.28f, s * 0.14f)
            lineTo(s * 0.84f, s * 0.14f)
            lineTo(s * 0.70f, s * 0.34f)
            lineTo(s * 0.84f, s * 0.54f)
            lineTo(s * 0.28f, s * 0.54f)
            close()
        }
        canvas.drawPath(path, fill)
    }

    fun bitmap(maneuver: Maneuver, size: Int, color: Int, faint: Int = color): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { draw(android.graphics.Canvas(it), size.toFloat(), maneuver, color, faint) }
}

@Composable
fun ManeuverGlyph(maneuver: Maneuver, color: Color, modifier: Modifier = Modifier, faint: Color = color.copy(alpha = 0.38f)) {
    Canvas(modifier) { drawIntoCanvas { Glyphs.draw(it.nativeCanvas, min(size.width, size.height), maneuver, color.toInt(), faint.toInt()) } }
}

/** A lane: the ways it leads, the one to follow in full. */
@Composable
fun LaneGlyph(lane: Lane, on: Color, off: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = min(size.width, size.height)
        val ways = lane.indications.ifEmpty { listOf("straight") }
        drawIntoCanvas { canvas ->
            ways.filter { it != lane.use }.forEach { Glyphs.arrow(canvas.nativeCanvas, s, Glyphs.angle(it), off.toInt(), s * 0.11f) }
            lane.use?.let { Glyphs.arrow(canvas.nativeCanvas, s, Glyphs.angle(it), on.toInt(), s * 0.13f) }
        }
    }
}

internal fun Color.toInt(): Int = android.graphics.Color.argb(alpha, red, green, blue)
