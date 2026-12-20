package org.beyondmaps.palette

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class PaletteTest {
    private fun near(expected: Double, found: Double, by: Double) = assertTrue("$found is not $expected", abs(expected - found) <= by)

    @Test
    fun aColorIsReadAsTheEyeTakesIt() {
        val red = lch(0xFF0000)
        near(0.628, red.l, 0.001)
        near(0.2577, red.c, 0.001)
        near(29.23, red.h, 0.05)
        near(1.0, lch(WHITE).l, 0.0001)
        near(0.0, lch(WHITE).c, 0.0001)
    }

    @Test
    fun aColorComesBackAsItWent() {
        for (color in listOf(BLACK, WHITE, INK, 0xFF0000, 0x00FF00, 0x0000FF, 0xFCF434, 0x9C59D1, 0x5BCEFA, 0x24408E, 0x123456)) {
            val seen = lch(color)
            assertEquals(hex(color), hex(rgb(seen.l, seen.c, seen.h)))
        }
    }

    @Test
    fun aColorNoScreenShowsIsMadeLessVivid() {
        // As light as a pale yellow and as vivid as a pure blue: no such color.
        val found = lch(rgb(0.95, 0.3, 264.0))
        near(0.95, found.l, 0.005)
        assertTrue(found.c < 0.05)
        near(264.0, found.h, 2.0)
    }

    @Test
    fun contrastIsCountedAsTheWebDoes() {
        near(21.0, contrast(BLACK, WHITE), 0.0001)
        near(1.0, contrast(INK, INK), 0.0001)
        near(13.97, contrast(INK, WHITE), 0.01)
        assertEquals(contrast(INK, WHITE), contrast(WHITE, INK), 0.0)
    }

    @Test
    fun aHueLeansTheShortWayRound() {
        near(20.0, lean(10.0, 60.0, 10.0), 0.0001)
        near(350.0, lean(0.0, 300.0, 10.0), 0.0001)
        near(5.0, lean(355.0, 20.0, 10.0), 0.0001)
        // Never past what it leans toward.
        near(60.0, lean(55.0, 60.0, 10.0), 0.0001)
    }

    @Test
    fun theHueOfHslIsFound() {
        near(0.0, hslHue(0xFF0000), 0.0001)
        near(120.0, hslHue(0x00FF00), 0.0001)
        near(252.0, hslHue(0x474357), 0.0001)
        near(0.0, hslHue(0x808080), 0.0001)
    }

    @Test
    fun everyThemeHasItsOwnName() {
        assertEquals(Palettes.all.size, Palettes.all.map { it.id }.toSet().size)
        for (p in Palettes.all) assertTrue(p.id, Regex("[a-z]+").matches(p.id))
        assertTrue(Palettes.default in Palettes.all)
        assertTrue("the first theme anyone sees is a plain one", Palettes.default.plain)
        assertEquals(Palettes.default, Palettes.of(null))
        assertEquals(Palettes.default, Palettes.of("gone"))
        assertEquals(Palettes.NonBinary, Palettes.of("nonbinary"))
    }

    @Test
    fun whateverTheThemeTextIsRead() {
        for (p in Palettes.all) for (s in listOf(p.day, p.night)) {
            val where = "${p.id}, ${if (s.dark) "night" else "day"}"
            fun read(what: String, ink: Int, ground: Int, least: Double) =
                assertTrue("$where: $what is ${hex(ink)} on ${hex(ground)}, ${"%.2f".format(contrast(ink, ground))}", contrast(ink, ground) >= least)
            read("text", s.text, s.card, 4.5)
            read("text on a field", s.text, s.fill, 4.5)
            read("quiet text", s.soft, s.card, 4.5)
            read("quiet text on a field", s.soft, s.fill, 4.5)
            read("what can be tapped", s.tint, s.card, 4.5)
            read("what can be tapped, on a field", s.tint, s.fill, 4.5)
            read("the word on a button", s.onAction, s.action, 4.5)
            read("the word on the button to go", s.onGo, s.go, 4.5)
            read("a mark", s.mark, s.card, 3.0)
            // Guidance is drawn on the dark, by day too: the next turn has to stand out on it.
            read("the next turn", s.go, INK, 4.5)
            read("the other color", s.other, s.card, 4.5)
            read("the name of a line on the other color", s.onOther, s.other, 4.5)
            for ((what, state) in listOf("open" to s.open, "closed" to s.closed, "late" to s.late)) {
                read(what, state, s.card, 4.5)
                read("$what, on a field", state, s.fill, 4.5)
            }
            read("what is drawn on the dark disc", s.onBlack, s.black, 3.0)
            read("a name on the map", s.map.label, s.map.halo, 4.5)
            read("the position on its disc", s.map.puck, WHITE, 3.0)
            read("the way on the land", s.map.route, s.map.land, 3.0)
            read("the way against its edge", s.map.route, s.map.routeEdge, 1.5)
        }
    }

    @Test
    fun everyColorCanBeDrawn() {
        for (p in Palettes.all) for (s in listOf(p.day, p.night)) {
            for (color in listOf(s.card, s.fill, s.line, s.text, s.soft, s.tint, s.action, s.mark, s.go, s.deep, s.absent, s.map.land, s.map.water, s.map.route) + s.stripes + p.flag + listOfNotNull(p.ring)) {
                assertEquals("${p.id}: ${hex(color)} lets the ground through", 0xFF, color ushr 24)
            }
        }
        assertEquals(0x80, faded(INK, 0.5) ushr 24)
        assertEquals(INK and 0xFFFFFF, faded(INK, 0.5) and 0xFFFFFF)
    }

    @Test
    fun aStripeAsDarkAsTheNightIsStillSeen() {
        for (p in Palettes.all) for (stripe in p.night.stripes) assertTrue("${p.id}: ${hex(stripe)}", stripe == BLACK || contrast(stripe, INK) >= 1.1)
        assertEquals(listOf("#fcf434", "#ffffff", "#9c59d1", "#000000"), Palettes.NonBinary.night.stripes.map(::hex))
        assertEquals(listOf("#fcf434", "#ffffff", "#9c59d1", "#2c2c2c"), Palettes.NonBinary.day.stripes.map(::hex))
    }

    @Test
    fun aPlainThemeTakesItsOwnFourColors() {
        assertEquals(listOf("#ffc53d", "#ffffff", "#2457d6", "#2c2c2c"), Palettes.Blue.stripes.map(::hex))
        assertTrue(Palettes.all.filter { it.plain }.all { it.ring == null })
    }

    @Test
    fun aPaleAccentKeepsItsColorUnderDarkText() {
        val day = Palettes.Transgender.day
        assertEquals("#5bcefa", hex(day.action))
        assertEquals(INK, day.onAction)
        assertEquals(WHITE, Palettes.Blue.day.onAction)
    }

    @Test
    fun aGrayAccentLendsNoHue() {
        val fill = lch(Palettes.Graphite.day.fill)
        assertTrue(fill.c < 0.003)
        assertTrue(lch(Palettes.NonBinary.day.fill).c > 0.006)
    }

    @Test
    fun watersStayBlue() {
        for (p in Palettes.all) for (s in listOf(p.day, p.night)) {
            val hue = lch(s.map.water).h
            assertTrue("${p.id}: ${hex(s.map.water)} has hue $hue", hue in 220.0..290.0)
        }
    }

    @Test
    fun theRecordIsCurrent() {
        val file = File("palettes.json")
        assertTrue("palettes.json is missing: ./gradlew :palette:record", file.exists())
        assertEquals("palettes.json is not what Palettes.kt gives now: ./gradlew :palette:record, then `npm run generate` in web/", record(), file.readText())
    }
}
