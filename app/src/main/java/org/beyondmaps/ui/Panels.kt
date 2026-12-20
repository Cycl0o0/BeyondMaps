package org.beyondmaps.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Category
import org.beyondmaps.core.Departure
import org.beyondmaps.core.Found
import org.beyondmaps.core.Incident
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Outlook
import org.beyondmaps.core.Rental
import org.beyondmaps.core.Route
import org.beyondmaps.core.Service
import org.beyondmaps.core.Suggestion
import org.beyondmaps.core.Told
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.WeatherDay
import org.beyondmaps.core.WeatherHour
import org.beyondmaps.core.WeatherNow
import org.beyondmaps.core.WeatherPlace
import org.beyondmaps.data.Critic
import org.beyondmaps.data.Door
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Opinion
import org.beyondmaps.data.PlaceExtras
import org.beyondmaps.data.PointInfo
import org.beyondmaps.data.Profile
import org.beyondmaps.data.Reach
import org.beyondmaps.data.Review
import org.beyondmaps.data.Role
import org.beyondmaps.data.SearchResult
import org.beyondmaps.data.Taken
import org.beyondmaps.data.Timing
import org.beyondmaps.history.DayStory
import org.beyondmaps.history.MonthStory
import org.beyondmaps.history.Trip
import org.beyondmaps.history.Visit
import org.beyondmaps.history.YearStory
import org.beyondmaps.live.PairCode
import java.time.LocalDate
import java.time.YearMonth

/** Something asked for over the network. */
sealed interface Load<out T> {
    data object Busy : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val failure: Failure) : Load<Nothing>
}

val <T> Load<T>?.value: T? get() = (this as? Load.Ready<T>)?.value

/** What the card shows. Each holds its own state, so that going back finds it as it was left. */
@Stable
sealed class Panel(val detent: Detent)

/** The departures of one stop, line by line. */
data class Board(val stop: String, val position: LatLon, val stopId: String?, val lines: List<LineBoard>)

data class LineBoard(val line: String?, val kind: Kind?, val color: Int?, val textColor: Int?, val headsign: String?, val next: List<Departure>, /** What its network says of it. */ val told: List<Told> = emptyList())

class HomePanel : Panel(Detent.Half) {
    var board by mutableStateOf<Load<Board?>?>(null)

    /** When the board was answered. */
    var asked by mutableStateOf<Long?>(null)

    /** Seconds to each kept place, by its id. */
    val times = mutableStateMapOf<String, Double>()

    /** The shared vehicles around, and when they were answered. */
    var rentals by mutableStateOf<Load<List<Rental>>?>(null)
    var rentalsAsked by mutableStateOf<Long?>(null)
}

sealed interface Purpose {
    data object Find : Purpose
    data class Stop(val directions: DirectionsPanel, val index: Int) : Purpose
    data class Keep(val role: Role) : Purpose
}

class SearchPanel(val purpose: Purpose) : Panel(Detent.Full) {
    var text by mutableStateOf("")
    var suggestions by mutableStateOf<List<Suggestion>>(emptyList())
    var busy by mutableStateOf(false)
    var failure by mutableStateOf<Failure?>(null)
}

sealed interface Query {
    data class Text(val text: String) : Query
    data class Of(val category: Category) : Query
}

class ResultsPanel(val query: Query, val purpose: Purpose) : Panel(Detent.Half) {
    var result by mutableStateOf<SearchResult?>(null)
    var openNow by mutableStateOf(false)

    /** The map was moved since: the same search can be asked for here. */
    var moved by mutableStateOf(false)
}

class PlacePanel(found: Found, val pinned: Boolean = false, /** A fountain, a bench: called what it is. */ val nameless: Boolean = false) : Panel(Detent.Half) {
    var found by mutableStateOf(found)

    /** The other services are being asked about it; those that have answered. */
    var checking by mutableStateOf(true)
    var heard by mutableStateOf(emptySet<Service>())
    var extras by mutableStateOf<PlaceExtras?>(null)
    var elevation by mutableStateOf<Double?>(null)

    /** For a point rather than a place: what is at and around it. */
    var info by mutableStateOf<PointInfo?>(null)

