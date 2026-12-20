package org.beyondmaps.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A recorded position. */
data class Mark(val time: Long, val at: LatLon, val accuracyM: Float? = null, val altitudeM: Float? = null, /** Meters per second, as the phone measured it. */ val speed: Float? = null)

/** How a trip was made. */
enum class Travel { Walk, Run, Cycle, Drive, Transit, Plane, /** Nothing was recorded between its two ends. */ Unknown }

/** A part of a day: at a place, or on the way. Times are milliseconds since 1970. */
sealed interface Stretch {
    val from: Long
    val to: Long
    val durationS: Double get() = (to - from) / 1000.0
}

data class Stay(override val from: Long, override val to: Long, val at: LatLon) : Stretch

data class Move(override val from: Long, override val to: Long, val line: List<Mark>, val travel: Travel) : Stretch {
    /** The line without the trembling of the positions. */
    val shape: List<LatLon> by lazy { Journal.simplify(line.map { it.at }, if (travel == Travel.Walk || travel == Travel.Run) 5.0 else 8.0) }
    val meters: Double by lazy { Geodesy.length(shape) }

    /** Meters per second, stops included. */
    val speed: Double get() = if (to > from) meters / durationS else 0.0

    /** The fastest it went for a few seconds at least: one wrong position does not count. */
    val topSpeed: Double by lazy { Journal.speeds(line).sorted().let { s -> if (s.isEmpty()) 0.0 else s[((s.size - 1) * 0.97).toInt()] } }
}

/** Reads recorded positions as a day is told: where one stayed, and how one went from one place to the next. */
object Journal {
    /** Staying is being within this distance of one point… */
    private const val STAY_M = 70.0

    /** …for this long. */
    private const val STAY_MS = 5 * 60_000L

    /** Out and back within this time is not leaving. */
    private const val EXCURSION_MS = 4 * 60_000L

    /** Two marks farther apart in time, and in space, leave the way between them unknown. */
    private const val GAP_MS = 12 * 60_000L
    private const val GAP_M = 400.0

    /** Faster than this is not walking. */
    private const val WALK = 2.3

    fun read(recorded: List<Mark>): List<Stretch> {
        val marks = clean(recorded)
        if (marks.size < 2) return emptyList()
        val stays = join(marks, stays(marks))
        val out = ArrayList<Stretch>()
        var next = 0
        for ((first, last, at) in stays) {
            if (first > next || (out.isEmpty() && first > 0)) out += moves(marks, max(0, next - if (out.isEmpty()) 0 else 1), first)
            else if (out.lastOrNull() is Stay) out += moves(marks, next - 1, first)
            out += Stay(marks[first].time, marks[last].time, at)
            next = last + 1
        }
        if (next < marks.size) out += moves(marks, max(0, next - if (stays.isEmpty()) 0 else 1), marks.lastIndex)
        return out.filter { it.to > it.from }
    }

    /** In order, once each, without the positions that cannot be. */
    internal fun clean(recorded: List<Mark>): List<Mark> {
        val sorted = recorded.sortedBy { it.time }.distinctBy { it.time }
        // A vague position is kept only when nothing better is near in time: in a station there may be no other.
        val good = sorted.filter { (it.accuracyM ?: 0f) <= 100 }
        val sharp = if (good.size == sorted.size) sorted else sorted.filter { m ->
            (m.accuracyM ?: 0f) <= 100 || good.binarySearchBy(m.time) { it.time }.let { at ->
                val next = -at - 1
                listOfNotNull(good.getOrNull(next - 1), good.getOrNull(next)).none { abs(it.time - m.time) < 8 * 60_000 }
            }
        }
        val out = ArrayList<Mark>(sharp.size)
        for ((i, m) in sharp.withIndex()) {
            val before = out.lastOrNull()
            val after = sharp.getOrNull(i + 1)
            if (before != null && after != null) {
                val there = Geodesy.quick(before.at, m.at)
                val back = Geodesy.quick(m.at, after.at)
                val direct = Geodesy.quick(before.at, after.at)
                // Far away and back at once: a reflection, or another app's wrong guess.
                if (there > 150 && back > 150 && direct < min(there, back) * 0.35 && there / max(1.0, (m.time - before.time) / 1000.0) > 12) continue
            }
            out += m
        }
        return out
    }

