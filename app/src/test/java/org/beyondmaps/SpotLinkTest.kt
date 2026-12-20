package org.beyondmaps

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.SpotLink
import org.beyondmaps.core.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A place or a way in a link (web/shared/spot.ts): the phone writes what the site's page reads, and reads what the site writes. */
class SpotLinkTest {
    @Test
    fun aPlaceComesBackAsItWasWritten() {
        val spot = SpotLink.by(SpotLink.place("Café du Quai", LatLon(46.118204, -0.430127), "Café", "12 Quai des Syzygies, 96100 Sainte-Lune", "05 36 49 01 02", "https://cafe.example.org/"), "Robin")
        val text = SpotLink.encode(spot)
        assertTrue(text.matches(Regex("[A-Za-z0-9_-]+")))
        assertTrue(text.length < 300)
        assertEquals(spot, SpotLink.decode(text))
    }

    @Test
    fun aWayKeepsItsShapeInFewerPoints() {
        val line = (0 until 300).map { LatLon(46.1172 + it * 0.0001, -0.4301 + Math.sin(it / 20.0) * 0.001) }
        val spot = SpotLink.route(TravelMode.Cycle, "Place des Éclipses" to line.first(), "Quai des Syzygies" to line.last(), 780.4, 3100.2, line, "Cours des Équinoxes", null, null, emptyList(), quiet = true)
        val back = SpotLink.decode(SpotLink.encode(spot))!!
        assertEquals("cycle", back["m"]!!.jsonPrimitive.content)
        assertEquals(780L, back["d"]!!.jsonPrimitive.content.toLong())
        assertEquals(JsonPrimitive(true), back["q"])
        assertTrue(SpotLink.simplify(line).size < line.size)
        assertEquals("ognxGb_sAwVg^c[k\\", SpotLink.line(listOf(LatLon(46.1172, -0.4301), LatLon(46.121, -0.4251), LatLon(46.1255, -0.4204))))
    }

    /** Written by the site's own code (web/shared/spot.ts), on 20 December 2026. */
    @Test
    fun whatTheSiteWritesIsRead() {
        val place = SpotLink.decode("NcwxDoJAEEbhq0z-eoBdQJRpbW2U0lgssOhGBCKgovFAnsOLGU1s35e8By4QzThC0NWmsGA0ECxN9X5ROdJ6NA6M4t_AMBDo8CdU2p6y6T7tne2Z0kQrRZlxzWC91dh8bx1kGye-1otQxewpP46UDuc7xgCBmlGUUJyS0qRCMK4QHIah6yUIClNZ397Mqaut3573ARg5BJs2dw2eHw")!!
        assertEquals("Café du Quai", place["n"]!!.jsonPrimitive.content)
        assertEquals("Robin", place["b"]!!.jsonPrimitive.content)
        assertEquals(46.118204, (place["p"] as JsonArray)[0].jsonPrimitive.content.toDouble(), 1e-9)
        val route = SpotLink.decode("Vc69DoIwGIXhWyFnrqRF_Mm3GQdXjYmLqNFaSUOlQqmKhAvwurwxI9HB7SzPydvgChIMGQil9ZUCwxkEWUvz2SdQgxyEudlLFRyVC15PafTFKQeGC2gdD0MhRhHr8TDuc7FpGSr7Ywu_151a1o861X8oGgw6FPH4g46g0ZgzGFBfcM6QgmDT_D477Nzktkq3cp0lCRgcCFPrS_ftKbzO7b37LkBV6VX7Bg")!!
        assertEquals("Quai des Syzygies", route["to"]!!.jsonObject["n"]!!.jsonPrimitive.content)
        assertEquals("ognxGb_sAwVg^c[k\\", route["g"]!!.jsonPrimitive.content)
        assertNull(SpotLink.decode("not a link!"))
    }
}
