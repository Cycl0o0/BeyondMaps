package org.beyondmaps

import org.beyondmaps.core.Indoor
import org.beyondmaps.core.IndoorShape.Part
import org.beyondmaps.data.Http
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The plan inside the station of Sainte-Lune, a made-up one, as Overpass would answer with it (testdata/README.md). */
class IndoorTest {
    private val plan = Indoor.parse(Http.JSON.parseToJsonElement(java.io.File("../testdata/answers/overpass_indoor.json").readText()))

    @Test
    fun theFloorsAreReadAsTheyAreWritten() {
        assertEquals(listOf("0", "1"), Indoor.levels("0;1"))
        assertEquals(listOf("-1", "0", "2"), Indoor.levels("-1;0;2"))
        assertEquals(listOf("0", "1", "2"), Indoor.levels("0-2"))
        assertEquals(listOf("0"), Indoor.levels("0.0"))
        assertEquals(listOf("1.5"), Indoor.levels("1.5"))
        assertEquals(listOf("-1", "0", "1", "2", "Mezzanine"), Indoor.sorted(listOf("2", "Mezzanine", "-1", "0", "1", "0")))
    }

    @Test
    fun theStationHasItsRoomsCorridorsAndDoorsOnEachFloor() {
        assertEquals(listOf("-1", "0", "1", "2"), plan.levels)
        val rooms = plan.shapes.filter { it.kind == Part.Room }
        assertTrue("${rooms.size}", rooms.size >= 70)
        assertTrue(plan.shapes.count { it.kind == Part.Corridor } >= 20)
        assertTrue(plan.shapes.count { it.kind == Part.Door } >= 30)
        assertTrue(plan.shapes.any { it.name == "Hall Nord" })
        // A room is a closed outline; a door, a point.
        assertTrue(rooms.all { r -> r.rings.all { it.size >= 4 && it.first() == it.last() } })
        assertTrue(plan.shapes.filter { it.kind == Part.Door }.all { it.rings.single().size == 1 })
        // Each floor has something of its own.
        for (level in listOf("-1", "0")) assertTrue(level, plan.shapes.count { level in it.levels } > 20)
    }
}
