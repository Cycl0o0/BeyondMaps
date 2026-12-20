package org.beyondmaps.history

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.beyondmaps.Graph
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Journal
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.LineSign
import org.beyondmaps.core.Mark
import org.beyondmaps.core.Move
import org.beyondmaps.core.Remark
import org.beyondmaps.core.Stay
import org.beyondmaps.core.Stretch
import org.beyondmaps.core.TimelineFile
import org.beyondmaps.core.Totals
import org.beyondmaps.core.Travel
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Year
import org.beyondmaps.core.YearBook
import org.beyondmaps.data.Known
import org.beyondmaps.data.Role
import org.beyondmaps.data.RouteRequest
import org.beyondmaps.data.Timing
import org.beyondmaps.data.attempt
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A stretch of a day with what is known of it. */
sealed interface Episode {
    val stretch: Stretch
}

data class Visit(
    override val stretch: Stay,
    val name: String?,
    val where: String? = null,
    val kind: Kind = Kind.Address,
    /** It is one of the person's own places. */
    val role: Role? = null,
    /** The person said so, in the app. */
    val told: Boolean = false,
) : Episode

data class Trip(override val stretch: Move, /** The line taken, once known. */ val line: LineSign? = null, val told: Boolean = false) : Episode

data class DayStory(val date: LocalDate, val episodes: List<Episode>, val totals: Totals, /** Nothing at all was recorded. */ val empty: Boolean)

/** A place and how often one went there. */
data class Haunt(val at: LatLon, val name: String?, val kind: Kind, val role: Role?, val times: Int, val seconds: Double, val last: LocalDate)

data class MonthStory(val month: YearMonth, /** Meters travelled, by day. */ val days: Map<LocalDate, Double>, val totals: Totals, val haunts: List<Haunt>)

/** A year told: what it adds up to, and the names of its places as they are found. */
data class YearStory(
    val year: Year,
    /** How much of it has been read, from 0 to 1; null once all of it is told. */
    val read: Float?,
    val haunts: List<Haunt> = emptyList(),
    /** The towns one stayed in, those with the most time first. */
    val towns: List<String> = emptyList(),
    /** The town farthest from home. */
    val far: String? = null,
    /** The towns of the nights away, and how many nights in each, the one with the most first. */
    val away: List<Pair<String, Int>> = emptyList(),
    /** The town of the longest stay away. */
    val sojourn: String? = null,
    /** What the two ends of the trip of the year are called. */
    val usual: Pair<String, String>? = null,
)

/** Tells days, months and years from the recorded positions. */
class Days(private val graph: Graph) {
    private val history get() = graph.history
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private fun bounds(day: LocalDate): Pair<Long, Long> = day.atStartOfDay(zone).toInstant().toEpochMilli() to day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /** A day at once, then again as its places get their names. */
    fun of(date: LocalDate): Flow<DayStory> = flow {
        val (start, end) = bounds(date)
        // Nights run over midnight: a little more than the day is read.
        val marks = history.marks(start - 14 * HOUR, end + 14 * HOUR)
        val remarks = history.remarks(start, end)
        val stretches = withContext(Dispatchers.Default) { Journal.on(date, zone, Journal.read(withLast(marks, end))) }
        var episodes = stretches.map { s -> if (s is Stay) visit(s, remarks) else trip(s as Move, remarks) }
        fun story() = DayStory(date, episodes, Totals.of(episodes.map { it.stretch }), episodes.isEmpty())
        emit(story())
        if (!graph.settings.state.value.historyNames) return@flow
        for ((i, e) in episodes.withIndex()) {
            if (e !is Visit || e.name != null) continue
            val found = name(e.stretch.at) ?: continue
            episodes = episodes.toMutableList().also { it[i] = e.copy(name = found.name, where = found.where, kind = found.kind) }
            emit(story())
        }
        for ((i, e) in episodes.withIndex()) {
            if (e !is Trip || e.told || e.stretch.to > System.currentTimeMillis() - 10 * 60_000) continue
            val ride = ridden(e.stretch) ?: continue
            episodes = episodes.toMutableList().also { it[i] = ride }
            emit(story())
        }
    }

    /** Trips already looked up since the app started. */
    private val asked = HashSet<Long>()

    /**
     * The tram, the bus or the train a trip was made with, when one runs along it at that time and the trip halted at its
     * stops. Asked once for each trip.
     */
    private suspend fun ridden(m: Move): Trip? {
        if (m.travel != Travel.Drive && m.travel != Travel.Cycle || m.meters < 700 || !asked.add(m.from)) return null
        val (leg, along) = attempt(20_000) { lines(m) }.getOrNull()?.firstOrNull() ?: return null
        val late = abs(leg.departure.toEpochMilli() - m.from) / 60_000
        if (along < 0.75 || late > 8 || leg.stops.size < 2 || Journal.halts(m.line, leg.stops.map { it.position }) < 0.5) return null
        val sign = LineSign(leg.line!!, leg.color, leg.textColor)
        history.remark(listOf(Remark(m.from, m.to, travel = Travel.Transit, line = sign)), own = false)
        return Trip(m.copy(travel = Travel.Transit), sign, told = true)
    }

