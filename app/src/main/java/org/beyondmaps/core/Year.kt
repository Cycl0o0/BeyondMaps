package org.beyondmaps.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A place where one stayed: how often, for how long in all, and when last (milliseconds since 1970). */
data class Spot(val at: LatLon, val times: Int, val seconds: Double, val last: Long)

/** A line of public transport, and how much of it one saw. */
data class Ridden(val line: LineSign, val times: Int, val meters: Double)

/** A day that stands out, by how many meters, and where that was. */
data class Feat(val day: LocalDate, val meters: Double, val at: LatLon? = null)

/** The most of something in a year, and on which day: meters, meters per second, meters high, or minutes of the day. */
data class Best(val day: LocalDate, val value: Double, val travel: Travel? = null, val at: LatLon? = null)

/** Days in a row, from [first] on. */
data class Streak(val first: LocalDate, val days: Int)

/** The way made the most often between two places: how often, for how long in all, how, and what it looks like. */
data class Usual(val a: LatLon, val b: LatLon, val times: Int, val seconds: Double, val travel: Travel, val shape: List<LatLon>)

/** A place away from home, and the nights spent there. */
data class Elsewhere(val at: LatLon, val nights: Int)

/** The most nights in a row away from home: the morning after the first, how many, and where most of them were spent. */
data class Sojourn(val first: LocalDate, val nights: Int, val at: LatLon)

/** What a year adds up to. */
data class Year(
    val year: Int,
    /** Meters travelled, for each day something was recorded on. */
    val days: Map<LocalDate, Double>,
    val totals: Totals,
    /** The places, the one with the most time first. */
    val spots: List<Spot>,
    /** The lines, the one taken most often first. */
    val lines: List<Ridden>,
    /** Every way made, with no more points than a map of them all can show. */
    val ways: List<List<LatLon>>,
    /** The day with the longest way, the one most walked on, and the place farthest from home. */
    val longest: Feat?,
    val walked: Feat?,
    val farthest: Feat?,
    /** Where the others are measured from: home, or else where one was the most. */
    val home: LatLon?,
    /** Home is the one the person keeps, and not only where they were the most. */
    val ownHome: Boolean = false,
    /** How many trips were made. */
    val trips: Int = 0,
    /** The longest trip, the fastest moment, the highest point reached on the way. */
    val farthestTrip: Best? = null,
    val fastest: Best? = null,
    val highest: Best? = null,
    /** The earliest one set off and the latest one arrived, in minutes of the day; the night lasts until five. */
    val earliest: Best? = null,
    val latest: Best? = null,
    /** Trips begun in each hour of the day, from midnight. */
    val departures: List<Int> = List(24) { 0 },
    /** The most days in a row one went somewhere. */
    val streak: Streak? = null,
    /** The longest walk and the longest ride by bike, in meters. */
    val longestWalk: Best? = null,
    val longestRide: Best? = null,
    /** The trip of the year: the one made the most often. */
    val usual: Usual? = null,
    /**
     * Where one was at four in the morning, for each night that is known: at home, or not. Empty unless home is the
     * person's own, and where they sleep.
     */
    val nights: Map<LocalDate, Boolean> = emptyMap(),
    /** The places of the nights away, the one with the most nights first. */
    val elsewhere: List<Elsewhere> = emptyList(),
    val sojourn: Sojourn? = null,
) {
    val first: LocalDate? get() = days.keys.minOrNull()

    /** Meters of each month, from January. */
    val months: List<Double> by lazy { (1..12).map { m -> days.entries.sumOf { (d, meters) -> if (d.monthValue == m) meters else 0.0 } } }

    /** There is something to tell. */
    val full: Boolean get() = days.size >= 5 && totals.allMeters >= 5_000

    /** The days one went somewhere: half a kilometre at least. */
    val out: Int get() = days.count { it.value >= OUT_M }

    /** The nights spent elsewhere than at home. */
    val nightsAway: Int get() = nights.count { !it.value }

    /** The month one went the farthest in, from January at 0. */
    val bestMonth: Int? get() = months.indices.maxByOrNull { months[it] }?.takeIf { months[it] > 0 }

    /** Meters of an average day of each weekday, from Monday, among the days something was recorded on. */
    val weekdays: List<Double> by lazy { (1..7).map { w -> days.filterKeys { it.dayOfWeek.value == w }.values.let { if (it.isEmpty()) 0.0 else it.average() } } }

    /**
     * The share of the recorded time spent at home, when home is the person's own. Under a twentieth, the home kept is
     * not where they sleep: it is not told.
     */
    val atHome: Double? get() {
        val h = home?.takeIf { ownHome } ?: return null
        val all = spots.sumOf { it.seconds } + totals.allSeconds
        return if (all <= 0) null else (spots.filter { Geodesy.quick(it.at, h) < AT_HOME_M }.sumOf { it.seconds } / all).takeIf { it >= 0.05 }
    }

    companion object {
        /** Going somewhere is half a kilometre at least. */
        const val OUT_M = 500.0

        /** Within this of home, one is at home. */
        const val AT_HOME_M = 150.0
    }
}

