package org.beyondmaps.palette

import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A color as the eye takes it (OKLCH): how light it is from 0 to 1, how vivid, and its hue in degrees. Two colors as
 * light as each other look it whatever their hues, which red, green and blue cannot promise: the colors of a theme are
 * found by moving along these three. Everywhere else a color is an Int as Android takes it, `0xAARRGGBB`, and opaque.
 */
class Lch(val l: Double, val c: Double, val h: Double)

const val WHITE = 0xFFFFFFFF.toInt()
const val BLACK = 0xFF000000.toInt()

/** The dark of every theme: its text by day, its ground by night. */
const val INK = 0xFF2C2C2C.toInt()

/** A color written `0xRRGGBB`, as flags are specified, made one that can be drawn. */
fun opaque(rgb: Int): Int = rgb or BLACK

/** The same color let through, from 0 (nothing of it) to 1. */
fun faded(color: Int, alpha: Double): Int = color and 0xFFFFFF or ((alpha.coerceIn(0.0, 1.0) * 255).roundToInt() shl 24)

private fun linear(channel: Int): Double {
    val v = channel / 255.0
    return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
}

private fun encoded(v: Double): Int {
    val e = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055
    return (e.coerceIn(0.0, 1.0) * 255).roundToInt()
}

fun lch(rgb: Int): Lch {
    val r = linear(rgb shr 16 and 0xFF)
    val g = linear(rgb shr 8 and 0xFF)
    val b = linear(rgb and 0xFF)
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    val green = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
    val blue = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
    return Lch(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, hypot(green, blue), (atan2(blue, green) * 180 / PI + 360) % 360)
}

/** Red, green and blue before they are fitted to a screen: outside 0..1, no screen shows the color. */
private fun light(l: Double, c: Double, h: Double): DoubleArray {
    val green = c * cos(h * PI / 180)
    val blue = c * sin(h * PI / 180)
    val x = (l + 0.3963377774 * green + 0.2158037573 * blue).pow(3)
    val y = (l - 0.1055613458 * green - 0.0638541728 * blue).pow(3)
    val z = (l - 0.0894841775 * green - 1.2914855480 * blue).pow(3)
    return doubleArrayOf(
        4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z,
        -1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z,
        -0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z,
    )
}

private fun shown(rgb: DoubleArray) = rgb.all { it in -0.0005..1.0005 }

/** The color of this lightness and hue, as vivid as asked, or as vivid as a screen goes when that is less. */
fun rgb(l: Double, c: Double, h: Double): Int {
    val light = l.coerceIn(0.0, 1.0)
    var vivid = c
    if (!shown(light(light, vivid, h))) {
        var low = 0.0
        var high = c
        repeat(24) {
            val middle = (low + high) / 2
            if (shown(light(light, middle, h))) low = middle else high = middle
        }
        vivid = low
    }
    val (r, g, b) = light(light, vivid, h).map(::encoded)
    return opaque(r shl 16 or (g shl 8) or b)
}

private fun luminance(rgb: Int) = 0.2126 * linear(rgb shr 16 and 0xFF) + 0.7152 * linear(rgb shr 8 and 0xFF) + 0.0722 * linear(rgb and 0xFF)

/** How well one color is told from the other, from 1 to 21 (WCAG 2). Text asks for 4.5, a mark for 3. */
fun contrast(a: Int, b: Int): Double {
    val x = luminance(a)
    val y = luminance(b)
    return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
}

/** A hue turned toward another by the short way round, [by] degrees at most and never past it. */
fun lean(hue: Double, toward: Double, by: Double): Double {
    val away = (toward - hue + 540) % 360 - 180
    return (hue + away.coerceIn(-by, by) + 360) % 360
}

/** `#rrggbb`, as styles and pages write a color. */
fun hex(color: Int): String = String.format(Locale.ROOT, "#%06x", color and 0xFFFFFF)

/** The hue of a color as `hsl()` counts it, which is what some map styles are told. */
fun hslHue(rgb: Int): Double {
    val r = (rgb shr 16 and 0xFF) / 255.0
    val g = (rgb shr 8 and 0xFF) / 255.0
    val b = (rgb and 0xFF) / 255.0
    val most = maxOf(r, g, b)
    val spread = most - minOf(r, g, b)
    if (spread == 0.0) return 0.0
    val sixth = when (most) {
        r -> (g - b) / spread % 6
        g -> (b - r) / spread + 2
        else -> (r - g) / spread + 4
    }
    return (sixth * 60 + 360) % 360
}