    /** The lines that run along a trip at its time, the best match first, with how much of it they follow. */
    suspend fun lines(m: Move): List<Pair<Leg, Double>> {
        val start = Instant.ofEpochMilli(m.from - 4 * 60_000)
        val routes = graph.transit.plan(RouteRequest(stops = listOf(m.line.first().at, m.line.last().at), mode = TravelMode.Transit, timing = Timing.DepartAt(start), language = graph.language()))
        return withContext(Dispatchers.Default) {
            routes.flatMap { it.legs }.filter { !it.isWalk && it.line != null }.map { it to Journal.along(m.shape, it.geometry) }
                // On the same tracks, the vehicle whose time is nearest.
                .sortedByDescending { (leg, along) -> along - abs(leg.departure.toEpochMilli() - m.from) / 60_000.0 * 0.01 }
                .distinctBy { (leg, _) -> leg.line to leg.from.name }
        }
    }

    /** Today goes on: what was last recorded still holds. */
    private fun withLast(marks: List<Mark>, end: Long): List<Mark> {
        val last = marks.lastOrNull() ?: return marks
        val now = System.currentTimeMillis()
        return if (graph.settings.state.value.history && graph.recorder.state.value.on && now < end && now - last.time in 1..25 * 60_000) marks + last.copy(time = now) else marks
    }

    private fun overlap(r: Remark, s: Stretch): Double = (min(r.to, s.to) - max(r.from, s.from)).coerceAtLeast(0) / min(r.to - r.from, s.to - s.from).coerceAtLeast(1).toDouble()

    private suspend fun visit(s: Stay, remarks: List<Remark>): Visit {
        val said = remarks.filter { it.name != null && overlap(it, s) > 0.5 && (it.at == null || Geodesy.quick(it.at, s.at) < 200) }.maxByOrNull { overlap(it, s) }
        if (said != null) return Visit(s, said.name, said.where, said.kind ?: Kind.Place, told = true)
        mine(s.at)?.let { return it.copy(stretch = s) }
        history.called(s.at)?.let { return Visit(s, it.name, it.where, it.kind ?: Kind.Place, told = true) }
        return history.known(s.at)?.let { Visit(s, it.name, it.where, it.kind) } ?: Visit(s, null)
    }

    /** One of the places the person keeps, when this is it. */
    private fun mine(at: LatLon): Visit? = graph.saved.items.value.filter { it.role != Role.Parked && Geodesy.quick(it.position, at) < if (it.role == Role.Favorite) 70 else 110 }.minByOrNull { Geodesy.quick(it.position, at) }
        ?.let { Visit(Stay(0, 0, at), it.name, it.where, it.kind, it.role) }

    private suspend fun trip(m: Move, remarks: List<Remark>): Trip {
        val said = remarks.filter { it.travel != null && overlap(it, m) > 0.5 }.maxByOrNull { overlap(it, m) } ?: if (m.travel == Travel.Drive || m.travel == Travel.Cycle) history.habit(m.line.first().at, m.line.last().at) else null
        return if (said == null) Trip(m) else Trip(m.copy(travel = said.travel!!), said.line, told = true)
    }

    /** What is at a spot: kept from before, or asked to one service. */
    private suspend fun name(at: LatLon): Known? {
        history.known(at)?.let { return it }
        val place = attempt(8_000) { graph.places.addressBy(at) }.getOrNull() ?: return null
        val found = Known(at, if (place.kind == Kind.Area) place.name else place.address.line ?: place.name, place.address.town, Kind.Address)
        history.learn(found)
        return found
    }

    /** A month, then again as its places get their names. */
    fun month(month: YearMonth): Flow<MonthStory> = flow {
        var story = read(month)
        emit(story)
        if (!graph.settings.state.value.historyNames) return@flow
        for ((i, h) in story.haunts.take(NAMED).withIndex()) {
            if (h.name != null) continue
            val found = name(h.at) ?: continue
            story = story.copy(haunts = story.haunts.toMutableList().also { it[i] = h.copy(name = found.name, kind = found.kind) })
            emit(story)
        }
    }

    /** A month as it was recorded: its days, with their trips as the person told them, and its stays, nights whole. */
    private class Pages(val days: Map<LocalDate, List<Episode>>, val stays: List<Stay>, val remarks: List<Remark>)