    private data class Span(val first: Int, val last: Int, val at: LatLon)

    /** How far from the place a position of one who stays may be: the vaguer, the farther. */
    private fun reach(m: Mark): Double = max(STAY_M, min(320.0, (m.accuracyM ?: 0f) * 1.2 + 30))

    private fun stays(marks: List<Mark>): List<Span> {
        val found = ArrayList<Span>()
        var i = 0
        while (i < marks.size) {
            var lat = marks[i].at.lat
            var lon = marks[i].at.lon
            var weight = weight(marks[i])
            var last = i
            var j = i + 1
            while (j < marks.size) {
                val center = LatLon(lat, lon)
                if (Geodesy.quick(center, marks[j].at) > reach(marks[j])) {
                    val back = (j until marks.size).takeWhile { marks[it].time - marks[last].time <= EXCURSION_MS }
                    if (back.any { Geodesy.quick(center, marks[it].at) > max(250.0, reach(marks[it]) + 120) }) break
                    j = back.firstOrNull { Geodesy.quick(center, marks[it].at) <= reach(marks[it]) } ?: break
                }
                val w = weight(marks[j])
                lat += (marks[j].at.lat - lat) * w / (weight + w)
                lon += (marks[j].at.lon - lon) * w / (weight + w)
                weight += w
                last = j
                j++
            }
            if (marks[last].time - marks[i].time >= STAY_MS) {
                // The way in and the way out are not part of it.
                val center = LatLon(lat, lon)
                fun out(k: Int) = Geodesy.quick(center, marks[k].at) > STAY_M * 0.4
                var first = i
                while (first < last && out(first) && marks[last].time - marks[first + 1].time >= STAY_MS && marks[first + 1].time - marks[first].time < 60_000) first++
                while (last > first && out(last) && marks[last - 1].time - marks[first].time >= STAY_MS && marks[last].time - marks[last - 1].time < 60_000) last--
                found += Span(first, last, center)
                i = last + 1
            } else i++
        }
        return found
    }

    /** An accurate position says more than a vague one. */
    private fun weight(m: Mark): Double = 1.0 / max(8.0, (m.accuracyM ?: 20f).toDouble())

    /** Two stays at one place with a few steps between them are one. */
    private fun join(marks: List<Mark>, spans: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        for (s in spans) {
            val before = out.lastOrNull()
            val between = before?.let { marks.subList(it.last, s.first + 1) }.orEmpty()
            // What is told apart depends on how well the place is known.
            val vague = before?.let { between.maxOf { it.accuracyM ?: 0f }.toDouble().coerceAtMost(250.0) } ?: 0.0
            if (before != null && Geodesy.quick(before.at, s.at) < max(110.0, vague) && between.all { Geodesy.quick(it.at, before.at) < max(220.0, vague * 2) } && (marks[s.first].time - marks[before.last].time < 15 * 60_000 || between.size <= 2)) {
                val a = (marks[before.last].time - marks[before.first].time).toDouble()
                val b = (marks[s.last].time - marks[s.first].time).toDouble()
                out[out.lastIndex] = Span(before.first, s.last, Geodesy.between(before.at, s.at, b / (a + b)))
            } else out += s
        }
        return out
    }

    /** Meters per second between marks, smoothed. */
    internal fun speeds(line: List<Mark>): List<Double> {
        if (line.size < 2) return emptyList()
        val raw = DoubleArray(line.size - 1) { k ->
            val i = k + 1
            val s = (line[i].time - line[i - 1].time) / 1000.0
            val way = if (s <= 0) 0.0 else Geodesy.quick(line[i - 1].at, line[i].at) / s
            // Over a few seconds the phone's own measure is the better one.
            val told = line[i].speed?.toDouble()
            if (told != null && s <= 20) (way + 2 * told) / 3 else way
        }
        // The middle one of three; at an end, the greater of two. A year is read through here: nothing is set aside for it.
        val last = raw.lastIndex
        return DoubleArray(raw.size) { i ->
            val b = raw[i]
            when {
                last == 0 -> b
                i == 0 -> max(b, raw[1])
                i == last -> max(raw[i - 1], b)
                else -> max(min(raw[i - 1], b), min(max(raw[i - 1], b), raw[i + 1]))
            }
        }.asList()
    }

