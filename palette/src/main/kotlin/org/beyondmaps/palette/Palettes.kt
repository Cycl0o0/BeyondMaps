package org.beyondmaps.palette

/**
 * The themes one can choose from. A plain one is two colors; a flag is two of its colors, four of its stripes for the
 * services, and the whole of it for where it is shown. To add one, write it here and name it (README.md, "Themes").
 */
object Palettes {
    private const val AMBER = 0xFFC53D

    val Blue = Palette("blue", accent = 0x2457D6, signal = AMBER)
    val Teal = Palette("teal", accent = 0x0E7C86, signal = AMBER)
    val Plum = Palette("plum", accent = 0x8E2F6F, signal = AMBER)
    val Graphite = Palette("graphite", accent = 0x5B5F66, signal = AMBER)

    val Rainbow = Palette(
        "rainbow", accent = 0x24408E, signal = 0xFFED00, stripes = listOf(0xE40303, 0xFFED00, 0x008026, 0x24408E),
        flag = listOf(0xE40303, 0xFF8C00, 0xFFED00, 0x008026, 0x24408E, 0x732982),
    )
    val Lesbian = Palette(
        "lesbian", accent = 0xA30262, signal = 0xFF9A56, stripes = listOf(0xD52D00, 0xFF9A56, 0xFFFFFF, 0xA30262),
        flag = listOf(0xD52D00, 0xFF9A56, 0xFFFFFF, 0xD362A4, 0xA30262),
    )
    val Gay = Palette(
        "gay", accent = 0x078D70, signal = 0x98E8C1, stripes = listOf(0x078D70, 0x98E8C1, 0x7BADE2, 0x3D1A78),
        flag = listOf(0x078D70, 0x98E8C1, 0xFFFFFF, 0x7BADE2, 0x3D1A78),
    )
    val Bisexual = Palette(
        "bisexual", accent = 0x0038A8, signal = 0xD60270, stripes = listOf(0xD60270, 0x9B4F96, 0x9B4F96, 0x0038A8),
        flag = listOf(0xD60270, 0xD60270, 0x9B4F96, 0x0038A8, 0x0038A8),
    )
    val Transgender = Palette(
        "transgender", accent = 0x5BCEFA, signal = 0xF5A9B8, stripes = listOf(0x5BCEFA, 0xF5A9B8, 0xFFFFFF, 0xF5A9B8),
        flag = listOf(0x5BCEFA, 0xF5A9B8, 0xFFFFFF, 0xF5A9B8, 0x5BCEFA),
    )
    val Genderqueer = Palette(
        "genderqueer", accent = 0x4A8123, signal = 0xB57EDC, stripes = listOf(0xB57EDC, 0xFFFFFF, 0xFFFFFF, 0x4A8123),
        flag = listOf(0xB57EDC, 0xFFFFFF, 0x4A8123),
    )
    val Intersex = Palette(
        "intersex", accent = 0x7902AA, signal = 0xFFD800, stripes = listOf(0xFFD800, 0x7902AA, 0x7902AA, 0xFFD800),
        flag = listOf(0xFFD800), ring = 0x7902AA,
    )
    val Asexual = Palette(
        "asexual", accent = 0x800080, signal = 0xA3A3A3, stripes = listOf(0x000000, 0xA3A3A3, 0xFFFFFF, 0x800080),
        flag = listOf(0x000000, 0xA3A3A3, 0xFFFFFF, 0x800080),
    )
    val Aromantic = Palette(
        "aromantic", accent = 0x3DA542, signal = 0xA7D379, stripes = listOf(0x3DA542, 0xA7D379, 0xFFFFFF, 0x000000),
        flag = listOf(0x3DA542, 0xA7D379, 0xFFFFFF, 0xA9A9A9, 0x000000),
    )
    val Agender = Palette(
        "agender", accent = 0xB8F483, signal = 0xBCC4C7, stripes = listOf(0x000000, 0xBCC4C7, 0xFFFFFF, 0xB8F483),
        flag = listOf(0x000000, 0xBCC4C7, 0xFFFFFF, 0xB8F483, 0xFFFFFF, 0xBCC4C7, 0x000000),
    )
    val Pansexual = Palette(
        "pansexual", accent = 0xFF218C, signal = 0xFFD800, stripes = listOf(0xFF218C, 0xFFD800, 0xFFD800, 0x21B1FF),
        flag = listOf(0xFF218C, 0xFFD800, 0x21B1FF),
    )
    val NonBinary = Palette(
        "nonbinary", accent = 0x9C59D1, signal = 0xFCF434, stripes = listOf(0xFCF434, 0xFFFFFF, 0x9C59D1, 0x2C2C2C),
        flag = listOf(0xFCF434, 0xFFFFFF, 0x9C59D1, 0x2C2C2C),
    )
    val Genderfluid = Palette(
        "genderfluid", accent = 0xC011D7, signal = 0xFF76A4, stripes = listOf(0xFF76A4, 0xFFFFFF, 0xC011D7, 0x2F3CBE),
        flag = listOf(0xFF76A4, 0xFFFFFF, 0xC011D7, 0x000000, 0x2F3CBE),
    )

    /** The plain ones first, then the flags in the order of the letters they are known by. */
    val all: List<Palette> = listOf(Blue, Teal, Plum, Graphite, Rainbow, Lesbian, Gay, Bisexual, Transgender, Genderqueer, Intersex, Asexual, Aromantic, Agender, Pansexual, NonBinary, Genderfluid)

    val default: Palette = Blue

    /** The theme of this name, or the first one when the name is unknown: a theme may be taken away between two versions. */
    fun of(id: String?): Palette = all.firstOrNull { it.id == id } ?: default
}
