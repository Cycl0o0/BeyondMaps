package org.beyondmaps

import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Moving
import org.beyondmaps.core.StopVisit
import org.beyondmaps.core.Vehicles
import org.beyondmaps.data.Http
import org.beyondmaps.data.Transitous
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The vehicles of public transport, from bits of runs made up in the format of Transitous, around the centre of Sainte-Lune (testdata/README.md). */
class VehiclesTest {
    private val area = Bounds(46.112, -0.438, 46.132, -0.422)
    private val segments = Transitous.moving(Http.JSON.parseToJsonElement(java.io.File("../testdata/answers/transit_vehicles.json").readText()), area)

    @Test
    fun theRunsThatPassHereAreRead() {
        // Two coaches from far away go by it without stopping: left out.
        assertEquals(49, segments.size)
        assertTrue(segments.all { it.path.size >= 2 && it.arrival >= it.departure && it.tripId.isNotEmpty() })
        assertTrue(segments.any { it.mode == "TRAM" && it.color != null })
        assertTrue(segments.none { it.mode == "COACH" })
    }

    @Test
    fun eachVehicleIsOnceAndOnItsWay() {
        val runs = segments.groupBy { it.tripId }
        val t = segments.map { it.departure }.sorted()[segments.size / 2]
        val now = Vehicles.at(segments, t)
        assertEquals(now.size, now.map { it.segment.tripId }.distinct().size)
        assertTrue(now.size in 1..runs.size)
        for (v in now) {
            val path = v.segment.path
            val off = (1 until path.size).minOf { Geodesy.project(v.at, path[it - 1], path[it]).second }
            assertTrue("$off", off < 5)
            assertTrue(v.bearing in 0.0..360.0)
        }
    }

    private fun stop(name: String, at: LatLon, time: Instant) = StopVisit(name, at, null, time, time)

    @Test
    fun betweenTwoStopsAsFarAsItsTimeAndWaitingAtThem() {
        val a = LatLon(46.118, -0.43)
        val b = Geodesy.destination(a, 0.0, 1_000.0)
        val c = Geodesy.destination(b, 90.0, 500.0)
        val t0 = Instant.parse("2026-12-18T10:00:00Z")
        val first = Moving("run", "T1", "TRAM", null, null, stop("A", a, t0), stop("B", b, t0.plusSeconds(100)), t0, t0.plusSeconds(100), true, listOf(a, b))
        val second = first.copy(from = stop("B", b, t0.plusSeconds(130)), to = stop("C", c, t0.plusSeconds(180)), departure = t0.plusSeconds(130), arrival = t0.plusSeconds(180), path = listOf(b, c))
        val run = listOf(second, first)
        // Halfway in time, halfway along, facing north.
        val half = Vehicles.at(run, t0.plusSeconds(50)).single()
        assertEquals(500.0, Geodesy.distance(a, half.at), 5.0)
        assertEquals(0.0, minOf(half.bearing, 360 - half.bearing), 1.0)
        // Waiting at B for the next bit.
        val waiting = Vehicles.at(run, t0.plusSeconds(115)).single()
        assertTrue(waiting.stopped && Geodesy.distance(b, waiting.at) < 1)
        assertEquals(90.0, Vehicles.at(run, t0.plusSeconds(150)).single().bearing, 1.0)
        // Shortly before it leaves it is at its first stop; long before, and after, nowhere.
        assertTrue(Geodesy.distance(a, Vehicles.at(run, t0.minusSeconds(60)).single().at) < 1)
        assertNull(Vehicles.at(run, t0.minusSeconds(600)).singleOrNull())
        assertNull(Vehicles.at(run, t0.plusSeconds(400)).singleOrNull())
    }
}