/** Adds up a year, day after day. [home]: the person's own, when they keep it. */
class YearBook(private val year: Int, private val home: LatLon?, private val zone: ZoneId = ZoneId.systemDefault()) {
    private class Group(var at: LatLon, var longest: Double, var times: Int, var seconds: Double, var last: Long)

    /** A trip from one place to the next, whatever one changed to on the way. */
    private class Journey(val from: Long, val start: LatLon) {
        var to = from
        var end = start
        var meters = 0.0
        val by = HashMap<Travel, Double>()
        val legs = ArrayList<List<LatLon>>()
        val seconds: Double get() = (to - from) / 1000.0

        /** What went the farthest in it: a tram, not the steps to its stop. */
        val travel: Travel get() = by.maxByOrNull { it.value }?.key ?: Travel.Unknown
    }

    private val days = LinkedHashMap<LocalDate, Double>()
    private val walks = HashMap<LocalDate, Double>()
    private val meters = HashMap<Travel, Double>()
    private val seconds = HashMap<Travel, Double>()
    private val groups = ArrayList<Group>()
    private val lines = LinkedHashMap<String, Ridden>()
    private val ways = ArrayList<List<LatLon>>()
    private val journeys = ArrayList<Journey>()

    /** Where one was at four in the morning. */
    private val nights = HashMap<LocalDate, LatLon>()
    private var fastest: Best? = null
    private var highest: Best? = null
    private var longestWalk: Best? = null
    private var longestRide: Best? = null

    /**
     * A day as it was told: its trips with the lines taken. Its stays are added apart, for nights belong to two days.
     * Days come in their order.
     */
    fun day(date: LocalDate, trips: List<Pair<Move, LineSign?>>) {
        if (date.year != year) return
        days[date] = trips.sumOf { it.first.meters }
        walks[date] = trips.sumOf { (m, _) -> if (m.travel == Travel.Walk || m.travel == Travel.Run) m.meters else 0.0 }
        for ((m, line) in trips) {
            meters.merge(m.travel, m.meters, Double::plus)
            seconds.merge(m.travel, m.durationS, Double::plus)
            if (line != null) lines.merge(line.name, Ridden(line, 1, m.meters)) { a, b -> a.copy(line = if (a.line.color == null) b.line else a.line, times = a.times + 1, meters = a.meters + b.meters) }
            if (m.travel == Travel.Unknown) continue
            val shape = Journal.simplify(m.shape, if (m.meters > 30_000) 80.0 else 20.0)
            if (shape.size > 1) ways += shape
            leg(m, shape)
            best(date, m)
        }
    }

    /** A trip goes on when its next part begins within two minutes of the one before: one changed, or midnight cut it. */
    private fun leg(m: Move, shape: List<LatLon>) {
        val j = journeys.lastOrNull()?.takeIf { m.from - it.to in 0..GOES_ON_MS } ?: Journey(m.from, m.line.first().at).also { journeys += it }
        j.to = m.to
        j.end = m.line.last().at
        j.meters += m.meters
        j.by.merge(m.travel, m.meters, Double::plus)
        if (shape.size > 1) j.legs += shape
    }

    /** What a part of a trip may beat: the year's fastest, highest, and the longest on foot and by bike. */
    private fun best(date: LocalDate, m: Move) {
        // A speed no such vehicle reaches is a wrong position.
        val most = FASTEST.getValue(m.travel)
        val top = m.topSpeed
        if (top <= most && top > (fastest?.value ?: 0.0)) fastest = Best(date, top, m.travel)
        // In a plane the phone hardly knows its height, and it would be no summit.
        if (m.travel != Travel.Plane) height(m)?.let { (high, at) -> if (high > (highest?.value ?: Double.NEGATIVE_INFINITY)) highest = Best(date, high, m.travel, at) }
        if (m.speed > most) return
        if ((m.travel == Travel.Walk || m.travel == Travel.Run) && m.meters > (longestWalk?.value ?: 0.0)) longestWalk = Best(date, m.meters, m.travel)
        if (m.travel == Travel.Cycle && m.meters > (longestRide?.value ?: 0.0)) longestRide = Best(date, m.meters, m.travel)
    }

