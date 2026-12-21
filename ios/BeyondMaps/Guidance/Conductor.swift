import Foundation

enum Phase: Hashable {
    /// No position yet.
    case Waiting
    case OnRoute

    /// Left the route, looking for another.
    case Rerouting

    /// Left the route, and no other could be found: no network, or no way.
    case Lost
    case Arrived
}

/// Guidance at one moment: what the banner and the card show.
struct Guidance: Hashable, Copying {
    var route: Route
    var to: String
    var phase: Phase
    var progress: Progress

    /// The maneuver ahead, and the one after it.
    var next: Step?
    var after: Step?
    var arrival: Instant

    /// Meters per second.
    var speed: Double?

    /// km/h
    var limit: Double?

    /// The trip is being shown, not driven.
    var preview: Bool

    /// When the trip began: the same for every way found on it.
    var trip = 0

    /// The prompts given so far on this trip, the first one apart.
    var said = 0

    var step: Step? { route.steps[safe: progress.step] }

    /// The ride or walk under way, on a public transport trip.
    var leg: Leg? { route.legs[safe: progress.step] }

    /// Faster than allowed, beyond what a speedometer may be wrong by.
    var speeding: Bool {
        guard let limit, let speed else { return false }
        return speed * 3.6 > limit + 4
    }
}

/// Conducts a trip from Go to arrival: follows the positions, speaks, finds another way when the route is left.
@MainActor
final class Conductor {
    private let graph: Graph
    private let _state = MutableStateFlow<Guidance?>(nil)
    var state: StateFlow<Guidance?> { _state }

    private let voice = Voice()
    private var guide: Guide?
    private var request: RouteRequest?
    private var to = ""
    private var preview = false
    private var trip: Task<Void, Never>?
    private var fixes: Watch?
    private var rerouting: Task<Void, Never>?

    /// Counts the searches for another way, so that one ending does not forget the next.
    private var reroutes = 0
    private var lastReroute = 0
    private var began = 0
    private var said = 0

    init(_ graph: Graph) { self.graph = graph }

    func start(_ route: Route, _ request: RouteRequest, _ to: String, _ preview: Bool) {
        end()
        self.request = request
        self.to = to
        self.preview = preview
        began = currentTimeMillis()
        said = 0
        take(route, .Waiting)
        if !preview {
            graph.location.start(Conductor.USER)
            graph.location.keepGoing(true)
            graph.offline.follow(route)
        }
        if preview {
            trip = Task { [weak self] in await self?.simulate() }
        } else {
            fixes = graph.location.fix.watch { [weak self] fix in
                guard let fix else { return }
                DispatchQueue.main.async { self?.moved(fix) }
            }
        }
    }

    private func take(_ route: Route, _ phase: Phase) {
        let guide = Guide(route, graph.words)
        self.guide = guide
        publish(guide, guide.start(), phase, nil)
    }

    private func publish(_ guide: Guide, _ p: Progress, _ phase: Phase, _ speed: Double?) {
        let route = guide.route
        _state.value = Guidance(
            route: route,
            to: to,
            phase: phase,
            progress: p,
            next: route.steps[safe: p.step + 1],
            after: route.steps[safe: p.step + 2],
            // A timetable keeps its time of arrival; a road gives it from what is left.
            arrival: (route.legs.isEmpty ? nil : route.arrival) ?? Instant.now().plusSeconds(p.remainingS.toLong()),
            speed: speed,
            limit: route.limits.first { p.index >= $0.from && p.index < $0.to }?.value,
            preview: preview,
            trip: began,
            said: said
        )
    }

    private func moved(_ fix: Fix) {
        guard let guide else { return }
        // A position kept from before the trip, or a vague one, would only mislead.
        if elapsedRealtime() - fix.elapsedMs > 10_000 || (fix.accuracyM ?? 0) > 120 { return }
        follow(guide, fix.position, fix.accuracyM, fix.speed, fix.course)
    }

    private func follow(_ guide: Guide, _ at: LatLon, _ accuracyM: Double?, _ speed: Double?, _ course: Double?) {
        let (progress, events) = guide.update(at, accuracyM)
        let arrived = events.contains(.Arrived) || _state.value?.phase == .Arrived
        let phase: Phase = arrived ? .Arrived : progress.offRoute ? (rerouting != nil ? .Rerouting : .Lost) : .OnRoute
        let prompt = events.compactMap { e -> String? in if case .Say(let text) = e { text } else { nil } }.last
        // The first words of a way say how it starts, which the person sees.
        if let prompt, !(progress.step == 0 && prompt == guide.route.steps.first?.instruction) { said += 1 }
        publish(guide, progress, phase, speed)
        if let prompt { say(prompt) }
        if progress.offRoute && !arrived { reroute(at, course) }
        if phase == .Arrived && (trip != nil || fixes != nil) {
            trip?.cancel()
            trip = nil
            fixes = nil
            graph.location.keepGoing(false)
            graph.location.stop(Conductor.USER)
        }
    }

