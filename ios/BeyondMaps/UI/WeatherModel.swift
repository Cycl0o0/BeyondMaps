import Foundation

// The weather, from AccuWeather: on the map for what it looks at, in a panel when asked for, and where a way ends.
// It is asked by squares of some five kilometers, and what was answered serves for a while (Engine/Data/Weather.swift).

/// From this scale the map looks at a town and what is around it: its middle has one weather.
private let SKY_ZOOM = 9.0

/// How long after a refusal the map asks again by itself. Opening the panel asks at once.
private func again(_ failure: Failure) -> Int {
    switch failure {
    case .Offline, .Timeout, .ServerError, .BadAnswer: 2 * 60_000
    case .RateLimited: 15 * 60_000
    // A key that is refused, an allowance that is spent, a place AccuWeather does not have: nothing changes soon.
    default: 60 * 60_000
    }
}

extension AppModel {
    /// The weather of the middle of the map: looked at when the map comes to rest, and again as time passes.
    func lookAtSky() {
        guard graph.weather.available, settings.value.weather, let center = map.center, map.zoom >= SKY_ZOOM else {
            skyJob?.cancel()
            sky = nil
            skyCell = nil
            return
        }
        let cell = Forecasts.cell(center)
        let now = currentTimeMillis()
        let same = cell == skyCell
        let shown = sky
        let current: Bool = switch shown {
        case nil: false
        case .Busy: true
        // As long as the source would give the same answer again.
        case .Ready: graph.weather.known(cell) != nil
        // Unless the answer came since by another way: the panel, a route, Topo.
        case .Failed(let failure): now - skyAt < again(failure) && graph.weather.known(cell) == nil
        }
        if same && current { return }
        skyJob?.cancel()
        skyCell = cell
        skyAt = now
        if let known = graph.weather.known(cell) {
            sky = .Ready(Glance(place: known.first, now: known.second))
            return
        }
        // In the same square, what is shown stays while it is renewed.
        if !same || shown?.value == nil { sky = .Busy }
        let weather = graph.weather
        skyJob = Task { [weak self] in
            // Only where the map stays: passing over a region asks nothing.
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            if Task.isCancelled { return }
            guard let answer = try? await attempt(12_000, { () async throws -> Glance in
                let place = try await weather.place(cell)
                return Glance(place: place, now: try await weather.now(place))
            }) else { return }
            switch answer {
            case .success(let glance): self?.sky = .Ready(glance)
            case .failure(let e): self?.sky = .Failed(e.failure)
            }
        }
    }

    /// The weather of a point, or of what the map looks at.
    func openWeather(_ at: LatLon? = nil) {
        guard let point = at ?? skyCell ?? map.center ?? fix.value?.position else { return }
        let cell = Forecasts.cell(point)
        if let p = panel as? WeatherPanel, Forecasts.cell(p.at) == cell { return }
        let p = WeatherPanel(point)
        // What the map already shows is there at once.
        if skyCell == cell, let glance = sky?.value {
            p.place = .Ready(glance.place)
            p.now = .Ready(glance.now)
        }
        push(p)
        loadWeather(p)
    }

    /// Asks for the weather of a panel; what it already shows stays until the new answer is there.
    func loadWeather(_ p: WeatherPanel) {
        p.job?.cancel()
        p.asked = currentTimeMillis()
        let weather = graph.weather
        p.job = Task { [weak self] in
            if p.place.value == nil { p.place = .Busy }
            guard let answer = try? await attempt(12_000, { try await weather.place(p.at) }) else { return }
            let place: WeatherPlace
            switch answer {
            case .success(let found): place = found
            case .failure(let e):
                p.place = .Failed(e.failure)
                return
            }
            p.place = .Ready(place)
            // Each part by itself: one that fails leaves the others.
            await withTaskGroup(of: Void.self) { group in
                group.addTask { @MainActor in
                    await part({ p.now }, { p.now = $0 }) { try await weather.now(place) }
                    // The map shows it too, if it had none for this square.
                    self?.lookAtSky()
                }
                group.addTask { @MainActor in await part({ p.hours }, { p.hours = $0 }) { try await weather.hours(place) } }
                group.addTask { @MainActor in await part({ p.days }, { p.days = $0 }) { try await weather.days(place) } }
            }
        }
    }
}

extension DirectionsPanel {
    /// When a way arrives, as its row says it.
    func arrival(_ route: Route, _ now: Instant = .now()) -> Instant {
        if let arrival = route.arrival { return arrival }
        switch timing {
        case .ArriveBy(let at): return at
        case .DepartAt(let at): return at.plusSeconds(Int(route.durationS))
        case .Now: return now.plusSeconds(Int(route.durationS))
        }
    }
}

extension AppModel {
    /// The weather where the way looked at ends, for when it gets there. Like its hills: without an answer, nothing is shown.
    func lookAhead(_ p: DirectionsPanel) {
        guard let route = p.route, let end = route.geometry.last else { return }
        if !graph.weather.available || !settings.value.weather {
            p.skiesJob?.cancel()
            p.skies = nil
            return
        }
        let at = p.arrival(route)
        let known = p.skies.flatMap { Forecasts.cell($0.at) == Forecasts.cell(end) ? $0 : nil }
        if let known, Forecasts.expected(known.hours, known.days, at) != nil { return }
        if known == nil { p.skies = nil }
        p.skiesJob?.cancel()
        let weather = graph.weather
        p.skiesJob = Task {
            guard let place = (try? await attempt(12_000, { try await weather.place(end) }))?.value else { return }
            let hours = (try? await attempt(12_000, { try await weather.hours(place) }))?.value ?? []
            // The days only when the hours do not reach the arrival.
            let days = Forecasts.hour(hours, at) == nil ? (try? await attempt(12_000, { try await weather.days(place) }))?.value?.days ?? [] : known?.days ?? []
            if Task.isCancelled { return }
            if !hours.isEmpty || !days.isEmpty { p.skies = Skies(place: place, at: end, hours: hours, days: days) }
        }
    }
}

@MainActor
private func part<T>(_ shown: () -> Load<T>, _ show: (Load<T>) -> Void, _ ask: @escaping () async throws -> T) async {
    if shown().value == nil { show(.Busy) }
    guard let answer = try? await attempt(12_000, ask) else { return }
    switch answer {
    case .success(let value): show(.Ready(value))
    case .failure(let e): if shown().value == nil { show(.Failed(e.failure)) }
    }
}
