package org.beyondmaps.map

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.graphics.createBitmap
import org.beyondmaps.core.Kind
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import org.beyondmaps.palette.faded
import org.beyondmaps.ui.Icons

/** The marks drawn on the map, as bitmaps. */
object Markers {
    /** The red ring of a speed limit and the red of going over it, which are no theme's to change. */
    const val SIGN = 0xFFD8232A.toInt()
    const val OVER = 0xFFB3261E.toInt()

    /** How a place is marked. Its colors are those of the theme: the accent, the signal, and the dark for work. */
    enum class Look {
        /** A result. */
        Found,

        /** A place the person keeps. */
        Kept,
        Home,
        Work,

        /** Where the car was left. */
        Parked;

        fun ground(s: Shades): Int = when (this) {
            Found, Home -> s.action
            Work -> INK
            Kept, Parked -> s.go
        }

        fun ink(s: Shades): Int = when (this) {
            Found, Home -> s.onAction
            Work -> s.go
            Kept, Parked -> s.onGo
        }
    }

    private fun path(icon: ImageVector): Path {
        val out = Path()
        fun add(group: VectorGroup) {
            for (node in group) when (node) {
                is VectorPath -> out.addPath(node.pathData.toPath().asAndroidPath())
                is VectorGroup -> add(node)
            }
        }
        add(icon.root)
        return out
    }

    private fun Canvas.glyph(icon: ImageVector, cx: Float, cy: Float, size: Float, color: Int) {
        val scale = size / icon.viewportWidth
        val p = path(icon).apply { transform(Matrix().apply { setScale(scale, scale); postTranslate(cx - size / 2, cy - size / 2) }) }
        drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
    }

    /** An icon alone. */
    fun glyph(icon: ImageVector, size: Int, color: Int): Bitmap = createBitmap(size, size).also { Canvas(it).glyph(icon, size / 2f, size / 2f, size.toFloat(), color) }

