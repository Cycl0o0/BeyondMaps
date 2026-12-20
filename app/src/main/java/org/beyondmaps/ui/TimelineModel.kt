package org.beyondmaps.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.beyondmaps.R
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Journal
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.LineSign
import org.beyondmaps.core.Nearby
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.Trait
import org.beyondmaps.core.Travel
import org.beyondmaps.data.Role
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.history.Episode
import org.beyondmaps.history.Haunt
import org.beyondmaps.history.Trip
import org.beyondmaps.history.Visit
import org.beyondmaps.live.PositionService
import org.beyondmaps.map.Following
import org.beyondmaps.map.Trace
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth

// What the person can do with their own position and with the history: the part of AppModel that deals with them.

// ----- Where the person is -----

fun AppModel.openHere() {
    if (guidance.value != null || panel is HerePanel) return
    val p = HerePanel()
    push(p)
    map.follow(Following.Position)
    lookAround(p)
}

/** Asks what is at the person's position, again when they have moved on. */
internal fun AppModel.lookAround(p: HerePanel) {
    val fix = fix.value ?: return
    val now = System.currentTimeMillis()
    val fast = (fix.speed ?: 0.0) > 4
    val moved = p.at?.let { Geodesy.quick(it, fix.position) } ?: Double.MAX_VALUE
    if (moved < maxOf(20.0, (fix.accuracyM ?: 0.0) * 0.7) || (p.at != null && now - p.asked < if (fast) 15_000 else 8_000)) return
    p.at = fix.position
    p.asked = now
    p.looking = !fast
    val at = fix.position
    viewModelScope.launch {
        // On the road one service tells the street; at rest all of them do.
        attempt(10_000) { if (fast) graph.places.addressBy(at, Service.Mapbox)?.let(Found::of) else graph.places.address(at) }
            .onSuccess { if (it != null && p.at == at) { p.found = it; p.failure = null } }
            .onFailure { if (p.found == null) p.failure = it.failure }
    }
    if (!fast) viewModelScope.launch {
        if (moved > 60) p.info = null
        graph.points.at(at).collect { if (p.at == at && (!it.waiting || p.info?.waiting != false)) p.info = it }
    }
}

/** Goes to something listed around a point. */
fun AppModel.openAround(n: Nearby) {
    val at = n.at ?: return
    when (n.trait) {
        Trait.Stop -> openStop(n.name.orEmpty(), at, null, if (n.kind?.contains("tram") == true) Kind.Tram else if (n.kind?.contains("rail") == true) Kind.Rail else Kind.Bus)
        Trait.Place, Trait.Airport -> openFound(Found(Place(n.name.orEmpty(), at, if (n.trait == Trait.Airport) Kind.Airport else Kind.Place, null), emptyMap()))
        else -> map.goTo(at, 18.0)
    }
}

/** Remembers where the car or the bike is, or forgets it when asked again at the same place. */
fun AppModel.park(at: LatLon, where: String?) {
    val before = graph.saved.items.value.firstOrNull { it.role == Role.Parked }
    if (before != null && Geodesy.quick(before.position, at) < 30) {
        graph.saved.remove(before.id)
        message = graph.context.getString(R.string.parked_forgotten)
    } else {
        graph.saved.save(SavedPlace(name = graph.context.getString(R.string.parked), position = at, kind = Kind.Parking, role = Role.Parked, where = where))
        message = graph.context.getString(R.string.parked_kept)
    }
}

fun AppModel.keepHere(at: LatLon, found: Found?) {
    if (graph.saved.at(at) == null) graph.saved.save(SavedPlace(name = found?.best?.address?.line ?: graph.context.getString(R.string.dropped_pin), position = at, kind = Kind.Address, where = found?.best?.where))
    message = graph.context.getString(R.string.saved)
}

// ----- The history -----

fun AppModel.openTimeline(date: LocalDate = LocalDate.now()) {
    if (guidance.value != null) return
    val p = TimelinePanel(date)
    push(p)
    loadDay(p)
}

fun AppModel.showDay(p: TimelinePanel, date: LocalDate) {
    if (date.isAfter(LocalDate.now())) return
    p.date = date
    p.story = null
    p.moment = null
    loadDay(p)
}

internal fun AppModel.loadDay(p: TimelinePanel) {
    p.job?.cancel()
    p.job = viewModelScope.launch {
        graph.days.of(p.date).collect { story ->
            p.story = story
            if (p.framed != story.date && !story.empty && panel === p) {
                p.framed = story.date
                map.fit(story.episodes.flatMap { e -> if (e is Trip) e.stretch.shape else listOf((e as Visit).stretch.at) }, maxZoom = 15.5)
            }
        }
    }
}

/** What the map shows of the history: the whole day, with the part looked at standing out. */
internal fun trace(panel: Panel): Trace? {
    val (timeline, chosen) = when (panel) {
        is TimelinePanel -> panel to null
        is VisitPanel -> panel.timeline to panel.visit
        is TripPanel -> panel.timeline to panel.trip
        else -> return null
    }
    val episodes = timeline.story?.episodes ?: return Trace(emptyList(), emptyList())
    return Trace(
        ways = episodes.filterIsInstance<Trip>().map { t ->
            val travel = t.stretch.travel
            Trace.Way(t.stretch.shape, travel == Travel.Walk || travel == Travel.Run, travel != Travel.Unknown, t.line?.color, chosen != null && chosen.stretch.from != t.stretch.from)
        },
        spots = episodes.filterIsInstance<Visit>().map { it.stretch.at },
        moment = timeline.moment?.let { Journal.at(it, episodes.map(Episode::stretch)) },
    )
}

