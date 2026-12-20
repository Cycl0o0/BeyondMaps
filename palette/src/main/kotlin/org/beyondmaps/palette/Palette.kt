package org.beyondmaps.palette

import kotlin.math.roundToInt

/**
 * A theme, from the little it is given: the color of what can be tapped, the color of what to do now, and a stripe for
 * each of the four map services. All the other colors are worked out from these ([Shades]), so that whatever they are,
 * text can be read on its ground and a mark is seen on the map.
 *
 * Colors are given as flags specify them, `0xRRGGBB`.
 */
class Palette(
    val id: String,
    accent: Int,
    signal: Int,
    stripes: List<Int>? = null,
    flag: List<Int> = emptyList(),
    ring: Int? = null,
) {
    /** What can be tapped, and what the app draws on the map: the way, the position. */
    val accent: Int = opaque(accent)

    /** What to do now: the button that starts a trip, the next turn. It is read on the ground of the night. */
    val signal: Int = opaque(signal)

    /** One for each service, in their order. A plain theme takes its own four colors. */
    val stripes: List<Int> = stripes?.map(::opaque) ?: listOf(this.signal, WHITE, this.accent, INK)

    /** The flag as it is flown, from the top; a plain theme has none. */
    val flag: List<Int> = flag.map(::opaque)

    /** The ring on the field of a flag that has one. */
    val ring: Int? = ring?.let(::opaque)

    val plain: Boolean get() = flag.isEmpty()
    val day: Shades by lazy { Shades(this, dark = false) }
    val night: Shades by lazy { Shades(this, dark = true) }

    fun shades(dark: Boolean): Shades = if (dark) night else day

    init {
        require(this.stripes.size == 4) { "$id: a stripe for each of the four services" }
    }
}

/** The colors of a theme at work, by day or by night. */
class Shades internal constructor(val palette: Palette, val dark: Boolean) {
    private val seed = palette.accent
    private val accent = lch(seed)
    private val signal = lch(palette.signal)

    // The tones below were set by eye on a violet of chroma 0.18. A duller accent gets duller tones, and a gray one
    // lends its grays no hue at all.
    private val vivid = accent.c / 0.183
    private val tinted = (accent.c / 0.12).coerceAtMost(1.0)

    // Waters stay blue and come a little toward the accent; the land leans toward its waters, the roads toward amber.
    private val waters = if (accent.c < 0.03) WATER else lean(WATER, accent.h, 27.0)
    private val lands = lean(accent.h, waters, 12.0)
    private val roads = lean(signal.h, AMBER, 12.0)

    private fun gray(l: Double, c: Double, hue: Double = accent.h) = rgb(l, c * tinted, hue)
    private fun tone(l: Double, c: Double) = rgb(l, c * vivid, accent.h)
    private fun road(l: Double, c: Double) = rgb(l, minOf(c, signal.c), roads)

    /** The first color that is told from [ground] by [least], starting at lightness [from] and going by [step]. */
    private fun told(from: Double, step: Double, ground: Int, least: Double, color: (Double) -> Int): Int {
        var l = from
        var found = color(l)
        while (contrast(found, ground) < least && l > 0.02 && l < 0.98) {
            l += step
            found = color(l)
        }
        return found
    }

    /** The card over the map. */
    val card: Int = if (dark) INK else WHITE
    val text: Int = if (dark) WHITE else INK

    /** The ground of fields, quiet buttons and groups inside the card. */
    val fill: Int = if (dark) gray(0.361, 0.011) else gray(0.953, 0.009)
    val line: Int = if (dark) gray(0.410, 0.011) else gray(0.914, 0.014)
    val soft: Int = if (dark) told(0.798, STEP, fill, 4.5) { gray(it, 0.019) } else told(0.492, -STEP, fill, 4.5) { gray(it, 0.022) }

    /** The accent as text and icons: what can be tapped. */
    val tint: Int = if (dark) told(0.778, STEP, fill, 4.5) { tone(it, 0.119) } else dayTint()

    /** The accent as a ground, the same by day and by night. A pale accent stays as it is, under dark text. */
    val action: Int = if (accent.l >= PALE) seed else told(minOf(accent.l, 0.540), -STEP, WHITE, 4.5) { tone(it, 0.186) }
    val onAction: Int = if (accent.l >= PALE) INK else WHITE

    /** The accent as a mark: bars, curves, dots, the way on the map. */
    val mark: Int = when {
        !dark -> dayMark()
        accent.l >= 0.689 -> seed
        else -> told(0.689, STEP, INK, 3.0) { tone(it, 0.167) }
    }

    /** The dark as a ground on the card, which is dark itself at night. */
    val black: Int = if (dark) gray(0.440, 0.017) else INK

    /** The signal as a ground, lifted when it has to be to stand out on the night: it is never text on white. */
    val go: Int = if (contrast(palette.signal, INK) >= 4.5) palette.signal else told(signal.l, STEP, INK, 4.5) { rgb(it, signal.c, signal.h) }
    val onGo: Int = INK

    /** What is drawn on [black]: the signal where it stands out there, white where it would not. */
    val onBlack: Int = if (contrast(go, black) >= 3) go else WHITE

    /** The other color of the theme: rides and walks beside places, and a line whose network gives it none. */
    val other: Int = if (dark) go else INK

    /** What is written on [other]: the name of such a line. */
    val onOther: Int = if (dark) onGo else WHITE