    private suspend fun pages(month: YearMonth): Pages {
        val start = bounds(month.atDay(1)).first
        val end = bounds(month.atEndOfMonth()).second
        val marks = history.marks(start - 14 * HOUR, end + 14 * HOUR)
        if (marks.isEmpty()) return Pages(emptyMap(), emptyList(), emptyList())
        val remarks = history.remarks(start, end)
        // Away from the screen's own work: a month is thousands of positions.
        return withContext(Dispatchers.Default) {
            val stretches = Journal.read(withLast(marks, end))
            val days = LinkedHashMap<LocalDate, List<Episode>>()
            for (d in 1..month.lengthOfMonth()) {
                val date = month.atDay(d)
                val own = Journal.on(date, zone, stretches)
                if (own.isNotEmpty()) days[date] = own.map { s -> if (s is Move) trip(s, remarks) else Visit(s as Stay, null) }
            }
            Pages(days, stretches.filterIsInstance<Stay>().filter { it.to > start && it.from < end }, remarks)
        }
    }

    private suspend fun read(month: YearMonth): MonthStory {
        val pages = pages(month)
        val all = pages.days.values.flatten().map { it.stretch }
        val groups = ArrayList<MutableList<Stay>>()
        for (s in pages.stays) (groups.firstOrNull { Geodesy.quick(it[0].at, s.at) < 100 } ?: ArrayList<Stay>().also { groups += it }) += s
        val haunts = groups.map { g ->
            val longest = g.maxBy { it.durationS }
            val v = visit(longest, pages.remarks)
            Haunt(longest.at, v.name, v.kind, v.role, g.size, g.sumOf { it.durationS }, dayOf(g.maxOf { it.to }))
        }.sortedByDescending { it.seconds }
        return MonthStory(month, pages.days.mapValues { (_, l) -> l.sumOf { e -> (e.stretch as? Move)?.meters ?: 0.0 } }, Totals.of(all), haunts)
    }

    // ----- A year -----

    private var told: Triple<Long, Long, YearStory>? = null

    /** The years something was recorded in. */
    suspend fun years(): IntRange? = history.extent()?.let { (first, last, _) -> dayOf(first).year..dayOf(last).year }

    /** A year, month after month as they are read; then again as its places get their names. */
    fun year(year: Int): Flow<YearStory> = flow {
        // Told a moment ago: the same still holds, unless the person said something since.
        told?.let { (said, at, story) ->
            if (story.year.year == year && said == history.said && System.currentTimeMillis() - at < 10 * 60_000) return@flow emit(story)
        }
        val said = history.said
        val home = graph.saved.items.value.firstOrNull { it.role == Role.Home }?.position
        val book = YearBook(year, home, zone)
        val today = LocalDate.now()
        val months = if (year == today.year) today.monthValue else 12
        var story = YearStory(book.close(::dayOf), 0f)
        emit(story)
        // A few months at once, each read on its own; then told in their order.
        for (some in (1..months).chunked(AT_ONCE)) {
            val read = coroutineScope { some.map { m -> async { pages(YearMonth.of(year, m)) } }.awaitAll() }
            for ((k, m) in some.withIndex()) {
                withContext(Dispatchers.Default) {
                    for ((date, episodes) in read[k].days) book.day(date, episodes.filterIsInstance<Trip>().map { it.stretch to it.line })
                    // A night over the end of a month was read with both: it is counted with the one it ends in.
                    for (s in read[k].stays) if (dayOf(s.to).let { it.year == year && it.monthValue == m }) book.stay(s)
                    story = YearStory(book.close(::dayOf, whole = m == months), m.toFloat() / months)
                }
                emit(story)
            }
        }
        val y = story.year
        val spots = y.spots
        story = story.copy(haunts = spots.take(NAMED).map { s -> visit(Stay(0, 0, s.at), emptyList()).let { v -> Haunt(s.at, v.name, v.kind, v.role, s.times, s.seconds, dayOf(s.last)) } })
        emit(story)
        val ask = graph.settings.state.value.historyNames
        if (ask) {
            val unnamed = story.haunts.withIndex().filter { it.value.name == null }
            val found = names(unnamed.map { it.value.at })
            story = story.copy(haunts = story.haunts.toMutableList().also { all -> unnamed.forEachIndexed { k, (i, h) -> found[k]?.let { all[i] = h.copy(name = it.name, kind = it.kind) } } })
            emit(story)
            // One question for each stretch of country, those where one spent the most time first.
            val cells = spots.groupBy { (it.at.lat * 25).toInt() to (it.at.lon * 18).toInt() }.values.sortedByDescending { some -> some.sumOf { it.seconds } }.take(TOWNS)
            val towns = LinkedHashMap<String, Double>()
            names(cells.map { it[0].at }).forEachIndexed { k, known -> known?.where?.let(::townOf)?.let { town -> towns.merge(town, cells[k].sumOf { it.seconds }, Double::plus) } }
            story = story.copy(towns = towns.entries.sortedByDescending { it.value }.map { it.key })
            emit(story)
        }
        y.farthest?.at?.let { at -> town(at, ask)?.let { story = story.copy(far = it) } }
        // The nights away, by town: two places of one town are one line.
        val nights = LinkedHashMap<String, Int>()
        for (e in y.elsewhere.take(AWAY)) town(e.at, ask)?.let { nights.merge(it, e.nights, Int::plus) }
        story = story.copy(away = nights.entries.sortedByDescending { it.value }.map { it.key to it.value }, sojourn = y.sojourn?.let { town(it.at, ask) })
        y.usual?.let { u ->
            val a = called(u.a, ask)
            val b = called(u.b, ask)
            if (a != null && b != null) story = story.copy(usual = a to b)
        }
        story = story.copy(read = null)
        told = Triple(said, System.currentTimeMillis(), story)
        emit(story)
    }