    /** How long it takes to get there, and how: on foot when it is near, else the way last used. */
    var eta by mutableStateOf<Pair<TravelMode, Double>?>(null)
    var failure by mutableStateOf<Failure?>(null)

    /** What the visitors of each review site think, and what they wrote. A site that does not cover the place is absent. */
    val opinions = mutableStateMapOf<Critic, Load<Opinion?>>()
    val reviews = mutableStateMapOf<Critic, List<Review>>()

    /** The sites that could not be read, and why. */
    val unread = mutableStateMapOf<Critic, Failure>()

    /** One rating for all the sites, each weighing as much as it has visitors; and how many they are. */
    val rating: Pair<Double, Int>? get() {
        val rated = opinions.values.mapNotNull { it.value }.filter { it.rating != null && it.count > 0 }
        val count = rated.sumOf { it.count }
        return if (count == 0) null else rated.sumOf { it.rating!! * it.count } / count to count
    }
}

/** Who says what about a place. */
class SourcesPanel(val place: PlacePanel) : Panel(Detent.Full)

class StopPanel(val name: String, val position: LatLon, val stopId: String?, val kind: Kind) : Panel(Detent.Half) {
    var departures by mutableStateOf<Load<List<Departure>>>(Load.Busy)

    /** When they were answered. */
    var asked by mutableStateOf<Long?>(null)
}

/** One vehicle's run, stop by stop. */
class RunPanel(val departure: Departure) : Panel(Detent.Half) {
    var run by mutableStateOf<Load<Leg>>(Load.Busy)

    /** When it was answered. */
    var asked by mutableStateOf<Long?>(null)
}

/** What the network says of a line. */
class AlertsPanel(val line: String?, val kind: Kind?, val color: Int?, val textColor: Int?, val headsign: String?, val told: List<Told>) : Panel(Detent.Half)

/** The shared bikes, scooters and cars around a point, the nearest first. */
class RentalsPanel(val around: LatLon) : Panel(Detent.Half) {
    var rentals by mutableStateOf<Load<List<Rental>>>(Load.Busy)

    /** When they were answered. */
    var asked by mutableStateOf<Long?>(null)
}

/** A station, or vehicles left in the street. */
class RentalPanel(val rental: Rental, /** When it was answered. */ val asked: Long?) : Panel(Detent.Half)

/** What a trip emits, way by way, and how it is counted. */
class EmissionsPanel(val directions: DirectionsPanel) : Panel(Detent.Half)

/** What the assistant found with a tool, shown as the app shows it: rows to open, and marks on the map. */
sealed interface Finding {
    data class Places(val list: List<Found>) : Finding
    data class Routes(val list: List<Route>, val from: RouteStop, val to: RouteStop, val mode: TravelMode) : Finding
    data class Lines(val board: Board) : Finding
    data class Rentals(val list: List<Rental>) : Finding
    data class Day(val date: LocalDate) : Finding
    data class Year(val year: Int) : Finding

    /** The weather of a place. It is shown to the person and stays in the app: the assistant is not given it. */
    data class Sky(val at: LatLon, val glance: Glance) : Finding
}

/** One thing said in a conversation with the assistant. */
@Stable
sealed interface Said {
    class Question(val text: String) : Said

    /** Written while it comes. */
    class Answer : Said {
        var text by mutableStateOf("")
    }

    /** A tool of the app the assistant used: what it asked, and what came of it. */
    class Use(val tool: String, val label: String, /** What was asked, as the person may read it. */ val asked: String) : Said {
        var done by mutableStateOf(false)
        var told by mutableStateOf<String?>(null)
        var failure by mutableStateOf<Failure?>(null)
        var shown by mutableStateOf<Finding?>(null)
    }

    /** The assistant would read the history: the person says yes or no, once for the conversation. */
    class Leave(val label: String, internal val answer: kotlinx.coroutines.CompletableDeferred<Boolean>) : Said {
        var given by mutableStateOf<Boolean?>(null)
    }

    class Problem(val failure: Failure) : Said
}

