import Foundation
import Observation

/// Something asked for over the network.
enum Load<T> {
    case Busy
    case Ready(T)
    case Failed(Failure)

    var value: T? {
        if case .Ready(let value) = self { return value }
        return nil
    }
}

/// What the card shows. Each holds its own state, so that going back finds it as it was left.
class Panel {
    let detent: Detent

    init(_ detent: Detent) { self.detent = detent }
}

@Observable
final class HomePanel: Panel {
    var board: Load<Board?>?

    /// When the board was answered.
    var asked: Int?

    /// Seconds to each kept place, by its id.
    var times: [String: Double] = [:]

    /// The shared vehicles around, and when they were answered.
    var rentals: Load<[Rental]>?
    var rentalsAsked: Int?

    init() { super.init(.Half) }
}

enum Purpose: Equatable {
    case Find
    case Stop(DirectionsPanel, Int)
    case Keep(Role)

    static func == (a: Purpose, b: Purpose) -> Bool {
        switch (a, b) {
        case (.Find, .Find): true
        case (.Stop(let x, let i), .Stop(let y, let j)): x === y && i == j
        case (.Keep(let x), .Keep(let y)): x == y
        default: false
        }
    }
}

@Observable
final class SearchPanel: Panel {
    let purpose: Purpose
    var text = ""
    var suggestions: [Suggestion] = []
    var busy = false
    var failure: Failure?

    init(_ purpose: Purpose) {
        self.purpose = purpose
        super.init(.Full)
    }
}

@Observable
final class ResultsPanel: Panel {
    enum Query: Hashable {
        case Text(String)
        case Of(Category)
    }

    let query: Query
    let purpose: Purpose
    var result: SearchResult?
    var openNow = false

    /// The map was moved since: the same search can be asked for here.
    var moved = false

    init(_ query: Query, _ purpose: Purpose) {
        self.query = query
        self.purpose = purpose
        super.init(.Half)
    }
}

/// What the assistant found with a tool, shown as the app shows it: rows to open, and marks on the map.
enum Finding {
    case Places([Found])
    case Routes(list: [Route], from: RouteStop, to: RouteStop, mode: TravelMode)
    case Lines(Board)
    case Rentals([Rental])
    case Day(LocalDate)
    case Year(Int)

    /// The weather of a place. It is shown to the person and stays in the app: the assistant is not given it.
    case Sky(at: LatLon, glance: Glance)
}

extension AskPanel {
    /// One thing said in a conversation with the assistant.
    class Said {
        final class Question: Said {
            let text: String

            init(_ text: String) { self.text = text }
        }

        /// Written while it comes.
        @Observable
        final class Answer: Said {
            var text = ""
        }

        /// A tool of the app the assistant used: what it asked, and what came of it.
        @Observable
        final class Use: Said {
            let tool: String
            let label: String

            /// What was asked, as the person may read it.
            let asked: String
            var done = false
            var told: String?
            var failure: Failure?
            var shown: Finding?

            init(_ tool: String, _ label: String, _ asked: String) {
                self.tool = tool
                self.label = label
                self.asked = asked
            }
        }

        /// The assistant would read the history: the person says yes or no, once for the conversation.
        @Observable
        final class Leave: Said {
            let label: String
            @ObservationIgnored var answer: CheckedContinuation<Bool, Error>?
            var given: Bool?

            init(_ label: String) { self.label = label }
        }

        final class Problem: Said {
            let failure: Failure

            init(_ failure: Failure) { self.failure = failure }
        }
    }
}

/// A conversation with the assistant, Grok: the person asks, it uses the app's tools, and the map shows what it found.
@Observable
final class AskPanel: Panel {
    var said: [Said] = []
    var text = ""
    var busy = false

    /// The history may be read in this conversation.
    var history: Bool?