    /** A balloon standing on its point. [chosen] is larger. */
    fun balloon(icon: ImageVector, look: Look, shades: Shades, density: Float, chosen: Boolean): Bitmap {
        val r = (if (chosen) 25f else 15f) * density
        val edge = 2.2f * density
        val tail = (if (chosen) 10f else 6f) * density
        val blur = 3f * density
        val w = (2 * (r + edge + blur)).toInt()
        val h = (2 * (r + edge) + tail + 2 * blur).toInt()
        val c = w / 2f
        val cy = blur + edge + r
        fun shape(radius: Float, tip: Float) = Path().apply {
            addCircle(c, cy, radius, Path.Direction.CW)
            op(Path().apply {
                moveTo(c - radius * 0.46f, cy + radius * 0.82f)
                quadTo(c - radius * 0.1f, cy + radius * 1.05f, c, cy + radius + tip)
                quadTo(c + radius * 0.1f, cy + radius * 1.05f, c + radius * 0.46f, cy + radius * 0.82f)
                close()
            }, Path.Op.UNION)
        }
        return createBitmap(w, h).also { b ->
            val canvas = Canvas(b)
            val outer = shape(r + edge, tail)
            canvas.drawPath(outer, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000; maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) })
            canvas.drawPath(outer, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE })
            canvas.drawPath(shape(r, tail * 0.55f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.ground(shades) })
            canvas.glyph(icon, c, cy, r * 1.12f, look.ink(shades))
            b.density = (density * 160).toInt()
        }
    }

    /** A disc lying on the map: saved places from afar, stops, the ends of a route. */
    fun disc(icon: ImageVector?, ground: Int, ink: Int, density: Float, radiusDp: Float, edge: Int = WHITE): Bitmap {
        val r = radiusDp * density
        val rim = 2f * density
        val s = (2 * (r + rim + density)).toInt()
        return createBitmap(s, s).also { b ->
            val canvas = Canvas(b)
            val c = s / 2f
            canvas.drawCircle(c, c, r + rim, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = edge })
            canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ground })
            if (icon != null) canvas.glyph(icon, c, c, r * 1.2f, ink)
            b.density = (density * 160).toInt()
        }
    }

    /** The way one is heading, on a disc; degrees from north. */
    fun heading(course: Float, shades: Shades, density: Float, radiusDp: Float): Bitmap = disc(null, shades.action, shades.onAction, density, radiusDp, edge = 0).also { b ->
        val c = b.width / 2f
        val d = density * radiusDp / 17f
        val arrow = Path().apply {
            moveTo(c, c - 9.5f * d)
            lineTo(c + 7.5f * d, c + 7.5f * d)
            quadTo(c, c + 3f * d, c - 7.5f * d, c + 7.5f * d)
            close()
        }
        Canvas(b).run {
            rotate(course, c, c)
            drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = shades.onAction })
        }
    }

    /** The puck asks for a shadow; ours is in its own drawing. */
    val nothing: Bitmap by lazy { createBitmap(1, 1) }

    /** The phone's own position, and the cone showing where it points, in the [tone] the theme gives them. */
    fun puck(density: Float, tone: Int): Bitmap = createBitmap((26 * density).toInt(), (26 * density).toInt()).also { b ->
        val canvas = Canvas(b)
        val c = b.width / 2f
        canvas.drawCircle(c, c, 11.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000; maskFilter = BlurMaskFilter(1.5f * density, BlurMaskFilter.Blur.NORMAL) })
        canvas.drawCircle(c, c, 10.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE })
        canvas.drawCircle(c, c, 7.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone })
        b.density = (density * 160).toInt()
    }

    fun cone(density: Float, tone: Int): Bitmap = createBitmap((92 * density).toInt(), (92 * density).toInt()).also { b ->
        val canvas = Canvas(b)
        val c = b.width / 2f
        val r = c
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(c, c, r, intArrayOf(faded(tone, 0.6), faded(tone, 0.4), faded(tone, 0.0)), floatArrayOf(0.2f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
        canvas.drawArc(RectF(0f, 0f, 2 * r, 2 * r), -122f, 64f, true, paint)
        b.density = (density * 160).toInt()
    }

    /** The arrow of guidance: the color of the position on a white disc, seen from a distance. */
    fun arrow(density: Float, tone: Int): Bitmap = createBitmap((62 * density).toInt(), (62 * density).toInt()).also { b ->
        val canvas = Canvas(b)
        val c = b.width / 2f
        val d = density
        canvas.drawCircle(c, c + d, 27 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000; maskFilter = BlurMaskFilter(3 * d, BlurMaskFilter.Blur.NORMAL) })
        canvas.drawCircle(c, c, 26 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE })
        val arrow = Path().apply {
            moveTo(c, c - 19 * d)
            lineTo(c + 14 * d, c + 14 * d)
            quadTo(c, c + 5 * d, c - 14 * d, c + 14 * d)
            close()
        }
        canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone; style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3 * d; strokeJoin = Paint.Join.ROUND })
        b.density = (density * 160).toInt()
    }

    /** The head of the white arrow drawn over a maneuver. */
    fun arrowHead(density: Float): Bitmap = createBitmap((26 * density).toInt(), (26 * density).toInt()).also { b ->
        val c = b.width / 2f
        val path = Path().apply {
            moveTo(c, 2 * density)
            lineTo(c + 11 * density, 20 * density)
            lineTo(c - 11 * density, 20 * density)
            close()
        }
        Canvas(b).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3 * density; strokeJoin = Paint.Join.ROUND })
        b.density = (density * 160).toInt()
    }

    /** A line as on the boards of the app: its name on its own color, with a white edge to stand out on the map. */
    fun badge(name: String, ground: Int, ink: Int, density: Float, edge: Int = 0): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13 * density
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            color = ink
        }
        val rim = if (edge != 0) 2 * density else 0f
        val h = 22 * density + 2 * rim
        val w = maxOf(h, paint.measureText(name) + 14 * density + 2 * rim)
        val b = createBitmap(w.toInt(), h.toInt())
        val canvas = Canvas(b)
        if (rim > 0) canvas.drawRoundRect(RectF(0f, 0f, w, h), 7 * density, 7 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = edge })
        canvas.drawRoundRect(RectF(rim, rim, w - rim, h - rim), 6 * density, 6 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ground })
        canvas.drawText(name, (w - paint.measureText(name)) / 2, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
        b.density = (density * 160).toInt()
        return b
    }

    /** The point of a vehicle, which way it goes: turned with it, in front of its badge. */
    fun nose(ink: Int, density: Float): Bitmap = createBitmap((14 * density).toInt(), (10 * density).toInt()).also { b ->
        val path = Path().apply {
            moveTo(b.width / 2f, 1 * density)
            lineTo(b.width - 1 * density, b.height - 1 * density)
            lineTo(1 * density, b.height - 1 * density)
            close()
        }
        Canvas(b).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL_AND_STROKE; strokeWidth = 1.5f * density; strokeJoin = Paint.Join.ROUND })
        b.density = (density * 160).toInt()
    }

    fun name(kind: Kind, look: Look, chosen: Boolean) = "pin-$kind-$look-$chosen"

    fun icon(kind: Kind, look: Look): ImageVector = when (look) {
        Look.Home -> Icons.Home
        Look.Work -> Icons.Work
        Look.Parked -> Icons.Parking
        Look.Kept -> if (kind == Kind.Place || kind.isAddress) Icons.Star else Icons.of(kind)
        Look.Found -> Icons.of(kind)
    }

    fun incident(kind: String): ImageVector = when (kind) {
        "accident", "brokenDownVehicle", "disabled_vehicle" -> Icons.Crash
        "roadWorks", "construction" -> Icons.Roadworks
        "roadClosed", "laneClosed", "road_closure", "lane_restriction", "road_hazard" -> Icons.Closed
        "jam", "congestion" -> Icons.Traffic
        "fog", "rain", "ice", "wind", "flooding", "weather" -> Icons.Weather
        else -> Icons.WarningFill
    }
}
