package org.beyondmaps.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import androidx.core.content.res.ResourcesCompat
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.map.Insets
import org.beyondmaps.map.Markers
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.WHITE

/** What is written on the map of the car, where the car has no place for it: the speed beside its limit, and Mapbox's name. */
class CarMarks(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val font: Typeface = ResourcesCompat.getFont(context, R.font.bricolage_grotesque)?.let { Typeface.create(it, 700, false) } ?: Typeface.DEFAULT_BOLD
    private val logo = ResourcesCompat.getDrawable(resources, com.mapbox.maps.plugin.logo.R.drawable.mapbox_logo_icon, null)

    private data class Speed(val value: String, val unit: String, val limit: String?, val over: Boolean)

    private var speed: Speed? = null

    /** What the car covers of the map. */
    var room = Insets()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var dark = true
        set(value) {
            field = value
            invalidate()
        }

    fun trip(g: Guidance?, f: Format) {
        val next = g?.takeIf { it.phase != Phase.Arrived }?.speed?.let { s -> f.speed(s).let { Speed(it.value, it.unit, g.limit?.let(f::limit), g.speeding) } }
        if (next == speed) return
        speed = next
        invalidate()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = RectF()

    override fun onDraw(canvas: Canvas) {
        val left = room.left + 14 * density
        val bottom = height - room.bottom - 12 * density
        val s = speed
        logo?.let {
            // Beside the speed, or in its place.
            val h = 20 * density
            val w = h * it.intrinsicWidth / it.intrinsicHeight
            val right = width - room.right - 14 * density
            it.setBounds((right - w).toInt(), (bottom - h).toInt(), right.toInt(), bottom.toInt())
            it.alpha = 220
            it.draw(canvas)
        }
        if (s != null) draw(canvas, s, left, bottom)
    }

    /** As on the phone: the road sign of the limit, then the speed; red when it is too much. */
    private fun draw(canvas: Canvas, s: Speed, left: Float, bottom: Float) {
        val d = density
        val h = 64 * d
        val pad = 6 * d
        paint.typeface = font
        paint.textSize = 28 * d
        val number = maxOf(paint.measureText(s.value), paint.measureText("00"))
        val sign = if (s.limit != null) h - 2 * pad else 0f
        val w = pad + sign + 12 * d + number + 18 * d
        shape.set(left, bottom - h, left + w, bottom)
        paint.setShadowLayer(8 * d, 0f, 3 * d, 0x66000000)
        paint.color = if (s.over) Markers.OVER else INK
        canvas.drawRoundRect(shape, h / 2, h / 2, paint)
        paint.clearShadowLayer()
        val middle = bottom - h / 2
        if (s.limit != null) {
            val r = sign / 2
            val x = left + pad + r
            paint.color = Markers.SIGN
            canvas.drawCircle(x, middle, r, paint)
            paint.color = WHITE
            canvas.drawCircle(x, middle, r - 5.5f * d, paint)
            paint.color = INK
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = (if (s.limit.length > 2) 19 else 23) * d
            canvas.drawText(s.limit, x, middle - (paint.ascent() + paint.descent()) / 2, paint)
        }
        val x = left + pad + sign + 12 * d
        paint.textAlign = Paint.Align.LEFT
        paint.color = WHITE
        paint.textSize = 28 * d
        canvas.drawText(s.value, x, middle + 4 * d, paint)
        paint.textSize = 13 * d
        paint.color = if (s.over) WHITE else carShades.soft
        canvas.drawText(s.unit, x, middle + 21 * d, paint)
    }
}