    private class Run(var first: Int, var last: Int, var fast: Boolean)

    /** The trips between two marks: one for each way of travelling. */
    private fun moves(marks: List<Mark>, first: Int, last: Int): List<Move> {
        if (last <= first) return emptyList()
        val line = marks.subList(first, last + 1)
        if ((1 until line.size).sumOf { Geodesy.quick(line[it - 1].at, line[it].at) } < 60) return emptyList()
        val out = ArrayList<Move>()
        // What was not recorded is a part of its own.
        var start = 0
        for (i in 1 until line.size) {
            if (line[i].time - line[i - 1].time > GAP_MS && Geodesy.quick(line[i].at, line[i - 1].at) > GAP_M) {
                if (i - 1 > start) out += parts(line.subList(start, i))
                out += Move(line[i - 1].time, line[i].time, listOf(line[i - 1], line[i]), Travel.Unknown)
                start = i
            }
        }
        if (start < line.lastIndex) out += parts(line.subList(start, line.size))
        return out
    }

    private fun parts(line: List<Mark>): List<Move> {
        val v = speeds(line)
        val runs = ArrayList<Run>()
        for (i in v.indices) {
            val fast = v[i] > WALK
            if (runs.lastOrNull()?.fast == fast) runs.last().last = i + 1 else runs += Run(i, i + 1, fast)
        }
        fun time(r: Run) = (line[r.last].time - line[r.first].time) / 1000.0
        fun way(r: Run) = (r.first until r.last).sumOf { Geodesy.quick(line[it].at, line[it + 1].at) }
        fun merge() {
            var i = 1
            while (i < runs.size) {
                if (runs[i].fast == runs[i - 1].fast) {
                    runs[i - 1].last = runs[i].last
                    runs.removeAt(i)
                } else i++
            }
        }
        fun real(r: Run) = r.fast && time(r) >= 45 && way(r) >= 180
        // A halt next to a real ride is a stop or a red light; a burst that goes nowhere is a wrong position.
        runs.forEachIndexed { i, r -> if (!r.fast && i > 0 && i < runs.lastIndex && time(r) < 210 && way(r) < 140 && (real(runs[i - 1]) || real(runs[i + 1]))) r.fast = true }
        merge()
        runs.forEach { if (it.fast && !real(it)) it.fast = false }
        merge()
        // A few steps to the door are not a walk.
        if (runs.size > 1 && !runs.first().fast && way(runs.first()) < 90) runs.first().fast = true
        if (runs.size > 1 && !runs.last().fast && way(runs.last()) < 90) runs.last().fast = true
        merge()
        return runs.map { r ->
            val part = line.subList(r.first, r.last + 1)
            Move(part.first().time, part.last().time, part, if (r.fast) vehicle(part) else Travel.Walk)
        }
    }

    /** What went that fast. A tram and a car look alike: the person says which, once. */
    private fun vehicle(line: List<Mark>): Travel {
        val moving = speeds(line).filter { it > 0.8 }.sorted()
        if (moving.isEmpty()) return Travel.Walk
        val usual = moving[moving.size / 2]
        val top = moving[((moving.size - 1) * 0.95).toInt()]
        return when {
            // The fastest trains run at 320 km/h, and no car at 210.
            top > 105 -> Travel.Plane
            top > 58 -> Travel.Transit
            top > 9.8 -> Travel.Drive
            usual < 3.6 && top < 5.2 -> Travel.Run
            else -> Travel.Cycle
        }
    }