/** A conversation with the assistant, Grok: the person asks, it uses the app's tools, and the map shows what it found. */
class AskPanel : Panel(Detent.Full) {
    val said = mutableStateListOf<Said>()
    var text by mutableStateOf("")
    var busy by mutableStateOf(false)

    /** The history may be read in this conversation. */
    var history by mutableStateOf<Boolean?>(null)

    /** The places of the last search, for `#n` and the pins; the last routes and vehicles, on the map. */
    var places by mutableStateOf<List<Found>>(emptyList())
    var routes by mutableStateOf<List<Route>>(emptyList())
    var rentals by mutableStateOf<List<Rental>>(emptyList())
    var reach by mutableStateOf<Reach?>(null)

    /** The conversation as the API reads it. */
    internal val input = ArrayList<kotlinx.serialization.json.JsonElement>()
    internal var job: Job? = null
}

/** An end of a route or a stop on it. Without a position: where the phone is. */
data class RouteStop(val name: String?, val position: LatLon?, val kind: Kind = Kind.Place)

class DirectionsPanel(stops: List<RouteStop>, mode: TravelMode) : Panel(Detent.Half) {
    /** Origin, stops, destination. One still to be chosen is null. */
    val stops = mutableStateListOf<RouteStop?>().apply { addAll(stops) }
    var mode by mutableStateOf(mode)
    var timing by mutableStateOf<Timing>(Timing.Now)
    val routes = mutableStateMapOf<TravelMode, Load<List<Route>>>()

    /** When each way of travelling was answered. */
    val asked = mutableStateMapOf<TravelMode, Long>()
    var chosen by mutableIntStateOf(0)

    /** The ways completed with their tolls and limits, by their line: the services' later answers keep them so. */
    val completed = java.util.IdentityHashMap<List<LatLon>, Route>()
    var profile by mutableStateOf<Pair<Route, Profile?>?>(null)

    /** The weather where the way ends. Null: not known, or not asked for. */
    var skies by mutableStateOf<Skies?>(null)
    internal var skiesJob: Job? = null

    val shown: List<Route> get() = routes[mode].value.orEmpty()
    val route: Route? get() = shown.getOrNull(chosen)
    val ready: Boolean get() = stops.size >= 2 && stops.all { it != null }
}

/** What AccuWeather forecasts where a way ends: the hours first, the days when the arrival is past them. */
data class Skies(val place: WeatherPlace, val at: LatLon, val hours: List<WeatherHour>, val days: List<WeatherDay>)

/** A place of AccuWeather's and what is observed there: what the map's chip shows. */
data class Glance(val place: WeatherPlace, val now: WeatherNow)

/** The weather of a point: now, the hours and the days to come. */
class WeatherPanel(val at: LatLon) : Panel(Detent.Half) {
    var place by mutableStateOf<Load<WeatherPlace>>(Load.Busy)
    var now by mutableStateOf<Load<WeatherNow>>(Load.Busy)
    var hours by mutableStateOf<Load<List<WeatherHour>>>(Load.Busy)
    var days by mutableStateOf<Load<Outlook>>(Load.Busy)

    /** When it was last asked for. */
    var asked = 0L
    var job: Job? = null
}

class StepsPanel(val directions: DirectionsPanel) : Panel(Detent.Half)

class IncidentPanel(val incident: Incident) : Panel(Detent.Half)

class SavedPanel : Panel(Detent.Full)
class MapPanel : Panel(Detent.Half)
class SettingsPanel : Panel(Detent.Full)

/** The live positions handed over, and a new one. */
class SharePanel : Panel(Detent.Full) {
    var busy by mutableStateOf(false)
    var failure by mutableStateOf<Failure?>(null)
}
/** Where linking a browser is at. */
sealed interface PairStep {
    /** The browsers linked, and the ways to link one more. */
    data object Browsers : PairStep

    /** The camera looks for a code. */
    data object Scan : PairStep

    /** A code was read: nothing is done with it before the person says so. */
    data class Confirm(val code: PairCode) : PairStep

    /** The digits of this pairing are on the screen, for the browser to hear. */
    data class Digits(val id: String) : PairStep
}