fun AppModel.openVisit(t: TimelinePanel, v: Visit) {
    val p = VisitPanel(t, v)
    push(p)
    map.goTo(v.stretch.at, 16.5)
    viewModelScope.launch { graph.points.at(v.stretch.at).collect { p.info = it } }
    viewModelScope.launch { p.address = attempt(10_000) { graph.places.address(v.stretch.at) }.getOrNull() }
}

/** The person's own place of this role around here: they may stay some way from where they keep it. */
private fun AppModel.own(role: Role?, at: LatLon): SavedPlace? = graph.saved.items.value.filter { it.role == role && Geodesy.quick(it.position, at) < 110 }.minByOrNull { Geodesy.quick(it.position, at) }

/** The card of a place once visited. */
fun AppModel.openVisited(v: Visit) {
    own(v.role, v.stretch.at)?.let { return openSaved(it) }
    if (v.name == null || v.kind.isAddress) dropPin(v.stretch.at, null) else openFound(Found(Place(v.name, v.stretch.at, v.kind, null), emptyMap()))
}

/** The person says where it was. */
fun AppModel.wasAt(p: VisitPanel, name: String, kind: Kind) {
    val where = p.address?.best?.address?.let { listOfNotNull(it.line, it.city).joinToString(", ") }?.ifEmpty { null } ?: p.visit.where
    val v = p.visit
    p.visit = v.copy(name = name, where = where, kind = kind, told = true)
    viewModelScope.launch {
        graph.days.rename(v, name, where, kind)
        loadDay(p.timeline)
    }
}

fun AppModel.openTrip(t: TimelinePanel, trip: Trip) {
    push(TripPanel(t, trip))
    map.fit(trip.stretch.shape)
}

/** The person says how they went. */
fun AppModel.wentBy(p: TripPanel, travel: Travel, line: LineSign?) {
    val trip = p.trip
    p.trip = trip.copy(stretch = trip.stretch.copy(travel = travel), line = line, told = true)
    viewModelScope.launch {
        graph.days.correct(trip, travel, line)
        loadDay(p.timeline)
    }
}

/** Looks for the tram, bus or train that runs where the trip went, at that time. */
fun AppModel.findLine(p: TripPanel) {
    val m = p.trip.stretch
    p.lines = Load.Busy
    viewModelScope.launch {
        p.lines = attempt(20_000) { graph.days.lines(m) }.fold({ found -> Load.Ready(found.filter { (_, along) -> along > 0.45 }.map { it.first }.take(4)) }, { Load.Failed(it.failure) })
    }
}

fun AppModel.erase(t: TimelinePanel, e: Episode) {
    back()
    viewModelScope.launch {
        graph.days.erase(e)
        loadDay(t)
    }
}

fun AppModel.eraseDay(p: TimelinePanel) {
    viewModelScope.launch {
        graph.days.erase(p.date)
        loadDay(p)
    }
}

// ----- Months -----

fun AppModel.openCalendar(t: TimelinePanel) {
    val p = CalendarPanel(t)
    push(p)
    showMonth(p, p.month)
}

fun AppModel.showMonth(p: CalendarPanel, month: YearMonth) {
    p.month = month
    p.story = null
    viewModelScope.launch {
        graph.days.month(month).collect { if (p.month == month) p.story = it }
    }
}

fun AppModel.pickDay(p: CalendarPanel, date: LocalDate) {
    back()
    showDay(p.timeline, date)
}

fun AppModel.openHaunt(h: Haunt) {
    own(h.role, h.at)?.let { return openSaved(it) }
    if (h.name == null || h.kind.isAddress) dropPin(h.at, null) else openFound(Found(Place(h.name, h.at, h.kind, null), emptyMap()))
}

// ----- How it is kept -----

fun AppModel.openHistorySettings() {
    val p = HistoryPanel()
    push(p)
    measure(p)
}

private fun AppModel.measure(p: HistoryPanel) {
    viewModelScope.launch { p.extent = graph.history.extent() }
}

fun AppModel.setHistory(on: Boolean) {
    graph.settings.change { it.copy(history = on) }
    PositionService.follow(graph.context)
}

fun AppModel.importHistory(p: HistoryPanel, uri: Uri) {
    p.busy = true
    viewModelScope.launch {
        val context: Context = graph.context
        message = try {
            val input = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) } ?: throw IOException("no content")
            val n = graph.days.import(input)
            if (n == 0) context.getString(R.string.history_import_empty) else context.resources.getQuantityString(R.plurals.history_imported, n, String.format(graph.locale, "%,d", n))
        } catch (e: IOException) {
            context.getString(R.string.history_import_failed)
        } catch (e: IllegalArgumentException) {
            context.getString(R.string.history_import_failed)
        }
        p.busy = false
        measure(p)
    }
}

fun AppModel.exportHistory(p: HistoryPanel, uri: Uri) {
    p.busy = true
    write(uri) { graph.days.exportAll(it) }.invokeOnCompletion { p.busy = false }
}

fun AppModel.exportDays(uri: Uri, from: LocalDate, to: LocalDate) {
    write(uri) { graph.days.export(it, from, to) }
}

private fun AppModel.write(uri: Uri, what: suspend (java.io.OutputStream) -> Unit) = viewModelScope.launch {
    message = graph.context.getString(
        try {
            (withContext(Dispatchers.IO) { graph.context.contentResolver.openOutputStream(uri, "wt") } ?: throw IOException("no content")).use { what(it) }
            R.string.exported
        } catch (e: IOException) {
            R.string.export_failed
        },
    )
}

fun AppModel.eraseHistory(p: HistoryPanel) {
    viewModelScope.launch {
        graph.history.eraseAll()
        measure(p)
        message = graph.context.getString(R.string.history_erased)
    }
}

fun AppModel.openDefaults() = push(DefaultPanel())
