package org.beyondmaps

import org.beyondmaps.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Random
import kotlin.math.abs

/** A recorded day read back as places and trips. */
class JournalTest {
    private val zone = ZoneId.of("Europe/Paris")
    private val home = LatLon(46.1180, -0.4298)

    /** Makes the marks a phone would record, with the trembling of real ones. */
    private class Walker(start: ZonedDateTime, var at: LatLon, seed: Long = 7) {
        val random = Random(seed)
        var now = start.toInstant().toEpochMilli()
        val marks = ArrayList<Mark>()

        fun mark(accuracy: Double = 8.0, speed: Double? = null) {
            val p = Geodesy.destination(at, random.nextDouble() * 360, abs(random.nextGaussian()) * accuracy / 2)
            marks += Mark(now, p, accuracy.toFloat(), 12f, speed?.toFloat())
        }

        fun stay(minutes: Int, every: Int = 10, accuracy: Double = 18.0) = apply {
            repeat(minutes / every) { mark(accuracy); now += every * 60_000L }
        }

        fun go(bearing: Double, meters: Double, speed: Double, every: Int = 10) = apply {
            var left = meters
            while (left > 0) {
                val step = minOf(left, speed * every)
                at = Geodesy.destination(at, bearing, step)
                now += (step / speed * 1000).toLong()
                mark(speed = speed)
                left -= step
            }
        }

        fun tram(bearing: Double, stops: Int) = apply {
            repeat(stops) {
                go(bearing, 80.0, 6.0, 5); go(bearing, 320.0, 13.0, 5); go(bearing, 80.0, 6.0, 5)
                repeat(4) { now += 6_000; mark(speed = 0.0) }
            }
        }
    }

    private fun day(h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, 16, h, m, 0, 0, zone)
    private fun told(l: List<Stretch>) = l.joinToString("\n") { s ->
        val t = { x: Long -> java.time.Instant.ofEpochMilli(x).atZone(zone).toLocalTime().withNano(0) }
        if (s is Stay) "${t(s.from)}-${t(s.to)} stay" else (s as Move).let { "${t(it.from)}-${t(it.to)} ${it.travel} ${it.meters.toInt()} m, ${"%.1f".format(it.speed)} m/s, top ${"%.1f".format(it.topSpeed)}" }
    }

    @Test
    fun aDayOut() {
        val w = Walker(day(0).minusHours(3), home)
        w.stay(11 * 60 + 10).go(80.0, 450.0, 1.3)
        repeat(6) { w.now += 30_000; w.mark(speed = 0.0) } // at the stop
        w.tram(95.0, 9).go(10.0, 300.0, 1.35)
        val work = w.at
        w.stay(200)
        w.go(200.0, 260.0, 1.2).stay(50).go(20.0, 260.0, 1.2)
        w.at = work
        val back = Geodesy.quick(work, home)
        w.stay(240).go(Geodesy.bearing(work, home), back, 4.6, 8)
        w.stay(300)
        val all = Journal.read(w.marks)
        println(told(all))
        assertEquals(listOf("stay", "Walk", "Drive", "Walk", "stay", "Walk", "stay", "Walk", "stay", "Cycle", "stay"), all.map { if (it is Stay) "stay" else (it as Move).travel.name })
        assertTrue("home again", Geodesy.quick((all.first() as Stay).at, home) < 15 && Geodesy.quick((all.last() as Stay).at, home) < 15)
        assertTrue("work twice", Geodesy.quick((all[4] as Stay).at, (all[8] as Stay).at) < 30)
        val tram = all[2] as Move
        assertEquals(9 * 480.0, tram.meters, 9 * 480 * 0.12)
        assertTrue("top ${tram.topSpeed}", tram.topSpeed in 11.0..15.0)
        for ((a, b) in all.zipWithNext()) assertTrue("no hole, no overlap: ${told(listOf(a, b))}", b.from - a.to in 0..11 * 60_000)

        // The day itself: the night before is cut at midnight.
        val date = LocalDate.of(2026, 12, 16)
        val today = Journal.on(date, zone, all)
        assertEquals(day(0).toInstant().toEpochMilli(), today.first().from)
        assertEquals(1, Journal.on(date.minusDays(1), zone, all).size)
        val totals = Totals.of(today)
        assertEquals(3, totals.places)
        assertEquals(back, totals.meters[Travel.Cycle]!!, back * 0.06)
        assertEquals(setOf(Travel.Walk, Travel.Drive, Travel.Cycle), totals.meters.keys)

        // Where was I at three?
        assertTrue(Geodesy.quick(Journal.at(day(15).toInstant().toEpochMilli(), today)!!, work) < 40)
        val middle = (tram.from + tram.to) / 2
        assertTrue(Geodesy.quick(Journal.at(middle, today)!!, work) > 1_000)
    }

