package org.beyondmaps.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.beyondmaps.core.LineSign
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.Palette
import org.beyondmaps.palette.WHITE
import org.beyondmaps.palette.contrast
import org.beyondmaps.ui.theme.Ink
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.Type
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * What the pages of the year are drawn with. A page is drawn whole in one canvas, in units: 1080 of them across an
 * upright phone, whatever its screen. So every mark of it can move at each frame with nothing laid out again, and the
 * page that is looked at is also the picture that is sent, 1080 by 1920.
 */

/** A ground of the theme and what is drawn on it: the words, those said lower, the marks, and the one mark that stands out. */
internal class Ground(val color: Color, val ink: Color, val soft: Color, val mark: Color, val best: Color) {
    /** Its words are dark: so are the clock and the icons of the system over it. */
    val bright: Boolean get() = ink == Ink

    /** What is only hinted at: a ring, a track, a day nothing was recorded on. */
    val faint: Color get() = ink.copy(alpha = if (bright) 0.2f else 0.34f)
}

/** The four grounds a year is told on, in their order: the signal of the theme, white, its accent, and the dark. */
internal class Grounds(palette: Palette) {
    private val day = palette.day
    private val night = palette.night

    /**
     * The mark that stands out on a ground among the others: one that is seen there, and as unlike them as can be.
     * On a ground too pale for any of them, the one that is least lost.
     */
    private fun best(ground: Int, mark: Int): Color {
        val apart = listOf(day.mark, night.mark, day.action, day.go, INK, WHITE).filter { contrast(it, mark) >= 1.5 }
        val seen = apart.filter { contrast(it, ground) >= 3 }
        return Color(seen.maxByOrNull { contrast(it, mark) } ?: apart.maxBy { minOf(contrast(it, ground), contrast(it, mark)) })
    }

    private fun ground(color: Int, ink: Int, soft: Int, mark: Int) = Ground(Color(color), Color(ink), Color(soft), Color(mark), best(color, mark))

    val all: List<Ground> = listOf(
        ground(day.go, day.onGo, day.onGo, day.onGo),
        ground(WHITE, INK, day.soft, day.mark),
        ground(day.action, day.onAction, day.onAction, day.onAction),
        ground(INK, WHITE, night.soft, night.go),
    )

    /** The grounds come round again when there are more pages than them. */
    operator fun get(i: Int): Ground = all[i % all.size]
}

/** The ways text is set on a page, each at the size it is asked for. */
internal enum class Face(val style: TextStyle) {
    /** The figure of a page; a word in its place is set less tightly. */
    Giant(Type.giant), Word(Type.giant.copy(letterSpacing = Type.tale.letterSpacing * 2.5f)),
    Number(Type.number), Title(Type.title), Tale(Type.tale), Heading(Type.heading),
    Quiet(Type.heading.copy(fontWeight = FontWeight.SemiBold)), Strong(Type.strong.copy(fontFeatureSettings = "tnum")), Small(Type.label),
}

/** Text as it was laid out, and icons as outlines: a page is drawn sixty times a second or more, and asks for the same ones. */
internal class Sheet(private val measurer: TextMeasurer) {
    private data class Key(val text: String, val face: Face, val size: Int, val width: Int, val lines: Int)

    private val laid = HashMap<Key, TextLayoutResult>()
    private val outlines = HashMap<ImageVector, Path>()

    /** [size] in units; wider than [width], a line ends in an ellipsis, or goes on to the next one when it may have [lines]. */
    fun lay(text: String, face: Face, size: Float, width: Float = Float.POSITIVE_INFINITY, lines: Int = 1): TextLayoutResult =
        laid.getOrPut(Key(text, face, (size * 16).roundToInt(), if (width.isFinite()) width.roundToInt() else -1, lines)) {
            val s = face.style
            measurer.measure(
                AnnotatedString(text), s.copy(fontSize = size.sp, lineHeight = (size * s.lineHeight.value / s.fontSize.value).sp), TextOverflow.Ellipsis, softWrap = lines > 1, maxLines = lines,
                constraints = if (width.isFinite()) Constraints(maxWidth = width.roundToInt().coerceAtLeast(1)) else Constraints(), density = Density(1f),
            )
        }