    /** The points of a line that matter: the others are within [by] meters of it (Douglas and Peucker). */
    internal fun simplify(line: List<LatLon>, by: Double): List<LatLon> {
        if (line.size < 3) return line
        val keep = BooleanArray(line.size)
        keep[0] = true
        keep[line.lastIndex] = true
        val work = ArrayDeque<IntArray>()
        work.addLast(intArrayOf(0, line.lastIndex))
        while (work.isNotEmpty()) {
            val (a, b) = work.removeLast()
            var far = -1
            var most = by
            for (i in a + 1 until b) {
                val d = Geodesy.project(line[i], line[a], line[b]).second
                if (d > most) {
                    most = d
                    far = i
                }
            }
            if (far > 0) {
                keep[far] = true
                work.addLast(intArrayOf(a, far))
                work.addLast(intArrayOf(far, b))
            }
        }
        return line.filterIndexed { i, _ -> keep[i] }
    }

    /** How much of a way runs along a line, from 0 to 1. */
    fun along(way: List<LatLon>, line: List<LatLon>, within: Double = 70.0): Double {
        if (way.size < 2 || line.size < 2) return 0.0
        val total = Geodesy.length(way)
        val samples = (0..60).map { k -> pointAt(way, total * k / 60) }
        return samples.count { p -> (1 until line.size).any { Geodesy.project(p, line[it - 1], line[it]).second <= within } } / samples.size.toDouble()
    }

    /** The share of [stops] where a trip slowed down to a halt: a car does not halt at each stop of a bus. */
    fun halts(line: List<Mark>, stops: List<LatLon>): Double {
        if (stops.isEmpty()) return 0.0
        val v = speeds(line)
        val slow = v.indices.filter { v[it] < 2.0 }.map { line[it + 1].at }
        return stops.count { s -> slow.any { Geodesy.quick(it, s) < 60 } } / stops.size.toDouble()
    }

    private fun pointAt(line: List<LatLon>, meters: Double): LatLon {
        var left = meters
        for (i in 1 until line.size) {
            val d = Geodesy.quick(line[i - 1], line[i])
            if (left <= d) return Geodesy.between(line[i - 1], line[i], if (d == 0.0) 0.0 else left / d)
            left -= d
        }
        return line.last()
    }

    /** The part of [stretches] that falls on [day], cut at midnight. */
    fun on(day: LocalDate, zone: ZoneId, stretches: List<Stretch>): List<Stretch> {
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return stretches.filter { it.to > start && it.from < end }.mapNotNull { s ->
            when (s) {
                is Stay -> s.copy(from = max(s.from, start), to = min(s.to, end))
                is Move -> if (s.from >= start && s.to <= end) s else s.line.filter { it.time in start..end }.takeIf { it.size >= 2 }?.let { Move(it.first().time, it.last().time, it, s.travel) }
            }
        }
    }

    /** Where one was at [time]: the position between the two marks around it. */
    fun at(time: Long, stretches: List<Stretch>): LatLon? {
        val s = stretches.firstOrNull { time in it.from..it.to } ?: return null
        if (s is Stay) return s.at
        val line = (s as Move).line
        val i = line.binarySearchBy(time) { it.time }
        if (i >= 0) return line[i].at
        val next = -i - 1
        if (next <= 0 || next >= line.size) return line[next.coerceIn(0, line.lastIndex)].at
        val (a, b) = line[next - 1] to line[next]
        return Geodesy.between(a.at, b.at, (time - a.time).toDouble() / (b.time - a.time))
    }
}

/** What the days add up to. */
data class Totals(val meters: Map<Travel, Double>, val seconds: Map<Travel, Double>, val places: Int) {
    val allMeters: Double get() = meters.values.sum()
    val allSeconds: Double get() = seconds.values.sum()

    companion object {
        fun of(stretches: List<Stretch>): Totals {
            val moves = stretches.filterIsInstance<Move>()
            val centers = ArrayList<LatLon>()
            for (s in stretches) if (s is Stay && centers.none { Geodesy.quick(it, s.at) < 100 }) centers += s.at
            return Totals(
                moves.groupBy { it.travel }.mapValues { (_, l) -> l.sumOf { it.meters } },
                moves.groupBy { it.travel }.mapValues { (_, l) -> l.sumOf { it.durationS } },
                centers.size,
            )
        }
    }
}