    private func say(_ text: String) {
        if graph.settings.state.value.voice == .Full { voice.say(text, graph.locale) }
    }

    private func reroute(_ at: LatLon, _ course: Double?) {
        guard let asked = request else { return }
        // A public transport trip is never replaced by itself: its vehicles do not wait.
        if asked.mode == .Transit || rerouting != nil { return }
        // There is no one to ask: the first position after the network is back does.
        if !graph.network.online.value { return }
        let now = elapsedRealtime()
        if now - lastReroute < Conductor.REROUTE_EVERY_MS { return }
        lastReroute = now
        reroutes += 1
        let mine = reroutes
        rerouting = Task { [weak self] in
            guard let self else { return }
            defer { if reroutes == mine { rerouting = nil } }
            _state.value = _state.value?.copy { $0.phase = .Rerouting }
            do {
                let ahead = remainingStops(asked)
                let next = asked.copy {
                    $0.stops = [at] + ahead
                    $0.bearing = course
                    $0.alternatives = false
                    $0.timing = .Now
                }
                guard let first = try await graph.routes.routes(next).first else { throw ServiceException(.NotFound, "routes") }
                let route = try await graph.routes.complete(first)
                if Task.isCancelled { return }
                request = next
                take(route, .OnRoute)
                graph.offline.follow(route)
                if graph.settings.state.value.voice != .Off { voice.say(string(.spoken_new_route), graph.locale) }
            } catch is CancellationError {
            } catch {
                if !Task.isCancelled { _state.value = _state.value?.copy { $0.phase = .Lost } }
            }
        }
    }

    /// The stops still ahead: those already passed are not gone back to.
    private func remainingStops(_ request: RouteRequest) -> [LatLon] {
        guard let state = _state.value else { return Array(request.stops.dropFirst()) }
        let passed = state.route.steps.prefix(state.progress.step + 1).filter { $0.maneuver.type == "arrive" }.count
        let left = Array(request.stops.dropFirst(1 + passed))
        return left.isEmpty ? [request.destination] : left
    }

    /// In a preview: straight to the next maneuver.
    func skip() { skipping = true }

    private var skipping = false

    /// Runs along the route at the speed of each step, faster than life on the long ones.
    private func simulate() async {
        guard let route = guide?.route else { return }
        var along = 0.0
        let line = route.geometry
        try? await Task.sleep(nanoseconds: 600_000_000)
        while !Task.isCancelled {
            guard let g = guide, let state = _state.value else { return }
            let step = state.step
            let pace = step.map { $0.durationS > 1 ? ($0.distanceM / $0.durationS).clamped(1.0, 38.0) : 8.0 } ?? 8.0
            // Time runs faster far from a maneuver, so that a preview does not take as long as the trip.
            let rush = (state.progress.toNextM / 100).clamped(1.6, route.mode == .Drive ? 12.0 : 8.0)
            along += skipping ? max(state.progress.toNextM - 45, 60.0) : pace * rush
            skipping = false
            follow(g, pointAt(line, along), 4.0, pace, nil)
            if _state.value?.phase == .Arrived { return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }

    private func pointAt(_ line: [LatLon], _ meters: Double) -> LatLon {
        var left = meters
        for i in 0..<max(line.count - 1, 0) {
            let d = Geodesy.quick(line[i], line[i + 1])
            if left <= d && d > 0 { return Geodesy.between(line[i], line[i + 1], left / d) }
            left -= d
        }
        return line[line.count - 1]
    }

    func setVoice(_ choice: VoiceChoice) {
        graph.settings.change { $0.copy { $0.voice = choice } }
        if choice != .Full { voice.quiet() }
    }

    func end() {
        trip?.cancel()
        rerouting?.cancel()
        trip = nil
        fixes = nil
        rerouting = nil
        guide = nil
        request = nil
        voice.end()
        graph.location.keepGoing(false)
        graph.location.stop(Conductor.USER)
        graph.offline.end()
        _state.value = nil
    }

    private static let USER = "guidance"
    private static let REROUTE_EVERY_MS = 12_000
}
