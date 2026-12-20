package org.beyondmaps

import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.LineSign
import org.beyondmaps.core.Mark
import org.beyondmaps.core.Mercator
import org.beyondmaps.core.Move
import org.beyondmaps.core.Stay
import org.beyondmaps.core.Tile
import org.beyondmaps.core.Travel
import org.beyondmaps.core.YearBook
import org.beyondmaps.map.Offline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** A year adds up, and the map kept for where there is no network covers what it should. */
class YearTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val home = LatLon(46.118, -0.43)
    private fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(paris).toInstant().toEpochMilli()
    private fun dayOf(time: Long) = Instant.ofEpochMilli(time).atZone(paris).toLocalDate()
    private fun north(from: LatLon, meters: Double) = LatLon(from.lat + meters / Geodesy.METERS_PER_DEGREE, from.lon)

    private fun way(day: LocalDate, hour: Int, from: LatLon, meters: Double, travel: Travel, minutes: Int) =
        Move(at(day, hour), at(day, hour) + minutes * 60_000L, listOf(Mark(at(day, hour), from), Mark(at(day, hour) + minutes * 60_000L, north(from, meters))), travel)

    @Test
    fun aYearAddsUp() {
        val book = YearBook(2026, home, paris)
        val monday = LocalDate.of(2026, 3, 2)
        val c = LineSign("T1", 0xFF5B3FA0.toInt())
        for (i in 0L until 5) {
            val day = monday.plusDays(i)
            book.day(day, listOf(way(day, 8, home, 3_000.0, Travel.Transit, 15) to c, way(day, 12, home, 800.0, Travel.Walk, 10) to null, way(day, 18, home, 3_000.0, Travel.Transit, 15) to LineSign("T1")))
            book.stay(Stay(at(day, 9), at(day, 12), north(home, 3_000.0)))
            // Positions tremble: it is the same place, and where it was for the longest.
            book.stay(Stay(at(day, 13), at(day, 18), north(home, 3_030.0)))
            book.stay(Stay(at(day, 19), at(day.plusDays(1), 7), home))
        }
        val saturday = LocalDate.of(2026, 3, 7)
        book.day(saturday, listOf(way(saturday, 9, home, 400_000.0, Travel.Drive, 240) to null))
        book.stay(Stay(at(saturday, 14), at(saturday, 20), north(home, 400_000.0)))
        // Of another year: left out.
        book.day(LocalDate.of(2025, 12, 31), listOf(way(LocalDate.of(2025, 12, 31), 9, home, 9_000.0, Travel.Walk, 100) to null))

        val y = book.close(::dayOf)
        assertEquals(6, y.days.size)
        assertEquals(434_000.0, y.totals.allMeters, 200.0)
        assertEquals(434_000.0, y.months[2], 200.0)
        assertEquals(0.0, y.months[11], 0.0)
        assertEquals(30_000.0, y.totals.meters[Travel.Transit]!!, 50.0)
        assertEquals(3, y.spots.size)
        assertTrue(Geodesy.quick(y.spots[0].at, home) < 1)
        assertEquals(10, y.spots[1].times)
        assertEquals(3_030.0, Geodesy.distance(home, y.spots[1].at), 5.0)
        // One line, its color kept from the trip that had one.
        assertEquals(1, y.lines.size)
        assertEquals(10, y.lines[0].times)
        assertEquals(c, y.lines[0].line)
        assertEquals(saturday, y.longest!!.day)
        assertEquals(400_000.0, y.farthest!!.meters, 1_500.0)
        assertEquals(LocalDate.of(2026, 3, 2), y.first)
        assertTrue(y.full)
        // Too little walked on any day to be told.
        assertNull(y.walked)
        // The records: the drive of the Saturday, set off at eight, home at a quarter past six.
        assertEquals(16, y.trips)
        assertEquals(saturday, y.farthestTrip!!.day)
        assertEquals(Travel.Drive, y.fastest!!.travel)
        assertEquals(400_000.0 / 14_400, y.fastest!!.value, 0.5)
        assertNull(y.highest)
        assertEquals(monday, y.earliest!!.day)
        assertEquals(8 * 60.0, y.earliest!!.value, 0.0)
        assertEquals(18 * 60.0 + 15, y.latest!!.value, 0.0)
        assertEquals(listOf(5, 1, 5, 5), listOf(8, 9, 12, 18).map { y.departures[it] })
        assertEquals(6, y.out)
        assertEquals(6_800.0, y.weekdays[0], 50.0)
        assertEquals(400_000.0, y.weekdays[5], 1_500.0)
        assertEquals(0.0, y.weekdays[6], 0.0)
        // Twelve hours a night at home, of 113 recorded.
        assertEquals(60.0 / 113.33, y.atHome!!, 0.01)
    }

    /** A night out ends at five; a wrong position is not a speed; one wrong height is not a summit. */
    @Test
    fun recordsOfTheYear() {
        val book = YearBook(2026, home, paris)
        val day = LocalDate.of(2026, 7, 14)
        fun at(hour: Int, minute: Int) = day.atTime(hour, minute).atZone(paris).toInstant().toEpochMilli()
        fun trip(from: Long, to: Long, meters: Double, travel: Travel, heights: List<Float>? = null): Move {
            val n = heights?.size ?: 2
            val marks = (0 until n).map { i -> Mark(from + (to - from) * i / (n - 1), north(home, meters * i / (n - 1)), accuracyM = 8f, altitudeM = heights?.get(i)) }
            return Move(from, to, marks, travel)
        }
        val hike = listOf(200f, 400f, 600f, 800f, 1000f, 1200f, 1400f, 1600f, 1800f, 1810f, 1805f, 9_000f)
        book.day(day, listOf(
            trip(at(3, 30), at(3, 50), 2_000.0, Travel.Walk) to null,
            trip(at(5, 10), at(9, 0), 14_000.0, Travel.Walk, hike) to null,
            // Five kilometers in ten seconds, on foot: a jump of the positions.
            trip(at(12, 0), at(12, 0) + 10_000, 5_000.0, Travel.Walk) to null,
            trip(at(23, 0), at(23, 59) + 101 * 60_000L, 60_000.0, Travel.Drive) to null,
        ))
        // The same drive goes on, told with the day it ends on: no new trip, no new departure.
        val on = at(23, 59) + 101 * 60_000L + 20_000
        book.day(day.plusDays(1), listOf(trip(on, on + 30 * 60_000L, 30_000.0, Travel.Drive) to null))
        val y = book.close(::dayOf)
        assertEquals(5 * 60.0 + 10, y.earliest!!.value, 0.0)
        // Ten to four is later in the night than twenty to two: the walk home, not the drive.
        assertEquals(3 * 60.0 + 50, y.latest!!.value, 0.0)
        assertEquals(Travel.Drive, y.fastest!!.travel)
        assertEquals(1_805.0, y.highest!!.value, 0.0)
        assertEquals(4, y.trips)
        assertEquals(0, y.departures[2])
        // The drive that goes on over midnight is one trip, all of it.
        assertEquals(90_000.0, y.farthestTrip!!.value, 300.0)
        assertEquals(day, y.farthestTrip!!.day)
        // The jump of the positions is no walk: the longest is the hike.
        assertEquals(14_000.0, y.longestWalk!!.value, 100.0)
        assertNull(y.longestRide)
        assertTrue(y.ownHome)
        assertNull(YearBook(2026, null).close(::dayOf).atHome)
        // A home kept far from where one sleeps tells nothing.
        val elsewhere = YearBook(2026, north(home, 5_000.0), paris)
        elsewhere.stay(Stay(at(22, 0), at(23, 59), home))
        assertNull(elsewhere.close(::dayOf).atHome)
    }

    /** A trip is told whole, from one place to the next: its hour, how often it is made, and the nights between. */
    @Test
    fun tripsAreToldWhole() {
        val book = YearBook(2026, home, paris)
        val work = north(home, 3_000.0)
        val stop = north(home, 300.0)
        fun at(day: LocalDate, hour: Int, minute: Int, second: Int = 0) = day.atTime(hour, minute, second).atZone(paris).toInstant().toEpochMilli()
        fun move(from: Long, to: Long, a: LatLon, b: LatLon, travel: Travel) = Move(from, to, listOf(Mark(from, a), Mark(to, b)), travel)
        val c = LineSign("T1", 0xFF5B3FA0.toInt())
        val first = LocalDate.of(2026, 3, 2)
        for (i in 0L until 14) {
            val day = first.plusDays(i)
            book.day(day, listOf(
                // A few steps to the stop, then the tram a minute later: one trip, which sets off at eight.
                move(at(day, 8, 0), at(day, 8, 5), home, stop, Travel.Walk) to null,
                move(at(day, 8, 6), at(day, 8, 16), stop, work, Travel.Transit) to c,
                move(at(day, 17, 0), at(day, 17, 10), work, stop, Travel.Transit) to c,
                move(at(day, 17, 11), at(day, 17, 16), stop, home, Travel.Walk) to null,
            ))
            book.stay(Stay(at(day, 8, 16), at(day, 17, 0), work))
            if (i < 13) book.stay(Stay(at(day, 17, 16), at(day.plusDays(1), 8, 0), home))
        }
        // Three nights away, four hundred kilometers from home.
        val leaving = first.plusDays(14)
        val away = north(home, 400_000.0)
        book.stay(Stay(at(leaving.minusDays(1), 17, 16), at(leaving, 9, 0), home))
        book.day(leaving, listOf(move(at(leaving, 9, 0), at(leaving, 13, 0), home, away, Travel.Drive) to null))
        book.stay(Stay(at(leaving, 13, 0), at(leaving.plusDays(3), 10, 0), away))
        val back = leaving.plusDays(3)
        book.day(back, listOf(move(at(back, 10, 0), at(back, 14, 0), away, home, Travel.Drive) to null))
        // A night five hundred meters from home could be either: it is not told. Then the walk back, over midnight.
        val near = north(home, 800.0)
        book.stay(Stay(at(back, 14, 0), at(back, 22, 0), home))
        book.stay(Stay(at(back.plusDays(1), 1, 0), at(back.plusDays(1), 6, 0), north(home, 500.0)))
        val late = back.plusDays(2)
        book.day(late, listOf(move(at(late, 23, 50), at(late, 23, 59, 50), near, north(home, 200.0), Travel.Walk) to null))
        book.day(late.plusDays(1), listOf(move(at(late.plusDays(1), 0, 0, 5), at(late.plusDays(1), 0, 5), north(home, 200.0), home, Travel.Walk) to null))

        val y = book.close(::dayOf)
        assertEquals(14 * 2 + 2 + 1, y.trips)
        assertEquals(listOf(14, 1, 1, 14, 1), listOf(8, 9, 10, 17, 23).map { y.departures[it] })
        assertEquals(8 * 60.0, y.earliest!!.value, 0.0)
        // Home at five past midnight, on the day it then is.
        assertEquals(5.0, y.latest!!.value, 0.0)
        assertEquals(late.plusDays(1), y.latest!!.day)
        // Fifteen days in a row, the one of the trip away included.
        assertEquals(first, y.streak!!.first)
        assertEquals(15, y.streak!!.days)
        // The trip of the year, by what went the farthest in it, drawn from the first place to the second.
        val usual = y.usual!!
        assertEquals(28, usual.times)
        assertEquals(Travel.Transit, usual.travel)
        assertTrue(Geodesy.quick(usual.a, home) < 1 && Geodesy.quick(usual.b, work) < 1)
        assertEquals(28 * 16 * 60.0, usual.seconds, 1.0)
        assertTrue(Geodesy.quick(usual.shape.first(), home) < 1 && Geodesy.quick(usual.shape.last(), work) < 1)
        // Fourteen nights at home, three away in a row, and one that is not told.
        assertEquals(14, y.nights.count { it.value })
        assertEquals(3, y.nightsAway)
        assertFalse(back.plusDays(1) in y.nights)
        assertEquals(leaving.plusDays(1), y.sojourn!!.first)
        assertEquals(3, y.sojourn!!.nights)
        assertEquals(3, y.elsewhere.single().nights)
        assertTrue(Geodesy.quick(y.elsewhere[0].at, away) < 1)
        // Before the year is all told, what takes long is left out.
        assertNull(book.close(::dayOf, whole = false).usual)
        assertTrue(book.close(::dayOf, whole = false).nights.isEmpty())
        // Without a home of one's own, no night is told.
        assertTrue(YearBook(2026, null, paris).also { it.stay(Stay(at(first, 1, 0), at(first, 9, 0), home)) }.close(::dayOf).nights.isEmpty())
    }

    @Test
    fun aFewDaysAreNotAYear() {
        val book = YearBook(2026, null)
        assertFalse(book.close(::dayOf).full)
        assertNull(book.close(::dayOf).home)
        val day = LocalDate.of(2026, 12, 17)
        book.day(day, listOf(way(day, 8, home, 12_000.0, Travel.Walk, 160) to null))
        book.stay(Stay(at(day, 12), at(day, 20), home))
        val y = book.close(::dayOf)
        assertFalse(y.full)
        // Without a home of one's own, it is where one was the most.
        assertEquals(home, y.home)
        assertEquals(day, y.walked!!.day)
        assertNull(y.farthest)
    }

    @Test
    fun theMapOfAWayIsAllOfIt() {
        val line = listOf(LatLon(46.1180, -0.4298), LatLon(46.5800, 0.3400), LatLon(47.3900, 0.6900), LatLon(48.8566, 2.3522), LatLon(50.6292, 3.0573))
        val tiles = Mercator.along(line, 11, 1_500.0)
        // Wherever one is on it, and for a kilometer around.
        for (i in 1 until line.size) for (k in 0..400) {
            val p = Geodesy.between(line[i - 1], line[i], k / 400.0)
            for (turn in 0 until 360 step 45) {
                val b = Geodesy.boundsAround(p, 1_000.0)
                val seen = listOf(p, LatLon(b.north, p.lon), LatLon(b.south, p.lon), LatLon(p.lat, b.east), LatLon(p.lat, b.west))
                assertTrue(seen.all { Mercator.tile(it, 11) in tiles })
            }
        }
        assertEquals(Mercator.tile(line[0], 11), tiles.first())
        assertTrue("${tiles.size}", tiles.size in 45..90)
    }

    /** Mapbox keeps 750 packs at most: the trip, the areas and the world share them. */
    @Test
    fun keptAreasStayWithinWhatMapboxAllows() {
        assertEquals(Offline.Fits.Yes, Offline.room(emptyList(), 4))
        assertEquals(Offline.Fits.TooLarge, Offline.room(emptyList(), null))
        assertEquals(Offline.Fits.TooLarge, Offline.room(emptyList(), Offline.MOST_OF_AREA + 1))
        assertEquals(Offline.Fits.Yes, Offline.room(listOf(30, 30, 36), 4))
        assertEquals(Offline.Fits.NoRoom, Offline.room(listOf(30, 30, 36), 5))
        // Three packs a square for a trip and for the areas, four a region and the world: under 750 with room left.
        val regions = 12
        assertTrue((Offline.MOST_OF_TRIP + Offline.MOST_OF_AREAS) * 3 + (regions + 2) * 4 < 750)
        // From the west of France to Lille, all of it.
        assertTrue(Mercator.along(listOf(LatLon(46.118, -0.43), LatLon(50.63, 3.06)), Offline.SQUARES, 1_500.0).size < Offline.MOST_OF_TRIP)
    }

    @Test
    fun squaresCoverAnArea() {
        val tile = Mercator.tile(home, 11)
        assertTrue(home in tile.bounds)
        assertEquals(tile, Mercator.tile(tile.bounds.center, 11))
        val wide = Geodesy.distance(LatLon(home.lat, tile.bounds.west), LatLon(home.lat, tile.bounds.east))
        assertTrue("$wide", abs(wide - 13_590) < 200)
        val area = Bounds(46.02, -0.56, 46.22, -0.31)
        val over = Mercator.over(area, 11)
        assertEquals(over.size, over.toSet().size)
        val whole = Bounds.of(over.flatMap { t -> t.bounds.let { listOf(LatLon(it.south, it.west), LatLon(it.north, it.east)) } })!!
        assertTrue(whole.south <= area.south && whole.north >= area.north && whole.west <= area.west && whole.east >= area.east)
        assertEquals(Tile(0, 0, 0), Mercator.over(area, 0).single())
    }
}