    /// The places of the last search, for `#n` and the pins; the last routes and vehicles, on the map.
    var places: [Found] = []
    var routes: [Route] = []
    var rentals: [Rental] = []
    var reach: Reach?

    /// The conversation as the API reads it.
    @ObservationIgnored var input: [JSON] = []
    @ObservationIgnored var job: Task<Void, Never>?

    init() { super.init(.Full) }
}

/// An end of a route or a stop on it. Without a position: where the phone is.
struct RouteStop: Hashable, Copying {
    var name: String?
    var position: LatLon?
    var kind = Kind.Place
}

@Observable
final class DirectionsPanel: Panel {
    /// Origin, stops, destination. One still to be chosen is nil.
    var stops: [RouteStop?]
    var mode: TravelMode
    var timing = Timing.Now
    var routes: [TravelMode: Load<[Route]>] = [:]

    /// When each way of travelling was answered.
    var asked: [TravelMode: Int] = [:]
    var chosen = 0

    /// The ways completed with their tolls and limits, by their line: the services' later answers keep them so.
    @ObservationIgnored var completed: [[LatLon]: Route] = [:]
    var profile: Pair<Route, Profile?>?

    /// The weather where the way ends. Nil: not known, or not asked for.
    var skies: Skies?
    @ObservationIgnored var skiesJob: Task<Void, Never>?

    var shown: [Route] { routes[mode]?.value ?? [] }
    var route: Route? { shown.indices.contains(chosen) ? shown[chosen] : nil }
    var ready: Bool { stops.count >= 2 && stops.allSatisfy { $0 != nil } }

    init(_ stops: [RouteStop?], _ mode: TravelMode) {
        self.stops = stops
        self.mode = mode
        super.init(.Half)
    }
}

final class StepsPanel: Panel {
    let directions: DirectionsPanel

    init(_ directions: DirectionsPanel) {
        self.directions = directions
        super.init(.Half)
    }
}

final class EmissionsPanel: Panel {
    let directions: DirectionsPanel

    init(_ directions: DirectionsPanel) {
        self.directions = directions
        super.init(.Half)
    }
}

/// What AccuWeather forecasts where a way ends: the hours first, the days when the arrival is past them.
struct Skies {
    let place: WeatherPlace
    let at: LatLon
    let hours: [WeatherHour]
    let days: [WeatherDay]
}

/// A place of AccuWeather's and what is observed there: what the map's chip shows.
struct Glance: Hashable {
    let place: WeatherPlace
    let now: WeatherNow
}

/// The weather of a point: now, the hours and the days to come.
@Observable
final class WeatherPanel: Panel {
    let at: LatLon
    var place: Load<WeatherPlace> = .Busy
    var now: Load<WeatherNow> = .Busy
    var hours: Load<[WeatherHour]> = .Busy
    var days: Load<Outlook> = .Busy

    /// When it was last asked for.
    @ObservationIgnored var asked = 0
    @ObservationIgnored var job: Task<Void, Never>?

    init(_ at: LatLon) {
        self.at = at
        super.init(.Half)
    }
}

@Observable
final class PlacePanel: Panel {
    var found: Found
    let pinned: Bool

    /// A fountain, a bench: called what it is.
    let nameless: Bool

    /// The other services are being asked about it; those that have answered.
    var checking = true
    var heard = Set<Service>()
    var extras: PlaceExtras?
    var elevation: Double?

    /// For a point rather than a place: what is at and around it.
    var info: PointInfo?

    /// How long it takes to get there, and how: on foot when it is near, else the way last used.
    var eta: Pair<TravelMode, Double>?
    var failure: Failure?

    /// What the visitors of each review site think, and what they wrote. A site that does not cover the place is absent.
    var opinions: [Critic: Load<Opinion?>] = [:]
    var reviews: [Critic: [Review]] = [:]

    /// The sites that could not be read, and why.
    var unread: [Critic: Failure] = [:]