    @Test
    fun wrongPositionsAndHoles() {
        val w = Walker(day(8), home)
        w.stay(60)
        // Another app's guess, across town for one mark.
        w.marks += Mark(w.now - 5 * 60_000, Geodesy.destination(home, 40.0, 5_000.0), 30f)
        w.stay(60)
        val one = Journal.read(w.marks)
        assertEquals(told(one), 1, one.size)

        // The phone was off, and came back elsewhere.
        w.at = Geodesy.destination(home, 90.0, 9_000.0)
        w.now += 2 * 3_600_000
        w.stay(60)
        val two = Journal.read(w.marks)
        assertEquals(told(two), listOf("stay", "Unknown", "stay"), two.map { if (it is Stay) "stay" else (it as Move).travel.name })
        assertEquals(9_000.0, (two[1] as Move).meters, 60.0)
    }

    @Test
    fun vaguePositionsCountWhenThereIsNothingBetter() {
        // An hour in a station, without satellites.
        val w = Walker(day(8), home)
        w.stay(60, every = 2, accuracy = 200.0)
        assertEquals(told(Journal.read(w.marks)), 1, Journal.read(w.marks).size)
        // Next to good ones they are left out.
        val g = Walker(day(8), home)
        g.stay(60, every = 2, accuracy = 10.0)
        val far = Mark(day(8, 31).toInstant().toEpochMilli(), Geodesy.destination(home, 90.0, 900.0), 400f)
        assertEquals(g.marks.size, Journal.clean(g.marks + far).size)
    }

    @Test
    fun pacingAboutIsNotATrip() {
        val w = Walker(day(8), home)
        w.stay(60).go(0.0, 60.0, 1.2).go(180.0, 60.0, 1.2).stay(60).go(90.0, 130.0, 1.3).go(270.0, 130.0, 1.3).stay(60)
        val all = Journal.read(w.marks)
        assertEquals(told(all), 1, all.size)
    }

    @Test
    fun aTramHaltsWhereItStops() {
        val w = Walker(day(8), home)
        val stops = ArrayList<LatLon>()
        repeat(6) { w.tram(95.0, 1); stops += w.at }
        val ride = Journal.read(w.marks).single() as Move
        assertTrue(Journal.halts(ride.line, stops.dropLast(1)) > 0.9)
        assertTrue(Journal.along(ride.shape, listOf(home) + stops) > 0.9)
        // A car on the same street goes by most of them.
        val car = Walker(day(8), home).go(95.0, 1_300.0, 11.0, 5).apply { repeat(4) { now += 6_000; mark(speed = 0.0) } }.go(95.0, 1_500.0, 11.0, 5)
        val drive = Journal.read(car.marks).single() as Move
        assertTrue("${Journal.halts(drive.line, stops.dropLast(1))}", Journal.halts(drive.line, stops.dropLast(1)) < 0.5)
        assertTrue(Journal.along(listOf(home, Geodesy.destination(home, 10.0, 2_000.0)), stops) < 0.2)
    }

    @Test
    fun aRideStillUnderWay() {
        val w = Walker(day(8), home)
        w.stay(30).tram(95.0, 3).go(95.0, 130.0, 8.0, 5)
        val all = Journal.read(w.marks)
        assertEquals(told(all), listOf("stay", "Drive"), all.map { if (it is Stay) "stay" else (it as Move).travel.name })
    }

    @Test
    fun aFlightAndARun() {
        val w = Walker(day(6), home)
        w.stay(30).go(45.0, 500_000.0, 230.0, 60).stay(40)
        assertEquals(listOf(Travel.Plane), Journal.read(w.marks).filterIsInstance<Move>().map { it.travel })
        val r = Walker(day(6), home)
        r.stay(30).go(45.0, 4_000.0, 3.0).go(225.0, 4_000.0, 3.0).stay(40)
        assertEquals(listOf(Travel.Run), Journal.read(r.marks).filterIsInstance<Move>().map { it.travel })
    }

    @Test
    fun aYearIsReadInNoTime() {
        val w = Walker(day(0), home)
        repeat(365) { w.stay(480).go(80.0, 600.0, 1.3).tram(95.0, 10).stay(480).tram(275.0, 10).go(260.0, 600.0, 1.3); w.at = home; w.stay(300) }
        val before = System.nanoTime()
        val all = Journal.read(w.marks)
        val ms = (System.nanoTime() - before) / 1_000_000
        println("${w.marks.size} marks, ${all.size} stretches in $ms ms")
        assertTrue("$ms ms", ms < 3_000)
    }

    @Test
    fun nothingComesFromNothing() {
        assertEquals(emptyList<Stretch>(), Journal.read(emptyList()))
        assertEquals(emptyList<Stretch>(), Journal.read(listOf(Mark(0, home))))
        assertEquals(0, Totals.of(emptyList()).places)
    }
}
