package org.beyondmaps

import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Router
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.EsriRouting
import org.beyondmaps.data.HereRouting
import org.beyondmaps.data.Http
import org.beyondmaps.data.RouteRepository
import org.beyondmaps.data.RouteRepository.Source
import org.beyondmaps.data.RouteRequest
import org.beyondmaps.data.TomTomRouting
import org.beyondmaps.data.TransitWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every service's routes, from answers made up in the format of each: from the quay of Sainte-Lune to its street of shops (testdata/README.md). */
class RoutesTest {
    private fun json(name: String): JsonElement = Http.JSON.parseToJsonElement(java.io.File("../testdata/answers/$name.json").readText())

    private object Words : TransitWords {
        override fun walkTo(place: String) = "Walk to $place"
        override fun take(line: String, towards: String?, from: String) = "Take $line towards $towards at $from"
        override fun arriveAt(place: String) = "Arrive at $place"
        override val start = "start"
        override val destination = "destination"
    }

    private fun request(mode: TravelMode, line: List<LatLon>) = RouteRequest(listOf(line.first(), line.last()), mode, language = "fr")

    @Test
    fun tomtomGoesByCarOnFootAndByBike() {
        for ((name, mode) in listOf("tomtom_drive" to TravelMode.Drive, "tomtom_walk" to TravelMode.Walk, "tomtom_cycle" to TravelMode.Cycle)) {
            val routes = TomTomRouting.parse(json(name), mode)
            assertTrue(name, routes.size in 1..3)
            val r = routes.first()
            assertEquals(Router.TomTom, r.router)
            assertEquals(name, r.distanceM, Geodesy.length(r.geometry), r.distanceM * 0.05)
            assertEquals("depart", r.steps.first().maneuver.type)
            assertEquals("arrive", r.steps.last().maneuver.type)
            assertEquals(name, r.distanceM, r.steps.sumOf { it.distanceM }, 5.0)
            assertTrue(r.steps.all { it.instruction.isNotBlank() })
        }
        val drive = TomTomRouting.parse(json("tomtom_drive"), TravelMode.Drive).first()
        assertNotNull(drive.typicalS)
        assertTrue(drive.summary.isNotEmpty())
    }

    @Test
    fun esriOnFootAndByCar() {
        val walk = EsriRouting.parse(json("esri_walk"), TravelMode.Walk).single()
        assertEquals(Router.Esri, walk.router)
        assertEquals(21.0 * 60, walk.durationS, 60.0)
        assertEquals(1_734.0, walk.distanceM, 5.0)
        assertEquals(walk.distanceM, Geodesy.length(walk.geometry), walk.distanceM * 0.05)
        assertEquals("depart", walk.steps.first().maneuver.type)
        assertEquals("arrive", walk.steps.last().maneuver.type)
        // Each direction where the length of those before it ends: the last one at the end of the line.
        assertTrue(Geodesy.quick(walk.steps.last().at, walk.geometry.last()) < 40)
        assertTrue(walk.steps.none { "Location" in it.instruction })
        val drive = EsriRouting.parse(json("esri_drive"), TravelMode.Drive).single()
        assertTrue(drive.durationS in 240.0..1_200.0)
        assertTrue(drive.steps.size >= 4)
    }

    @Test
    fun hereByPublicTransport() {
        val routes = HereRouting.transitRoutes(json("here_transit"), Words)
        assertTrue(routes.size >= 2)
        for (r in routes) {
            assertEquals(Router.Here, r.router)
            assertEquals(TravelMode.Transit, r.mode)
            assertEquals("start", r.legs.first().from.name)
            assertEquals("destination", r.legs.last().to.name)
            assertTrue(r.arrival!! > r.departure!!)
            assertEquals(r.legs.size + 1, r.steps.size)
        }
        val tram = routes.first().legs.first { !it.isWalk }
        assertEquals("T1", tram.line)
        assertEquals("TRAM", tram.mode)
        assertEquals(Kind.Tram, tram.kind)
        assertNotNull(tram.color)
        assertTrue(tram.stops.isNotEmpty())
        assertTrue(tram.geometry.size > 2)
    }

    @Test
    fun theSameWayOnceWithWhatEachServiceSays() {
        val tomtom = TomTomRouting.parse(json("tomtom_drive"), TravelMode.Drive)
        val first = tomtom.first()
        val asked = request(TravelMode.Drive, first.geometry)
        val alone = RouteRepository.merge(mapOf(Source(Router.TomTom) to tomtom), asked).size
        // The same way as another service draws it, some ten meters aside, a minute longer.
        val aside = first.copy(router = Router.Esri, durationS = first.durationS + 60, geometry = first.geometry.map { LatLon(it.lat + 0.00008, it.lon) })
        val merged = RouteRepository.merge(mapOf(Source(Router.Esri) to listOf(aside), Source(Router.TomTom) to tomtom), asked)
        assertEquals(alone, merged.size)
        val way = merged.first { it.geometry === first.geometry }
        assertEquals(listOf(Router.TomTom, Router.Esri), way.said.map { it.router })
        assertEquals(first.durationS + 60, way.said.last().durationS, 0.1)
        // A way elsewhere is another.
        val elsewhere = first.copy(router = Router.Esri, geometry = first.geometry.map { LatLon(it.lat + 0.01, it.lon) })
        assertEquals(alone + 1, RouteRepository.merge(mapOf(Source(Router.TomTom) to tomtom, Source(Router.Esri) to listOf(elsewhere)), asked).size)
        assertTrue(RouteRepository.merge(mapOf(Source(Router.TomTom) to tomtom), asked).zipWithNext().all { (a, b) -> a.durationS <= b.durationS })
    }

    @Test
    fun theQuietWayByBikeComesAfterOrIsOneOfThem() {
        val bike = TomTomRouting.parse(json("tomtom_cycle"), TravelMode.Cycle)
        val asked = request(TravelMode.Cycle, bike.first().geometry)
        val same = bike.first().copy(router = Router.Valhalla, quiet = true)
        assertTrue(RouteRepository.merge(mapOf(Source(Router.TomTom) to bike, Source(Router.Valhalla, quiet = true) to listOf(same)), asked).first { it.geometry === bike.first().geometry }.quiet)
        val elsewhere = bike.first().copy(router = Router.Valhalla, quiet = true, distanceM = bike.first().distanceM * 1.1, geometry = bike.first().geometry.map { LatLon(it.lat + 0.01, it.lon) })
        val merged = RouteRepository.merge(mapOf(Source(Router.TomTom) to bike, Source(Router.Valhalla, quiet = true) to listOf(elsewhere)), asked)
        assertEquals(1, merged.count { it.quiet })
        assertTrue(merged.last().quiet)
    }

    @Test
    fun theSameTripByPublicTransportOnce() {
        val here = HereRouting.transitRoutes(json("here_transit"), Words)
        val trip = here.first()
        val asked = request(TravelMode.Transit, trip.geometry)
        val transitous = trip.copy(router = Router.Transitous, departure = trip.departure!!.plusSeconds(60), arrival = trip.arrival!!.plusSeconds(60))
        val merged = RouteRepository.merge(mapOf(Source(Router.Here) to here, Source(Router.Transitous) to listOf(transitous)), asked)
        assertEquals(listOf(Router.Transitous, Router.Here), merged.first { it.router == Router.Transitous }.said.map { it.router })
        assertEquals(here.size, merged.size)
    }
}