    fun outline(image: ImageVector): Path = outlines.getOrPut(image) {
        Path().also { all -> for (node in image.root) if (node is VectorPath) all.addPath(PathParser().addPathNodes(node.pathData).toPath()) }
    }
}

/** Draws a page at [t] seconds since it came. [picture]: it is the one that is sent, with no place in it. [large]: how much larger the person reads. */
internal class Pen(val d: DrawScope, val sheet: Sheet, val grounds: Grounds, val ground: Ground, private val t: Float, val picture: Boolean = false, val large: Float = 1f) {
    /** Nothing moves: the animations of the phone are off, or it is a picture. */
    val still: Boolean get() = t >= DONE

    /**
     * When all that was asked of the pen is there, in seconds: from then on the page is the same at every time, and
     * needs not be drawn again. What moves on a page asks the pen for its pace, and so says until when it does.
     */
    var until = 0f
        private set

    /** The time itself, for what never comes to rest: the page is then never still. */
    val now: Float get() = t.also { until = Float.POSITIVE_INFINITY }

    /** From 0 to 1 over [during] seconds from [from] on, fast then slow. */
    fun ease(from: Float, during: Float): Float = Out.transform(line(from, during))

    /** The same, at an even pace. */
    fun line(from: Float, during: Float): Float {
        until = max(until, from + during)
        return ((t - from) / during).coerceIn(0f, 1f)
    }

    fun wide(text: String, face: Face, size: Float): Float = sheet.lay(text, face, size).size.width.toFloat()

    /** The size at which [text] holds in [width], [size] at most. */
    fun fit(text: String, face: Face, size: Float, width: Float): Float = wide(text, face, size).let { if (it > width) size * width / it else size }

    /** A line of text from [x], or ending or centered there, its baseline at [base]. Returns its width. */
    fun text(s: String, face: Face, size: Float, color: Color, x: Float, base: Float, width: Float = Float.POSITIVE_INFINITY, at: Int = START, alpha: Float = 1f): Float {
        val l = sheet.lay(s, face, size, width)
        val left = when (at) {
            END -> x - l.size.width
            MIDDLE -> x - l.size.width / 2f
            else -> x
        }
        if (alpha > 0f) d.drawText(l, color, Offset(left, base - l.firstBaseline), alpha = alpha.coerceAtMost(1f))
        return l.size.width.toFloat()
    }

    /** Lines that rise one after the other from behind their own foot, from [from] seconds on. */
    fun rise(l: TextLayoutResult, x: Float, top: Float, color: Color, from: Float, apart: Float = 0.09f) {
        until = max(until, from + (l.lineCount - 1) * apart + RISE)
        if (t >= from + (l.lineCount - 1) * apart + RISE) return d.drawText(l, color, Offset(x, top))
        for (i in 0 until l.lineCount) {
            val e = ease(from + i * apart, RISE)
            if (e <= 0f) continue
            val high = l.getLineBottom(i) - l.getLineTop(i)
            d.clipRect(x - 12f, top + l.getLineTop(i), x + l.size.width + 12f, top + l.getLineBottom(i)) {
                translate(top = (1f - e) * high) { drawText(l, color, Offset(x, top), alpha = (e * 2.5f).coerceAtMost(1f)) }
            }
        }
    }

