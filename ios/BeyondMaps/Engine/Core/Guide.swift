import Foundation

/// Where the person is on a route.
struct Progress: Hashable, Copying {
    /// The step being travelled; its end is the next maneuver.
    var step: Int
    var toNextM: Double
    var remainingM: Double
    var remainingS: Double

    /// Meters covered along the route.
    var alongM: Double

    /// The position on the route nearest to the person, and the direction of the route there.
    var snapped: LatLon
    var bearing: Double

    /// The point of the line just before `snapped`.
    var index: Int
    var offRouteM: Double
    var offRoute: Bool
}

enum GuideEvent: Hashable {
    case Say(String)

    /// The person has left the route (once each time).
    case OffRoute
    case Arrived
}

/// The sentences `Guide` makes itself, for routes without spoken instructions.
protocol GuideWords {
    func inDistance(_ meters: Double, _ instruction: String) -> String
    func getOffSoon(_ stop: String) -> String
    var arrived: String { get }
}

/// Guidance along one route, from positions alone: for the routes the Navigation SDK does not drive, such as Valhalla's,
/// HERE's and public transport.
final class Guide {
    let route: Route
    private let words: GuideWords
    private let line: [LatLon]
    private var along: [Double]
    private var stepStart: [Double] = []
    private let generated: Bool
    private var prompts: [[Prompt]] = []
    private var said = Set<Pair<Int, Int>>()
    private var progressM = 0.0
    private var strayFixes = 0
    private var offRoute = false
    private var arrived = false

    init(_ route: Route, _ words: GuideWords) {
        self.route = route
        self.words = words
        line = route.geometry
        along = Array(repeating: 0.0, count: route.geometry.count)
        generated = route.steps.allSatisfy { $0.prompts.isEmpty }
        for i in line.indices.dropFirst() { along[i] = along[i - 1] + Geodesy.quick(line[i - 1], line[i]) }
        // Each step starts where its maneuver falls on the route, in order.
        var previous = 0.0
        stepStart = route.steps.indices.map { i in
            if i > 0 { previous = max(previous, locate(route.steps[i].at, previous, ahead: true).at) }
            return previous
        }
        prompts = route.steps.indices.map { promptsOf($0) }
    }

    var totalM: Double { along.last ?? 0.0 }

    private func stepEnd(_ step: Int) -> Double { stepStart[safe: step + 1] ?? totalM }

    private func promptsOf(_ i: Int) -> [Prompt] {
        let step = route.steps[i]
        if !generated { return step.prompts }
        let length = stepEnd(i) - stepStart[i]
        var out = [Prompt]()
        // When a step starts: the first one, and each part of a public transport trip.
        if i == 0 || !route.legs.isEmpty { out.append(Prompt(beforeM: length, text: step.instruction)) }
        guard let next = route.steps[safe: i + 1] else { return out }
        if let ride = route.legs[safe: i], !ride.isWalk {
            out.append(Prompt(beforeM: min(length / 2, 400.0), text: words.getOffSoon(ride.to.name)))
            return out
        }
        let distances: [Double] = switch route.mode {
        case .Drive: [1000.0, 300.0, 40.0]
        case .Cycle: [200.0, 30.0]
        default: [100.0, 15.0]
        }
        for (k, d) in distances.enumerated() {
            if k == distances.count - 1 { out.append(Prompt(beforeM: d, text: next.instruction)) }
            else if d < length - 20 { out.append(Prompt(beforeM: d, text: words.inDistance(d, next.instruction))) }
        }
        return out
    }

    private final class Match {
        let at: Double
        let off: Double
        let index: Int
        let t: Double

        init(_ at: Double, _ off: Double, _ index: Int, _ t: Double) {
            self.at = at
            self.off = off
            self.index = index
            self.t = t
        }
    }

    /// Where `p` lies on the route, preferring what is ahead of `from`: a route may pass the same street twice.
    private func locate(_ p: LatLon, _ from: Double, ahead: Bool) -> Match {
        if line.count < 2 { return Match(0.0, line.first.map { Geodesy.quick($0, p) } ?? 0.0, 0, 0.0) }
        var best = Match(0.0, Double.greatestFiniteMagnitude, 0, 0.0)
        var bestScore = Double.greatestFiniteMagnitude
        for i in 0..<line.count - 1 {
            let (t, d) = Geodesy.project(p, line[i], line[i + 1])
            let at = along[i] + t * (along[i + 1] - along[i])
            let behind = ahead ? at < from - 1 : at < from - Guide.BACKTRACK_M
            if ahead && behind { continue }
            let score = d + (behind ? Guide.BACKTRACK_PENALTY_M : 0.0)
            if score < bestScore {
                bestScore = score
                best = Match(at, d, i, t)
            }
        }
        return best
    }

    private func progressAt(_ at: Double, _ match: Match?) -> Progress {
        let step = max(stepStart.lastIndex { $0 <= at + 1 } ?? -1, 0)
        let toNext = max(stepEnd(step) - at, 0.0)
        let length = max(stepEnd(step) - (stepStart[safe: step] ?? 0.0), 1.0)
        let current = (route.steps[safe: step]?.durationS ?? 0.0) * min(toNext / length, 1.0)
        let index = match?.index ?? (along.lastIndex { $0 <= at } ?? -1).clamped(0, max(line.count - 2, 0))
        let next = line[safe: index + 1] ?? line.last!
        return Progress(
            step: step,
            toNextM: toNext,
            remainingM: max(totalM - at, 0.0),
            remainingS: current + route.steps.drop(step + 1).sumOf { $0.durationS },
            alongM: at,
            snapped: match.map { Geodesy.between(line[index], next, $0.t) } ?? line[index],
            bearing: Geodesy.bearing(line[index], next),
            index: index,
            offRouteM: match?.off ?? 0.0,
            offRoute: offRoute
        )
    }

    /// Before the first position.
    func start() -> Progress { progressAt(0.0, nil) }

    func update(_ position: LatLon, _ accuracyM: Double?) -> (Progress, [GuideEvent]) {
        var events = [GuideEvent]()
        let match = locate(position, progressM, ahead: false)
        let driving = route.mode == .Drive
        let limit = max(driving ? 50.0 : 35.0, 1.5 * (accuracyM ?? 0.0))
        if match.off > limit {
            strayFixes += 1
            if strayFixes >= Guide.STRAY_FIXES && !offRoute {
                offRoute = true
                events.append(.OffRoute)
            }
            return (progressAt(progressM, nil).copy { $0.offRouteM = match.off; $0.offRoute = offRoute }, events)
        }
        strayFixes = 0
        offRoute = false
        progressM = max(match.at, progressM - Guide.BACKTRACK_M, 0.0)
        let progress = progressAt(progressM, match)

        // When several instructions were reached at once, only the latest is said.
        let reached = (prompts[safe: progress.step] ?? []).enumerated()
            .filter { k, p in progress.toNextM <= p.beforeM + 5 && !said.contains(Pair(progress.step, k)) }
        if let last = reached.last { events.append(.Say(last.element.text)) }
        for r in reached { said.insert(Pair(progress.step, r.offset)) }

        let near = driving ? 40.0 : 20.0
        if !arrived && (progress.remainingM < near || line.last.map { Geodesy.quick($0, position) < near } == true) {
            arrived = true
            if generated { events.append(.Say(words.arrived)) }
            events.append(.Arrived)
        }
        return (progress, events)
    }

    /// Positions this far behind the progress already made are unlikely to be the right match.
    private static let BACKTRACK_M = 30.0
    private static let BACKTRACK_PENALTY_M = 100.0
    private static let STRAY_FIXES = 3
}