    /** The height a trip went up to: a high one of its measures, so that one wrong does not count, and where. */
    private fun height(m: Move): Pair<Double, LatLon>? {
        val known = m.line.filter { it.altitudeM != null && (it.accuracyM ?: 0f) <= 40f }
        if (known.size < 5) return null
        val high = known.sortedBy { it.altitudeM }[((known.size - 1) * 0.9).toInt()]
        return high.altitudeM!!.toDouble() to high.at
    }

    fun stay(s: Stay) {
        val g = groups.firstOrNull { Geodesy.quick(it.at, s.at) < SAME_PLACE_M }
        if (g == null) groups += Group(s.at, s.durationS, 1, s.durationS, s.to)
        else {
            // It is where the longest stay was: a position is the better for lasting.
            if (s.durationS > g.longest) {
                g.at = s.at
                g.longest = s.durationS
            }
            g.times++
            g.seconds += s.durationS
            g.last = maxOf(g.last, s.to)
        }
        // Where one is at four in the morning is where one sleeps.
        var night = Instant.ofEpochMilli(s.from).atZone(zone).toLocalDate()
        val until = Instant.ofEpochMilli(s.to).atZone(zone).toLocalDate()
        while (!night.isAfter(until)) {
            if (night.year == year && night.atTime(4, 0).atZone(zone).toInstant().toEpochMilli() in s.from..s.to) nights[night] = s.at
            night = night.plusDays(1)
        }
    }

    /** [whole]: all of the year was told; before that, what takes long to work out is left for later. */
    fun close(dayOf: (Long) -> LocalDate, whole: Boolean = true): Year {
        val spots = groups.map { Spot(it.at, it.times, it.seconds, it.last) }.sortedByDescending { it.seconds }
        val center = home ?: spots.firstOrNull()?.at
        val far = center?.let { c -> spots.maxByOrNull { Geodesy.quick(c, it.at) }?.let { Feat(dayOf(it.last), Geodesy.distance(c, it.at), it.at) } }
        fun most(of: Map<LocalDate, Double>, least: Double) = of.maxByOrNull { it.value }?.takeIf { it.value >= least }?.let { Feat(it.key, it.value) }

        // A few steps between two doors are not a trip.
        val trips = journeys.filter { it.meters >= TRIP_M }
        var farthestTrip: Best? = null
        var earliest: Best? = null
        var latest: Best? = null
        var latestKey = -1
        val departures = IntArray(24)
        for (j in trips) {
            val start = Instant.ofEpochMilli(j.from).atZone(zone)
            if (j.meters > (farthestTrip?.value ?: 0.0)) farthestTrip = Best(start.toLocalDate(), j.meters, j.travel)
            if (j.meters < Year.OUT_M) continue
            departures[start.hour]++
            val early = start.hour * 60 + start.minute
            if (start.hour in 4..10 && early < (earliest?.value ?: Double.MAX_VALUE)) earliest = Best(start.toLocalDate(), early.toDouble(), j.travel)
            val end = Instant.ofEpochMilli(j.to).atZone(zone)
            val late = end.hour * 60 + end.minute
            // The evening goes on until five in the morning.
            val key = (late - 300 + 1440) % 1440
            if (key > latestKey) {
                latestKey = key
                latest = Best(end.toLocalDate(), late.toDouble(), j.travel)
            }
        }

        val sorted = days.toSortedMap()
        var streak: Streak? = null
        var run: Streak? = null
        for ((day, far) in sorted) {
            run = if (far < Year.OUT_M) null else run?.takeIf { it.first.plusDays(it.days.toLong()) == day }?.let { it.copy(days = it.days + 1) } ?: Streak(day, 1)
            if (run != null && run.days > (streak?.days ?: 0)) streak = run
        }

        val told = Year(
            year, sorted, Totals(meters.toMap(), seconds.toMap(), spots.size), spots, lines.values.sortedByDescending { it.times }, ways.toList(),
            longest = most(days, 1_000.0), walked = most(walks, 1_000.0), farthest = far?.takeIf { it.meters >= 5_000 }, home = center, ownHome = home != null,
            trips = trips.size, farthestTrip = farthestTrip?.takeIf { it.value >= 1_000 }, fastest = fastest?.takeIf { it.value >= 3 },
            // Under 200 m, the highest point is no summit.
            highest = highest?.takeIf { it.value >= 200 }, earliest = earliest, latest = latest,
            departures = departures.toList(), streak = streak?.takeIf { it.days >= 3 },
            longestWalk = longestWalk?.takeIf { it.value >= 2_000 }, longestRide = longestRide?.takeIf { it.value >= 5_000 },
        )
        if (!whole) return told
        return slept(told, spots).copy(usual = usual(spots))
    }