    /// One rating for all the sites, each weighing as much as it has visitors; and how many they are.
    var rating: Pair<Double, Int>? {
        let rated = opinions.values.compactMap { $0.value ?? nil }.filter { $0.rating != nil && $0.count > 0 }
        let count = rated.reduce(0) { $0 + $1.count }
        return count == 0 ? nil : Pair(rated.reduce(0.0) { $0 + $1.rating! * Double($1.count) } / Double(count), count)
    }

    init(_ found: Found, pinned: Bool = false, nameless: Bool = false) {
        self.found = found
        self.pinned = pinned
        self.nameless = nameless
        super.init(.Half)
    }
}

final class SourcesPanel: Panel {
    let place: PlacePanel

    init(_ place: PlacePanel) {
        self.place = place
        super.init(.Full)
    }
}

@Observable
final class HerePanel: Panel {
    /// The point the rest is about: the person moves on while the services answer.
    var at: LatLon?
    var found: Found?
    var info: PointInfo?
    var failure: Failure?

    /// On the road the surroundings change too fast to be told.
    var looking = true
    @ObservationIgnored var asked = 0

    init() { super.init(.Half) }
}

final class SavedPanel: Panel {
    init() { super.init(.Full) }
}

final class MapPanel: Panel {
    init() { super.init(.Half) }
}

final class SettingsPanel: Panel {
    init() { super.init(.Full) }
}

/// The live positions handed over, and a new one.
@Observable
final class SharePanel: Panel {
    var busy = false
    var failure: Failure?

    init() { super.init(.Full) }
}

/// Where linking a browser is at.
enum PairStep {
    /// The browsers linked, and the ways to link one more.
    case Browsers

    /// The camera looks for a code.
    case Scan

    /// A code was read: nothing is done with it before the person says so.
    case Confirm(code: PairCode)

    /// The digits of this pairing are on the screen, for the browser to hear.
    case Digits(id: String)
}

/// A browser linked to this phone by the code it shows. `said`: what there is to tell, as a text of the app.
@Observable
final class PairPanel: Panel {
    let step: PairStep
    var busy = false
    var said: Texts?

    init(_ step: PairStep = .Browsers) {
        self.step = step
        super.init(.Full)
    }
}

@Observable
final class UsagePanel: Panel {
    /// Through a site that asks in the app's place: what it says it has taken.
    var taken: Load<[Taken]>?

    init() { super.init(.Full) }
}

/// The person's own keys, as they are being typed; `kept`: as they were.
@Observable
final class KeysPanel: Panel {
    let kept: [Door: String]
    var typed: [Door: String]

    init(_ kept: [Door: String]) {
        self.kept = kept
        typed = kept
        super.init(.Full)
    }
}

final class IncidentPanel: Panel {
    let incident: Incident

    init(_ incident: Incident) {
        self.incident = incident
        super.init(.Half)
    }
}

/// A day of the history.
@Observable
final class TimelinePanel: Panel {
    var date: LocalDate
    var story: DayStory?

    /// The moment under the finger on the bar of the day.
    var moment: Int?
    @ObservationIgnored var framed: LocalDate?
    @ObservationIgnored var job: Task<Void, Never>?

    init(_ date: LocalDate) {
        self.date = date
        super.init(.Half)
    }
}

/// The months of the history.
@Observable
final class CalendarPanel: Panel {
    let timeline: TimelinePanel
    var month: YearMonth
    var story: MonthStory?

    init(_ timeline: TimelinePanel) {
        self.timeline = timeline
        month = YearMonth.from(timeline.date)
        super.init(.Full)
    }
}

/// A year of the history.
@Observable
final class YearPanel: Panel {
    var year: Int
    var story: YearStory?

    /// The years something was recorded in.
    var years: ClosedRange<Int>?
    @ObservationIgnored var framed: Int?
    @ObservationIgnored var job: Task<Void, Never>?

