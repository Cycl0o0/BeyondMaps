package org.beyondmaps.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTest {
    @Test
    fun linesAreReadAsGoogleWritesThem() {
        // The example of Google's documentation, at 5 decimals.
        val line = Lines.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        assertEquals(listOf(Spot(38.5, -120.2), Spot(40.7, -120.95), Spot(43.252, -126.453)), line)
        assertEquals("_p~iF~ps|U_ulLnnqC_mqNvxq`@", Lines.encode(line, 5))
    }

    @Test
    fun linesComeBackAsTheyLeft() {
        val way = listOf(Spot(44.837789, -0.57918), Spot(44.838012, -0.578501), Spot(44.8389, -0.5771), Spot(44.825701, -0.556201))
        val back = Lines.decode(Lines.encode(way))
        assertEquals(way.size, back.size)
        way.zip(back).forEach { (a, b) ->
            assertEquals(a.lat, b.lat, 1e-6)
            assertEquals(a.lon, b.lon, 1e-6)
        }
        // A broken end is not read as a point.
        assertEquals(3, Lines.decode(Lines.encode(way).dropLast(3)).size)
    }

    @Test
    fun aStraightStreetKeepsItsEnds() {
        // Every 10 m along a meridian, with a 1 m wobble, then a turn east.
        val street = (0..50).map { Spot(44.8 + it * 0.00009, -0.57 + if (it % 2 == 0) 0.0 else 0.00001) } + Spot(44.8045, -0.56)
        val thin = Lines.simplify(street, 3.0)
        assertEquals(3, thin.size)
        assertEquals(street.first(), thin.first())
        assertEquals(street[50], thin[1])
        assertEquals(street.last(), thin.last())
        // Close enough, nothing goes.
        assertEquals(street.size, Lines.simplify(street, 0.1).size)
        assertTrue(Lines.fit(street, 2).size <= 2)
    }

    @Test
    fun theWristIsTappedTheWayOfTheTurn() {
        assertEquals(Turn.Right, Turn.of("turn", "slight right"))
        assertEquals(Turn.Left, Turn.of("end of road", "left"))
        assertEquals(Turn.Left, Turn.of("continue", "uturn"))
        assertEquals(Turn.Ahead, Turn.of("continue", "straight"))
        assertEquals(Turn.Ahead, Turn.of("depart", null))
        assertEquals(Turn.Arrive, Turn.of("arrive", "right"))
    }

    @Test
    fun whatTheWatchCannotReadIsNothing() {
        val g = WatchGuidance(
            trip = 1, stage = Stage.OnRoute, step = 3, figure = "250", unit = "m", text = "Rue des Sélénites",
            instruction = "Turn right onto Rue des Sélénites", arrival = "13:42", left = "12 min", distance = "1.4 km",
            toNextM = 248.0, said = 4, turn = Turn.Right, at = Spot(44.84, -0.57), bearing = 92.0, made = 1_765_000_000_000,
        )
        val bytes = Link.write(WatchGuidance.serializer(), g)
        assertEquals(g, Link.read(WatchGuidance.serializer(), bytes))
        // A later phone may say more: what is known is still read.
        val more = bytes.decodeToString().replaceFirst("{", "{\"lanes\":[1,2],").encodeToByteArray()
        assertEquals(g, Link.read(WatchGuidance.serializer(), more))
        assertNull(Link.read(WatchGuidance.serializer(), "{\"trip\":".encodeToByteArray()))
        assertNull(Link.read(WatchBoard.serializer(), null))
    }
}