    /** The nights at home and away, when home is where the person sleeps. */
    private fun slept(told: Year, spots: List<Spot>): Year {
        val h = home?.takeIf { told.atHome != null } ?: return told
        val known = LinkedHashMap<LocalDate, Boolean>()
        for ((night, at) in nights.toSortedMap()) {
            val far = Geodesy.quick(at, h)
            // Between the two, it could be either: such a night is left out.
            if (far < Year.AT_HOME_M) known[night] = true else if (far >= AWAY_M) known[night] = false
        }
        fun place(at: LatLon) = spots.minByOrNull { Geodesy.quick(it.at, at) }?.at?.takeIf { Geodesy.quick(it, at) < NEAR_M } ?: at
        val away = known.filterValues { !it }.keys.associateWith { place(nights.getValue(it)) }
        // Nights in a row: an unknown one between two of them ends the run.
        val runs = ArrayList<MutableList<LocalDate>>()
        for (night in away.keys) if (runs.lastOrNull()?.last()?.plusDays(1) == night) runs.last() += night else runs += mutableListOf(night)
        val sojourn = runs.maxByOrNull { it.size }?.takeIf { it.size >= 2 }?.let { r -> Sojourn(r.first(), r.size, r.groupingBy { away.getValue(it) }.eachCount().maxBy { it.value }.key) }
        return told.copy(nights = known, elsewhere = away.values.groupingBy { it }.eachCount().map { Elsewhere(it.key, it.value) }.sortedByDescending { it.nights }, sojourn = sojourn)
    }

    /** The two places most trips were made between, and the trip as it is made most of the time. */
    private fun usual(spots: List<Spot>): Usual? {
        fun spot(p: LatLon): Int? {
            var found: Int? = null
            var near = NEAR_M
            for (i in spots.indices) Geodesy.quick(spots[i].at, p).let { if (it < near) { near = it; found = i } }
            return found
        }
        val between = HashMap<Pair<Int, Int>, MutableList<Journey>>()
        for (j in journeys) {
            if (j.meters < Year.OUT_M) continue
            val a = spot(j.start) ?: continue
            val b = spot(j.end) ?: continue
            if (a != b) between.getOrPut(minOf(a, b) to maxOf(a, b)) { ArrayList() } += j
        }
        val (ends, all) = between.entries.maxWithOrNull(compareBy<Map.Entry<Pair<Int, Int>, MutableList<Journey>>> { it.value.size }.thenBy { e -> e.value.sumOf { it.seconds } })?.toPair() ?: return null
        if (all.size < USUAL) return null
        val a = spots[ends.first].at
        val b = spots[ends.second].at
        // Drawn as it is made most of the time: the one that lasts as the middle one does, from the first place to the second.
        val there = all.filter { Geodesy.quick(it.start, a) < Geodesy.quick(it.start, b) }.ifEmpty { all }
        val shape = there.sortedBy { it.seconds }[there.size / 2].legs.flatten().let { if (it.size > 300) Journal.simplify(it, 30.0) else it }
        return Usual(a, b, all.size, all.sumOf { it.seconds }, all.groupingBy { it.travel }.eachCount().maxBy { it.value }.key, shape)
    }

    private companion object {
        const val SAME_PLACE_M = 100.0

        /** A trip is this long at least, and goes on over a halt this short. */
        const val TRIP_M = 200.0
        const val GOES_ON_MS = 120_000L

        /** A night this far from home is a night away; a trip ends at a place when it ends this near to it. */
        const val AWAY_M = 1_000.0
        const val NEAR_M = 150.0

        /** A trip made this often is a habit. */
        const val USUAL = 10

        /** Meters per second each way of going does not pass: 1,100 km/h by plane, 360 by train, 250 by car, 90 by bike. */
        val FASTEST = mapOf(Travel.Plane to 310.0, Travel.Transit to 100.0, Travel.Drive to 70.0, Travel.Cycle to 25.0, Travel.Run to 10.0, Travel.Walk to 4.0, Travel.Unknown to 0.0)
    }
}
