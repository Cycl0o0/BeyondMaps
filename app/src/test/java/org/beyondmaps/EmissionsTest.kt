package org.beyondmaps

import org.beyondmaps.core.Emissions
import org.beyondmaps.core.Emissions.Car
import org.beyondmaps.core.Emissions.Hint
import org.beyondmaps.core.Format
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Route
import org.beyondmaps.core.Router
import org.beyondmaps.core.Span
import org.beyondmaps.core.StopVisit
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.Locale

class EmissionsTest {
    private val now = Instant.parse("2026-12-18T08:00:00Z")

    /** A straight way north of [km], so that its length is known. */
    private fun line(km: Double, points: Int = 11) = (0 until points).map { LatLon(46.0 + km / 111.195 * it / (points - 1), -0.5) }

    private fun route(mode: TravelMode, km: Double, minutes: Double, limits: List<Span<Double>> = emptyList(), legs: List<Leg> = emptyList()) =
        Route(mode, Router.Valhalla, km * 1000, minutes * 60, "", line(km), emptyList(), legs = legs, limits = limits, arrival = if (legs.isEmpty()) null else legs.last().arrival)

    private fun leg(mode: String, km: Double, from: Instant, minutes: Long): Leg {
        val stop = StopVisit("A", LatLon(46.0, -0.5), null, null, null)
        return Leg(mode, "1", null, null, stop, stop, from, from.plusSeconds(minutes * 60), null, false, false, emptyList(), km * 1000, null, null, line(km), null)
    }

    @Test
    fun aCarAndItsDriver() {
        assertEquals(17_689.4, Emissions.of(route(TravelMode.Drive, 100.0, 60.0), Car.Combustion)!!, 0.5)
        assertEquals(1_934.3, Emissions.of(route(TravelMode.Drive, 100.0, 60.0), Car.Electric)!!, 0.5)
        assertEquals(0.0, Emissions.of(route(TravelMode.Cycle, 12.0, 40.0), Car.Combustion)!!, 0.0)
    }

    /** Per traveller, leg by leg: walking is free, a tram is not a bus, and a ferry has no figure. */
    @Test
    fun publicTransportLegByLeg() {
        val trip = route(TravelMode.Transit, 7.0, 30.0, legs = listOf(leg("WALK", 0.5, now, 6), leg("TRAM", 5.0, now.plusSeconds(400), 15), leg("BUS", 1.5, now.plusSeconds(1400), 6)))
        assertEquals(5 * 3.8 + 1.5 * 113.5, Emissions.of(trip, Car.Combustion)!!, 0.01)
        assertNull(Emissions.of(route(TravelMode.Transit, 3.0, 20.0, legs = listOf(leg("FERRY", 3.0, now, 20))), Car.Combustion))
        assertEquals(2.3 * 500, Emissions.of(route(TravelMode.Transit, 500.0, 130.0, legs = listOf(leg("HIGHSPEED_RAIL", 500.0, now, 130))), Car.Combustion)!!, 0.01)
    }

    /** 110 rather than 130 where it is allowed: the time it costs there, and a fifth of the grams. */
    @Test
    fun slowerOnMotorways() {
        val drive = route(TravelMode.Drive, 40.0, 30.0, limits = listOf(Span(0, 5, 130.0), Span(5, 10, 90.0)))
        val s = Emissions.slower(drive, Car.Combustion)!!
        assertEquals(20_000.0, s.meters, 30.0)
        assertEquals(20_000 / (110 / 3.6) - 20_000 / (130 / 3.6), s.seconds, 0.5)
        assertEquals(20 * 176.894 * 0.2, s.grams, 1.0)
        assertNull(Emissions.slower(route(TravelMode.Drive, 40.0, 30.0, limits = listOf(Span(0, 1, 130.0))), Car.Combustion))
    }

    @Test
    fun theGreenerWayMustBeReasonable() {
        val short = route(TravelMode.Drive, 3.0, 8.0)
        val bike = route(TravelMode.Cycle, 3.0, 11.0)
        val walk = route(TravelMode.Walk, 2.8, 36.0)
        assertEquals(TravelMode.Cycle, Emissions.greener(short, listOf(walk, bike), Car.Combustion, null)!!.first.mode)
        // Ten kilometres: 35 minutes by bike is too long next to 15 by car, a tram that arrives 25 minutes from now is not.
        val far = route(TravelMode.Drive, 10.0, 15.0)
        val tram = route(TravelMode.Transit, 10.0, 18.0, legs = listOf(leg("TRAM", 10.0, now.plusSeconds(420), 18)))
        assertEquals(TravelMode.Transit, Emissions.greener(far, listOf(route(TravelMode.Cycle, 10.0, 35.0), tram), Car.Combustion, now)!!.first.mode)
        // With an electric car, a bus saves too little.
        val bus = route(TravelMode.Transit, 10.0, 18.0, legs = listOf(leg("BUS", 10.0, now.plusSeconds(420), 18)))
        assertNull(Emissions.greener(far, listOf(bus), Car.Electric, now))
    }

    @Test
    fun theMessageOfADrive() {
        assertEquals(Hint.Short, Emissions.hint(route(TravelMode.Drive, 3.0, 8.0), null, Car.Combustion, null))
        assertEquals(Hint.Slower, Emissions.hint(route(TravelMode.Drive, 60.0, 35.0, limits = listOf(Span(0, 10, 130.0))), null, Car.Combustion, null))
        val drive = route(TravelMode.Drive, 12.0, 20.0)
        assertEquals(Hint.Transit, Emissions.hint(drive, route(TravelMode.Transit, 12.0, 28.0, legs = listOf(leg("TRAM", 12.0, now, 28))), Car.Combustion, null))
        assertEquals(Hint.Share, Emissions.hint(drive, route(TravelMode.Transit, 12.0, 75.0, legs = listOf(leg("BUS", 12.0, now, 75))), Car.Combustion, null))
    }

    @Test
    fun gramsInWords() {
        val f = Format(Units.Metric, Locale.FRANCE)
        assertEquals(listOf("0 g", "8 g", "350 g", "1,4 kg", "12 kg", "1,2 t"), listOf(0.2, 7.6, 345.0, 1_449.0, 12_345.0, 1.2e6).map { f.carbon(it).toString().replace('\u00A0', ' ') })
    }
}