    /**
     * The figure of a page, from [from] seconds on: its digits roll into place, the first of them first, and its letters
     * rise. Once there, it is the text as it is set.
     */
    fun figure(s: String, face: Face, size: Float, color: Color, x: Float, base: Float, from: Float) {
        val l = sheet.lay(s, face, size)
        val top = base - l.firstBaseline
        val since = t - from
        until = max(until, from + landed(s))
        if (since >= landed(s)) return d.drawText(l, color, Offset(x, top))
        if (since <= 0f) return
        // Farther apart than they are high: the one that comes is not seen before it does.
        val pitch = size * 1.15f
        for (i in s.indices) {
            val c = s[i]
            if (c.isWhitespace()) continue
            val began = since - i * STEP
            if (began <= 0f) continue
            val e = Out.transform((began / if (c.isDigit()) ROLL else RISE).coerceAtMost(1f))
            val box = l.getBoundingBox(i)
            d.clipRect(x + box.left - 3f, base - size * 0.9f, x + box.right + 3f, base + size * 0.26f) {
                if (!c.isDigit()) return@clipRect translate(top = (1f - e) * pitch) { drawText(l, color, Offset(x, top)) }
                // It passes more digits the later it lands.
                val at = (c - '0') - (6 + 2 * i).coerceAtMost(16) * (1f - e)
                val under = floor(at)
                val part = at - under
                for (next in 0..1) {
                    if (next == 1 && part < 0.002f) break
                    val digit = sheet.lay((((under.toInt() + next) % 10 + 10) % 10).toString(), face, size)
                    drawText(digit, color, Offset(x + box.center.x - digit.size.width / 2f, top + (next - part) * pitch), alpha = (began / 0.12f).coerceAtMost(1f))
                }
            }
        }
    }

    /** An icon of the app, [size] units across, its corner at [x], [y]. */
    fun icon(image: ImageVector, x: Float, y: Float, size: Float, color: Color, alpha: Float = 1f) {
        if (alpha <= 0f) return
        d.withTransform({
            translate(x, y)
            scale(size / image.viewportWidth, size / image.viewportHeight, Offset.Zero)
        }) { drawPath(sheet.outline(image), color, alpha.coerceAtMost(1f)) }
    }

    /** How wide the badge of a line is, [high] units high. */
    fun badge(line: LineSign, high: Float): Float = max(high * 1.45f, wide(line.name, Face.Title, high * 0.58f) + high * 0.6f)

    /** A line's badge in the colors of its network, the text color kept when it can be read; an edge when it is the ground's own. */
    fun badge(line: LineSign, x: Float, mid: Float, high: Float, wide: Float, alpha: Float = 1f) {
        if (alpha <= 0f) return
        val color = line.color?.let(::Color) ?: ground.ink
        val ink = line.ink?.let(::Color)?.takeIf { contrast(it, color) >= 2.5f } ?: if (color.luminance() > 0.45f) Ink else Paper
        val corner = CornerRadius(high * 0.24f)
        d.drawRoundRect(color, Offset(x, mid - high / 2), Size(wide, high), corner, alpha = alpha.coerceAtMost(1f))
        if (contrast(color, ground.color) < 1.3f) d.drawRoundRect(ground.ink, Offset(x + 2f, mid - high / 2 + 2f), Size(wide - 4f, high - 4f), corner, Stroke(4f), alpha.coerceAtMost(1f))
        text(line.name, Face.Title, high * 0.58f, ink, x + wide / 2, mid + high * 0.2f, wide - high * 0.3f, MIDDLE, alpha)
    }

    companion object {
        /** When a figure that began at 0 has landed, in seconds. */
        fun landed(s: String): Float = (s.length - 1) * STEP + if (s.any { it.isDigit() }) ROLL else RISE

        const val START = 0
        const val MIDDLE = 1
        const val END = 2

        /** Seconds between two characters of a figure, for a digit to roll into place, and for a line or a letter to rise. */
        const val STEP = 0.06f
        const val ROLL = 1f
        const val RISE = 0.7f
    }
}

/** Fast, then slow, and never past its end: the pace of the year. */
internal val Out = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** The time of a page on which everything is there. */
internal const val DONE = 1e6f

/** The edge of a page, in units; and how wide what is on it is at most, on a page wider than a phone's. */
internal const val EDGE = 72f
internal const val COLUMN = 1240f

/** Draws on a page of another size than the one it is drawn on. */
internal fun DrawScope.part(page: Size, draw: DrawScope.() -> Unit) {
    val before = drawContext.size
    drawContext.size = page
    draw()
    drawContext.size = before
}

/** The rect within [this] that keeps [by] units from each of its sides. */
internal fun Rect.inside(by: Float): Rect = Rect(left + by, top + by, right - by, bottom - by)
