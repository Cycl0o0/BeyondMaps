package org.beyondmaps

import kotlinx.serialization.json.Json
import org.beyondmaps.core.Fleet
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Rentals
import org.beyondmaps.core.Ride
import org.beyondmaps.data.Transitous
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Transitous would say of the centre of Sainte-Lune, a made-up town (testdata/README.md): the town's bikes (Vélune),
 * scooters and bikes left in the street (Filante) or at their operator's spots (sillage), and shared cars (Carrosse).
 */
class RentalsTest {
    private val all = Transitous.rentals(Json.parseToJsonElement(java.io.File("../testdata/answers/transit_rentals.json").readText()))

    /** The city's bikes only count: each station holds what it says, by sort, and empty ones are kept to leave a bike. */
    @Test
    fun cityBikesAreTheirStationsCounts() {
        val bikes = all.filter { it.operator.name == "Vélune" }
        assertEquals(10, bikes.size)
        assertTrue(bikes.all { it.docked && it.ride == Ride.Bike })
        assertEquals(listOf(Fleet(Ride.Bike, true, 5)), bikes.first { it.station == "Place des Eclipses" }.fleet)
        assertEquals(setOf(Fleet(Ride.Bike, false, 1), Fleet(Ride.Bike, true, 1)), bikes.first { it.station == "Grande-Ourse" }.fleet.toSet())
        assertEquals(0, bikes.first { it.station == "Port des Syzygies" }.count)
    }

    /** A station of the map, or of a search, is the operator's station a few steps away, or a little further under its name. */
    @Test
    fun aStationOfTheMapIsItsOperatorsStation() {
        val square = all.first { it.station == "Place des Eclipses" }
        assertEquals(square, Rentals.station(all, org.beyondmaps.core.Geodesy.destination(square.at, 90.0, 12.0), null))
        val further = org.beyondmaps.core.Geodesy.destination(square.at, 90.0, 60.0)
        assertEquals(square, Rentals.station(all, further, "Vélune - Place des Éclipses"))
        assertNull(Rentals.station(all, further, null))
        assertNull(Rentals.station(all, further, "Café du Quai"))
        assertNull(Rentals.station(all, LatLon(46.09, -0.46), null))
        for (w in listOf("bicycle-share", "Vélos en libre-service", "Bicycle Sharing Location", "Location de vélos")) assertTrue(w, Rentals.isStation(w))
        for (w in listOf(null, "Café", "bicycle", "Parking vélos")) assertFalse(w, Rentals.isStation(w))
    }

    /** Filante tells its vehicles one by one, and gives each of its parking spots a few more, as some operators do: the spots are left out. */
    @Test
    fun anOperatorOfTheStreetIsItsVehicles() {
        val street = all.filter { it.operator.name == "Filante sainte-lune" }
        assertTrue(street.all { it.station == null && !it.docked })
        // One that is reserved and one out of order are not for hire.
        assertEquals(43, street.sumOf { it.count })
        // Those a few metres apart are one spot, scooters and bikes together: one walk.
        assertEquals(14, street.size)
        assertTrue(street.all { a -> street.none { b -> a !== b && org.beyondmaps.core.Geodesy.quick(a.at, b.at) < 25 } })
        assertTrue(street.any { r -> r.fleet.size > 1 })
        assertEquals(setOf(Ride.Scooter, Ride.Bike), street.flatMap { r -> r.fleet.map { it.ride } }.toSet())
        assertTrue(street.all { it.link?.startsWith("https://go.filante.example.org/vehicles/") == true })
    }

    /** sillage's vehicles stand at its spots: a spot is shown with them, under its name when it has one, never its code. */
    @Test
    fun spotsHoldTheirVehicles() {
        val spots = all.filter { it.operator.name == "sillage" }
        assertEquals(19, spots.sumOf { it.count })
        assertEquals(5, spots.first { it.station == "Éclipses" }.count)
        assertTrue(spots.none { it.station?.contains('_') == true })
        assertTrue(spots.filter { it.station != null || it.address != null }.all { it.count > 0 })
    }

    /** Shared cars count by the cars listed at a station, not by the figure of the station: one says three, the other one. */
    @Test
    fun carsAtTheirStations() {
        val cars = all.filter { it.operator.name == "Carrosse Haute-Rive" }
        assertEquals(setOf("Équinoxes", "Zénith"), cars.mapNotNull { it.station }.toSet())
        assertTrue(cars.all { it.ride == Ride.Car && it.count == 2 })
        assertEquals("https://haute-rive.carrosse.example.org/", cars.first().link)
    }

    @Test
    fun theNearestOfEachSort() {
        val here = LatLon(46.11853, -0.42932)
        val near = Rentals.nearest(all, here)
        assertEquals(near.map { it.id }.distinct().size, near.size)
        // The town's bikes, the scooters and bikes of the street, those of the spots, the cars: six sorts, in fewer spots when one holds two.
        val sorts = near.flatMap { r -> r.fleet.map { r.operator.id to it.ride } }.toSet()
        assertEquals(setOf("Vélune" to Ride.Bike, "Carrosse Haute-Rive" to Ride.Car, "sillage" to Ride.Scooter, "sillage" to Ride.Bike, "Filante sainte-lune" to Ride.Scooter, "Filante sainte-lune" to Ride.Bike), sorts)
        assertTrue(near.size <= 6)
        val bike = near.first { it.operator.name == "Vélune" }
        assertTrue(all.filter { it.operator.name == "Vélune" && it.count > 0 }.all { org.beyondmaps.core.Geodesy.quick(it.at, here) >= org.beyondmaps.core.Geodesy.quick(bike.at, here) })
        assertFalse(near.any { it.count == 0 })
        assertEquals(near, near.sortedBy { org.beyondmaps.core.Geodesy.quick(it.at, here) })
    }

    @Test
    fun namesThatAreCodes() {
        assertNull(Rentals.name("saintelune_parking_Arceau_20417_zidSIL01K4Q"))
        assertNull(Rentals.name("4512"))
        assertNull(Rentals.name(" "))
        assertEquals("12 Rue de la Lune-Rousse", Rentals.name("12 Rue de la Lune-Rousse (2)"))
        assertEquals("Zénith (Capitainerie)", Rentals.name("Zénith (Capitainerie)"))
        assertEquals("Éclipses", Rentals.name("Éclipses"))
    }
}