/** A browser linked to this phone by the code it shows. [said]: what there is to tell, as a text of the app. */
class PairPanel(val step: PairStep = PairStep.Browsers) : Panel(Detent.Full) {
    var busy by mutableStateOf(false)
    var said by mutableStateOf<Int?>(null)
}

class UsagePanel : Panel(Detent.Full) {
    /** Through a site that asks in the app's place: what it says it has taken. */
    var taken by mutableStateOf<Load<List<Taken>>?>(null)
}

/** The person's own keys, as they are being typed; [kept]: as they were. */
class KeysPanel(val kept: Map<Door, String>) : Panel(Detent.Full) {
    val typed = mutableStateMapOf<Door, String>().apply { putAll(kept) }
}

/** Where the person is, with all that is known of it. It follows them. */
class HerePanel : Panel(Detent.Half) {
    /** The point the rest is about: the person moves on while the services answer. */
    var at by mutableStateOf<LatLon?>(null)
    var found by mutableStateOf<Found?>(null)
    var info by mutableStateOf<PointInfo?>(null)
    var failure by mutableStateOf<Failure?>(null)

    /** On the road the surroundings change too fast to be told. */
    var looking by mutableStateOf(true)
    internal var asked = 0L
}

/** A day of the history. */
class TimelinePanel(date: LocalDate) : Panel(Detent.Half) {
    var date by mutableStateOf(date)
    var story by mutableStateOf<DayStory?>(null)

    /** The moment under the finger on the bar of the day. */
    var moment by mutableStateOf<Long?>(null)
    internal var framed: LocalDate? = null
    internal var job: Job? = null
}

/** The months of the history. */
class CalendarPanel(val timeline: TimelinePanel) : Panel(Detent.Full) {
    var month by mutableStateOf(YearMonth.from(timeline.date))
    var story by mutableStateOf<MonthStory?>(null)
}

/** A year of the history. */
class YearPanel(year: Int) : Panel(Detent.Half) {
    var year by mutableIntStateOf(year)
    var story by mutableStateOf<YearStory?>(null)

    /** The years something was recorded in. */
    var years by mutableStateOf<IntRange?>(null)
    internal var framed: Int? = null
    internal var job: Job? = null
}

class VisitPanel(val timeline: TimelinePanel, visit: Visit) : Panel(Detent.Half) {
    var visit by mutableStateOf(visit)
    var info by mutableStateOf<PointInfo?>(null)
    var address by mutableStateOf<Found?>(null)
}

class TripPanel(val timeline: TimelinePanel, trip: Trip) : Panel(Detent.Half) {
    var trip by mutableStateOf(trip)

    /** The lines that run along the trip, once asked for. */
    var lines by mutableStateOf<Load<List<Leg>>?>(null)
}

/** How the history is recorded and kept. */
class HistoryPanel : Panel(Detent.Full) {
    /** The first and last position kept, and how many. */
    var extent by mutableStateOf<Triple<Long, Long, Long>?>(null)
    var busy by mutableStateOf(false)
}

/** The map kept on the phone, for where there is no network. */
class OfflinePanel : Panel(Detent.Half) {
    /** The part of the map in sight, and what would be kept with it. */
    var seen by mutableStateOf<Bounds?>(null)
    var area by mutableStateOf<Bounds?>(null)

    /** What it would weigh, once told. */
    var bytes by mutableStateOf<Long?>(null)
    var fits by mutableStateOf(org.beyondmaps.map.Offline.Fits.Yes)
    internal var job: Job? = null
}

/** Who opens map links on the phone. */
class DefaultPanel : Panel(Detent.Full)

/** How far one gets from a point in a given time. */
class ReachPanel(val from: LatLon, /** Null: from where the person is. */ val name: String?, mode: TravelMode) : Panel(Detent.Half) {
    var mode by mutableStateOf(mode)
    var minutes by mutableIntStateOf(30)
    var reach by mutableStateOf<Load<Reach>>(Load.Busy)
    internal var job: Job? = null
}

/** Measuring on the map, point by point. */
class MeasurePanel(first: LatLon) : Panel(Detent.Half) {
    val points = mutableStateListOf(first)
    var profile by mutableStateOf<Profile?>(null)
    internal var job: Job? = null
}