    init(_ year: Int) {
        self.year = year
        super.init(.Half)
    }
}

@Observable
final class VisitPanel: Panel {
    let timeline: TimelinePanel
    var visit: Visit
    var info: PointInfo?
    var address: Found?

    init(_ timeline: TimelinePanel, _ visit: Visit) {
        self.timeline = timeline
        self.visit = visit
        super.init(.Half)
    }
}

@Observable
final class TripPanel: Panel {
    let timeline: TimelinePanel
    var trip: Trip

    /// The lines that run along the trip, once asked for.
    var lines: Load<[Leg]>?

    init(_ timeline: TimelinePanel, _ trip: Trip) {
        self.timeline = timeline
        self.trip = trip
        super.init(.Half)
    }
}

/// How the history is recorded and kept.
@Observable
final class HistoryPanel: Panel {
    /// The first and last position kept, and how many.
    var extent: (first: Int, last: Int, count: Int)?
    var busy = false

    init() { super.init(.Full) }
}

@Observable
final class OfflinePanel: Panel {
    /// The part of the map in sight, and what would be kept with it.
    var seen: Bounds?
    var area: Bounds?

    /// What it would weigh, once told.
    var bytes: Int?
    var fits = Offline.Fits.Yes
    @ObservationIgnored var job: Task<Void, Never>?

    init() { super.init(.Half) }
}

@Observable
final class StopPanel: Panel {
    let name: String
    let position: LatLon
    let stopId: String?
    let kind: Kind
    var departures: Load<[Departure]> = .Busy

    /// When they were answered.
    var asked: Int?

    init(_ name: String, _ position: LatLon, _ stopId: String?, _ kind: Kind) {
        self.name = name
        self.position = position
        self.stopId = stopId
        self.kind = kind
        super.init(.Half)
    }
}

/// One vehicle's run, stop by stop.
@Observable
final class RunPanel: Panel {
    let departure: Departure
    var run: Load<Leg> = .Busy

    /// When it was answered.
    var asked: Int?

    init(_ departure: Departure) {
        self.departure = departure
        super.init(.Half)
    }
}

/// What the network says of a line.
final class AlertsPanel: Panel {
    let line: String?
    let kind: Kind?
    let color: Int?
    let textColor: Int?
    let headsign: String?
    let told: [Told]

    init(_ line: String?, _ kind: Kind?, _ color: Int?, _ textColor: Int?, _ headsign: String?, _ told: [Told]) {
        self.line = line
        self.kind = kind
        self.color = color
        self.textColor = textColor
        self.headsign = headsign
        self.told = told
        super.init(.Half)
    }
}

@Observable
final class RentalsPanel: Panel {
    let around: LatLon
    var rentals: Load<[Rental]> = .Busy

    /// When they were answered.
    var asked: Int?

    init(_ around: LatLon) {
        self.around = around
        super.init(.Half)
    }
}

/// A station, or vehicles left in the street.
final class RentalPanel: Panel {
    let rental: Rental

    /// When it was answered.
    let asked: Int?

    init(_ rental: Rental, _ asked: Int?) {
        self.rental = rental
        self.asked = asked
        super.init(.Half)
    }
}

@Observable
final class ReachPanel: Panel {
    let from: LatLon

    /// Nil: from where the person is.
    let name: String?
    var mode: TravelMode
    var minutes = 30
    var reach: Load<Reach> = .Busy
    @ObservationIgnored var job: Task<Void, Never>?

    init(_ from: LatLon, _ name: String?, _ mode: TravelMode) {
        self.from = from
        self.name = name
        self.mode = mode
        super.init(.Half)
    }
}

/// Measuring on the map, point by point.
@Observable
final class MeasurePanel: Panel {
    var points: [LatLon]
    var profile: Profile?
    @ObservationIgnored var job: Task<Void, Never>?

    init(_ first: LatLon) {
        points = [first]
        super.init(.Half)
    }
}