    private fun dayOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

    /** What is at many spots, a few questions at a time. */
    private suspend fun names(spots: List<LatLon>): List<Known?> = coroutineScope {
        val few = Semaphore(4)
        spots.map { at -> async { few.withPermit { name(at) } } }.awaitAll()
    }

    /** The town of a spot: kept from before, or asked for when it may be. */
    private suspend fun town(at: LatLon, ask: Boolean): String? = (history.known(at) ?: if (ask) name(at) else null)?.where?.let(::townOf)

    /** What a spot is called: by the person, or else its address. */
    private suspend fun called(at: LatLon, ask: Boolean): String? = visit(Stay(0, 0, at), emptyList()).name ?: if (ask) name(at)?.name else null

    // ----- What the person says -----

    suspend fun rename(v: Visit, name: String, where: String?, kind: Kind) = history.remark(listOf(Remark(v.stretch.from, v.stretch.to, v.stretch.at, name, where, kind)), own = true)

    suspend fun correct(t: Trip, travel: Travel, line: LineSign? = null) = history.remark(listOf(Remark(t.stretch.from, t.stretch.to, travel = travel, line = line)), own = true)

    /** Erases an episode: the positions of a visit, or of the way between two. */
    suspend fun erase(e: Episode) = if (e is Visit) history.erase(e.stretch.from, e.stretch.to) else history.erase(e.stretch.from + 1, e.stretch.to - 1)

    suspend fun erase(date: LocalDate) = bounds(date).let { (a, b) -> history.erase(a, b - 1) }

    // ----- Files -----

    /** Adds what a file holds; returns how many positions. */
    suspend fun import(input: InputStream): Int = withContext(Dispatchers.IO) {
        var count = 0
        input.reader().buffered(1 shl 16).use { reader ->
            TimelineFile.read(reader) { batch ->
                // Read piece by piece, written piece by piece: the file may be larger than the memory.
                runBlocking {
                    if (batch.marks.isNotEmpty()) history.add(batch.marks)
                    if (batch.remarks.isNotEmpty()) history.remark(batch.remarks, own = false)
                }
                count += batch.marks.size
            }
        }
        count
    }

    /** Writes [from]..[to] as GPX, day by day. */
    suspend fun export(output: OutputStream, from: LocalDate, to: LocalDate) = withContext(Dispatchers.IO) {
        TimelineFile.GpxWriter(output.bufferedWriter()).use { gpx ->
            for (r in history.remarks(bounds(from).first, bounds(to).second)) (r.at ?: history.marks(r.from, r.to).firstOrNull()?.at)?.let { gpx.remark(r, it) }
            var day = from
            while (!day.isAfter(to)) {
                val (a, b) = bounds(day)
                history.marks(a, b - 1).takeIf { it.isNotEmpty() }?.let { gpx.track(String.format(Locale.ROOT, "%s", day), it) }
                day = day.plusDays(1)
            }
        }
    }

    suspend fun exportAll(output: OutputStream) {
        val (first, last, _) = history.extent() ?: Triple(System.currentTimeMillis(), System.currentTimeMillis(), 0L)
        export(output, Instant.ofEpochMilli(first).atZone(zone).toLocalDate(), Instant.ofEpochMilli(last).atZone(zone).toLocalDate())
    }

    private companion object {
        const val HOUR = 3_600_000L

        /** The places of a month or of a year shown, and named. */
        const val NAMED = 12

        /** The towns of a year asked for. */
        const val TOWNS = 40

        /** The places of the nights away whose town is asked for. */
        const val AWAY = 8

        /** The months of a year read at the same time: more would hold too many positions at once. */
        const val AT_ONCE = 3

        /** `69003 Lyon`, `1100-148 Lisboa`: the town without its code. */
        fun townOf(where: String): String? = where.replace(Regex("^(?:\\S*\\d\\S*\\s+)+"), "").trim().ifEmpty { null }
    }
}
