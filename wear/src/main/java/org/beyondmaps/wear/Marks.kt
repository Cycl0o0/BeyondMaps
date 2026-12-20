package org.beyondmaps.wear

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.WHITE
import java.io.ByteArrayOutputStream

/** What the watch draws on its map and in its tile, in the phone's shapes (Markers). */
object Marks {
    /** The puck asks for a shadow; ours is in its own drawing. */
    val nothing: Bitmap by lazy { createBitmap(1, 1) }

    /** Where the watch is: a dot of [tone] in a white ring. */
    fun puck(density: Float, tone: Int): Bitmap = createBitmap((24 * density).toInt(), (24 * density).toInt()).also { b ->
        val canvas = Canvas(b)
        val c = b.width / 2f
        canvas.drawCircle(c, c, 10.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000; maskFilter = BlurMaskFilter(1.5f * density, BlurMaskFilter.Blur.NORMAL) })
        canvas.drawCircle(c, c, 9.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE })
        canvas.drawCircle(c, c, 6.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone })
        b.density = (density * 160).toInt()
    }

    /** On the way: an arrow of [tone] on a white disc, turned with the way. */
    fun arrow(density: Float, tone: Int): Bitmap = createBitmap((48 * density).toInt(), (48 * density).toInt()).also { b ->
        val canvas = Canvas(b)
        val c = b.width / 2f
        val d = density
        canvas.drawCircle(c, c + d, 20 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000; maskFilter = BlurMaskFilter(2.5f * d, BlurMaskFilter.Blur.NORMAL) })
        canvas.drawCircle(c, c, 19.5f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE })
        val arrow = Path().apply {
            moveTo(c, c - 14 * d)
            lineTo(c + 10.5f * d, c + 10.5f * d)
            quadTo(c, c + 4 * d, c - 10.5f * d, c + 10.5f * d)
            close()
        }
        canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone; style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2.5f * d; strokeJoin = Paint.Join.ROUND })
        b.density = (density * 160).toInt()
    }

    /** A line as on the boards of the app: its name on its own color. */
    fun badge(name: String, ground: Int, ink: Int, density: Float): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13 * density
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = ink
        }
        val h = 22 * density
        val w = maxOf(h, paint.measureText(name) + 12 * density)
        val b = createBitmap(w.toInt(), h.toInt())
        Canvas(b).apply {
            drawRoundRect(RectF(0f, 0f, w, h), 6 * density, 6 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ground })
            drawText(name, (w - paint.measureText(name)) / 2, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
        }
        return b
    }

    /** Dark or white, whichever reads on [ground]. */
    fun ink(ground: Int): Int {
        val r = (ground shr 16 and 0xff) / 255.0
        val g = (ground shr 8 and 0xff) / 255.0
        val b = (ground and 0xff) / 255.0
        return if (0.2126 * r + 0.7152 * g + 0.0722 * b > 0.6) INK else WHITE
    }

    fun png(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}