    /** Open, closed, running late: the same in every theme, which is how they are known. */
    val open: Int = opaque(if (dark) 0x7BDB95 else 0x1B7A3A)
    val closed: Int = opaque(if (dark) 0xFF9389 else 0xB3261E)
    val late: Int = opaque(if (dark) 0xFFC163 else 0x8F5200)

    /** The stripes of the services. One as dark as the night's card would not be seen on it. */
    val stripes: List<Int> = palette.stripes.map { if (dark && contrast(it, INK) < 1.1) BLACK else it }

    /** Under what lies on the map at night, and on a watch, whose screen lights each pixel. */
    val deep: Int = gray(0.203, 0.008)

    /** What is there but cannot be had now: an empty station, a line without a color, a day with nothing in it. */
    val absent: Int = gray(0.625, 0.028)

    val map: MapShades = MapShades()

    private fun dayTint() = told(0.490, -STEP, gray(0.953, 0.009), 4.5) { tone(it, 0.191) }

    /** Seen on the land of the map, which is a little darker than the card. */
    private fun dayMark(): Int {
        val land = gray(0.973, 0.006, lands)
        return if (contrast(seed, land) >= 3) seed else told(accent.l, -STEP, land, 3.0) { tone(it, 0.183) }
    }

    /** What the map is drawn in: Mapbox Standard is told its grounds, and the app's own layers take the rest. */
    inner class MapShades internal constructor() {
        val land: Int = if (dark) gray(0.395, 0.034, lands) else gray(0.973, 0.006, lands)
        val water: Int = if (dark) rgb(0.537, 0.201, waters) else rgb(0.840, 0.057, waters)
        val roads: Int = if (dark) gray(0.637, 0.029, lands) else WHITE
        val motorways: Int = if (dark) road(0.769, 0.115) else road(0.887, 0.121)
        val trunks: Int = if (dark) road(0.721, 0.085) else road(0.925, 0.084)

        /** The grounds and the light of the night; by day Standard keeps its own. */
        val night: Night? = if (dark) Night() else null

        /** A place and a building that were chosen, on the map itself: the same by day and by night. */
        val chosen: Int = dayTint()
        val chosenBuilding: Int = dayMark()

        /** The position, on its white disc. */
        val puck: Int = dayMark()

        /** The way, and the other ways that could be taken. By day its edge is darker than it by as much, however dark the way is. */
        val route: Int = mark
        val routeEdge: Int = if (dark) tone(0.351, 0.130) else tone((lch(mark).l - 0.148).coerceAtLeast(0.2), 0.175)
        val otherRoute: Int = if (dark) gray(0.563, 0.049) else gray(0.799, 0.057)
        val otherEdge: Int = if (dark) gray(0.332, 0.030) else gray(0.662, 0.061)

        /** How far one gets: the bands from the nearest, and their outline. */
        val reach: List<Int> = if (dark) listOf(tone(0.925, 0.048), tone(0.644, 0.176), tone(0.417, 0.151)) else listOf(tone(0.400, 0.148), tone(0.594, 0.183), tone(0.839, 0.078))
        val reachEdge: Int = if (dark) tone(0.872, 0.075) else tone(0.400, 0.148)

        /** The plan inside a building: its floor, its corridors, its rooms, their edges, its walls. */
        val inside: List<Int> = if (dark) {
            listOf(gray(0.360, 0.031, lands), gray(0.406, 0.032, lands), gray(0.447, 0.044, lands), gray(0.561, 0.043, lands), gray(0.678, 0.039, lands))
        } else {
            listOf(gray(0.953, 0.009), gray(0.986, 0.003), gray(0.915, 0.017), gray(0.821, 0.028), gray(0.631, 0.029))
        }
        val insideText: Int = if (dark) gray(0.917, 0.014) else gray(0.401, 0.023)

        /** Names the app writes on the map, their quieter kind, and what is drawn around them to keep them read. */
        val label: Int = text
        val quiet: Int = soft
        val halo: Int = if (dark) deep else WHITE

        /** The part of a way that is not known, a road that is closed, a railway without a color. */
        val gap: Int = if (dark) gray(0.780, 0.021) else soft
        val closed: Int = if (dark) gray(0.866, 0.025) else gray(0.399, 0.026)
        val network: Int = if (dark) gray(0.637, 0.040) else absent
    }

    inner class Night internal constructor() {
        val greenspace: Int = opaque(0x476352)
        val commercial: Int = gray(0.433, 0.029)
        val education: Int = opaque(0x5C5350)
        val medical: Int = opaque(0x644D58)
        val industrial: Int = gray(0.415, 0.028, lands)
        val buildings: Int = gray(0.564, 0.039, lands)

        /** Drawn flat, Standard takes 40 degrees of hue, 43 points of saturation and 35 of lightness from its buildings at night: this is what gives the land's color back. */
        val flat: String = "hsl(${(hslHue(gray(0.395, 0.034, lands)) + 44).roundToInt() % 360}, ${(43 + 8 * tinted).roundToInt()}%, 87%)"

        /** The light and the far haze. Those of Standard are navy blue and turn any ground to it: waters and land would look the same. */
        val ambient: Int = gray(0.706, 0.016)
        val sun: Int = gray(0.498, 0.020)
        val fog: Int = gray(0.235, 0.021, lands)
        val haze: Int = gray(0.276, 0.037, lands)
        val space: Int = gray(0.160, 0.013, lands)
    }

    private companion object {
        const val STEP = 0.005
        const val PALE = 0.75
        const val WATER = 255.0
        const val AMBER = 85.0
    }
}
