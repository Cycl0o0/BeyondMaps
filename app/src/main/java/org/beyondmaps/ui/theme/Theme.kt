package org.beyondmaps.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.beyondmaps.R
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.Palette
import org.beyondmaps.palette.Palettes
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import java.util.concurrent.ConcurrentHashMap

/** The dark and the white of every theme: its text and its card, one way round by day and the other by night. */
val Ink = Color(INK)
val Paper = Color(WHITE)

/** The red ring of a speed limit and the red of going over it, which are no theme's to change. */
val SignRed = Color(0xFFD8232A)
val OverRed = Color(0xFFB3261E)

/** The colors of a theme at work, by day or by night. They are worked out in :palette, which says how each is found. */
@Immutable
class Tints private constructor(val shades: Shades) {
    val dark: Boolean = shades.dark

    /** The card over the map. */
    val card = Color(shades.card)

    /** The ground of fields, quiet buttons and groups inside the card. */
    val fill = Color(shades.fill)
    val line = Color(shades.line)
    val text = Color(shades.text)
    val soft = Color(shades.soft)

    /** The accent as text and icons: what can be tapped. */
    val tint = Color(shades.tint)

    /** The accent as a ground, and what is written on it. */
    val action = Color(shades.action)
    val onAction = Color(shades.onAction)
    val open = Color(shades.open)
    val closed = Color(shades.closed)
    val late = Color(shades.late)

    /** The accent as a mark: bars, curves, dots. */
    val mark = Color(shades.mark)

    /** The dark as a ground on the card, which is dark itself at night, and what is drawn on it. */
    val black = Color(shades.black)
    val onBlack = Color(shades.onBlack)

    /** The signal as a ground, and what is written on it. It is a mark on the dark too, never text on white. */
    val go = Color(shades.go)
    val onGo = Color(shades.onGo)

    /** The other color of the theme: rides and walks beside places, and a line whose network gives it none. */
    val other = Color(shades.other)
    val onOther = Color(shades.onOther)

    /** What is there but cannot be had now, or was not recorded. */
    val absent = Color(shades.absent)

    /** One for each map service, in their order. */
    val stripes: List<Color> = shades.stripes.map(::Color)

    companion object {
        private val made = ConcurrentHashMap<Shades, Tints>()

        fun of(shades: Shades): Tints = made.getOrPut(shades) { Tints(shades) }
    }
}

val LocalTints = staticCompositionLocalOf { Tints.of(Palettes.default.day) }

val tints: Tints
    @Composable get() = LocalTints.current

/** The theme's colors of the night, whatever the hour: guidance is drawn on the dark by day too. */
val nightTints: Tints
    @Composable get() = Tints.of(LocalTints.current.shades.palette.night)

/** Bricolage Grotesque, with its optical size set for where it is used: open in small text, tight in large numbers. */
@OptIn(ExperimentalTextApi::class)
private fun bricolage(opticalSize: Float) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(
            R.font.bricolage_grotesque,
            weight = weight,
            variationSettings = FontVariation.Settings(
                FontVariation.Setting("wght", weight.weight.toFloat()),
                FontVariation.Setting("opsz", opticalSize),
                FontVariation.Setting("wdth", 100f),
            ),
        )
    },
)

private val Text = bricolage(14f)
private val Title = bricolage(24f)
private val Display = bricolage(48f)
private val Poster = bricolage(96f)

private val Centered = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun style(family: FontFamily, size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0, tabular: Boolean = false) = TextStyle(
    fontFamily = family,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = spacing.em,
    lineHeightStyle = Centered,
    fontFeatureSettings = if (tabular) "tnum" else null,
)

/** The sizes of text in the app. */
object Type {
    /** The figure of a page of the year, set to its width. */
    val giant = style(Poster, 156, 156, FontWeight.Bold, -0.04, tabular = true)

    /** What such a figure is, in a sentence. */
    val tale = style(Title, 26, 32, FontWeight.SemiBold, -0.01)

    /** The distance to the next maneuver. */
    val huge = style(Display, 50, 50, FontWeight.Bold, -0.03, tabular = true)

    /** The time of a route, the time of arrival. */
    val number = style(Display, 32, 36, FontWeight.Bold, -0.02, tabular = true)

    /** The name of a place, the title of a panel. */
    val title = style(Title, 27, 31, FontWeight.Bold, -0.015)
    val heading = style(Title, 20, 25, FontWeight.Bold, -0.01)

    /** Minutes in a list. */
    val minutes = style(Title, 23, 27, FontWeight.Bold, -0.01, tabular = true)
    val row = style(Text, 17, 22, FontWeight.Medium)
    val strong = style(Text, 17, 22, FontWeight.Bold)
    val body = style(Text, 16, 23, FontWeight.Normal)
    val small = style(Text, 14, 19, FontWeight.Normal)
    val label = style(Text, 14, 18, FontWeight.SemiBold)
    val figures = style(Text, 15, 20, FontWeight.Medium, tabular = true)
}

private val Material = Typography(
    displayLarge = Type.huge, displayMedium = Type.number, displaySmall = Type.number,
    headlineLarge = Type.title, headlineMedium = Type.title, headlineSmall = Type.heading,
    titleLarge = Type.heading, titleMedium = Type.strong, titleSmall = Type.label,
    bodyLarge = Type.body, bodyMedium = Type.body, bodySmall = Type.small,
    labelLarge = Type.label, labelMedium = Type.label, labelSmall = Type.small,
)

object Corners {
    val card = RoundedCornerShape(32.dp)
    val group = RoundedCornerShape(22.dp)
    val button = RoundedCornerShape(18.dp)
    val badge = RoundedCornerShape(8.dp)
    val pill = RoundedCornerShape(percent = 50)
}

@Composable
fun BeyondTheme(palette: Palette, dark: Boolean, content: @Composable () -> Unit) = Dressed(Tints.of(palette.shades(dark)), content)

/** Material's components, dressed in [tints]. */
@Composable
fun Dressed(tints: Tints, content: @Composable () -> Unit) {
    val base = if (tints.dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = tints.action, onPrimary = tints.onAction, primaryContainer = tints.fill, onPrimaryContainer = tints.text,
        secondary = tints.tint, onSecondary = tints.card, secondaryContainer = tints.fill, onSecondaryContainer = tints.text,
        tertiary = tints.go, onTertiary = tints.onGo, tertiaryContainer = tints.go, onTertiaryContainer = tints.onGo,
        background = tints.card, onBackground = tints.text, surface = tints.card, onSurface = tints.text,
        surfaceVariant = tints.fill, onSurfaceVariant = tints.soft, surfaceTint = tints.card,
        surfaceContainerLowest = tints.card, surfaceContainerLow = tints.card, surfaceContainer = tints.card,
        surfaceContainerHigh = tints.card, surfaceContainerHighest = tints.fill,
        outline = tints.soft, outlineVariant = tints.line, error = tints.closed, onError = tints.card,
        inverseSurface = Ink, inverseOnSurface = Paper, inversePrimary = tints.go,
    )
    MaterialTheme(colorScheme = scheme, typography = Material, shapes = Shapes(small = Corners.badge, medium = Corners.button, large = Corners.group, extraLarge = Corners.card)) {
        CompositionLocalProvider(
            LocalTints provides tints,
            LocalContentColor provides tints.text,
            LocalTextStyle provides Type.body,
            LocalTextSelectionColors provides TextSelectionColors(handleColor = tints.tint, backgroundColor = tints.tint.copy(alpha = 0.3f)),
            content = content,
        )
    }
}
