import Foundation

// What the person can do with the history: the part of AppModel that deals with it.

/// What the map shows of the history: the whole day, with the part looked at standing out.
func trace(_ panel: Panel) -> Trace? {
    let timeline: TimelinePanel
    let chosen: (any Episode)?
    switch panel {
    case let p as TimelinePanel: (timeline, chosen) = (p, nil)
    case let p as VisitPanel: (timeline, chosen) = (p.timeline, p.visit)
    case let p as TripPanel: (timeline, chosen) = (p.timeline, p.trip)
    default: return nil
    }
    guard let episodes = timeline.story?.episodes else { return Trace(ways: [], spots: []) }
    return Trace(
        ways: episodes.compactMap { $0 as? Trip }.map { t in
            let travel = t.stretch.travel
            return Trace.Way(line: t.stretch.shape, onFoot: travel == .Walk || travel == .Run, known: travel != .Unknown, color: t.line?.color, faded: chosen != nil && chosen!.stretch.from != t.stretch.from)
        },
        spots: episodes.compactMap { $0 as? Visit }.map(\.stretch.at),
        moment: timeline.moment.flatMap { Journal.at($0, episodes.map { $0.stretch }) }
    )
}

extension AppModel {
    // ----- The history -----

    func openTimeline(_ date: LocalDate = LocalDate.now()) {
        if guidance.value != nil { return }
        let p = TimelinePanel(date)
        push(p)
        loadDay(p)
    }

    func showDay(_ p: TimelinePanel, _ date: LocalDate) {
        if date.isAfter(LocalDate.now()) { return }
        p.date = date
        p.story = nil
        p.moment = nil
        loadDay(p)
    }

    func loadDay(_ p: TimelinePanel) {
        p.job?.cancel()
        let stories = graph.days.of(p.date)
        p.job = Task {
            for await story in stories {
                p.story = story
                if p.framed != story.date && !story.empty && panel === p {
                    p.framed = story.date
                    map.fit(story.episodes.flatMap { e in (e as? Trip).map { $0.stretch.shape } ?? [(e as! Visit).stretch.at] }, maxZoom: 15.5)
                }
            }
        }
    }

    func openVisit(_ t: TimelinePanel, _ v: Visit) {
        let p = VisitPanel(t, v)
        push(p)
        map.goTo(v.stretch.at, 16.5)
        let at = v.stretch.at
        let places = graph.places
        Task { for await info in graph.points.at(at) { p.info = info } }
        Task {
            guard let answer = try? await attempt(10_000, { try await places.address(at) }) else { return }
            p.address = answer.value ?? nil
        }
    }

    /// The person's own place of this role around here: they may stay some way from where they keep it.
    private func own(_ role: Role?, _ at: LatLon) -> SavedPlace? {
        graph.saved.items.value.filter { $0.role == role && Geodesy.quick($0.position, at) < 110 }.minBy { Geodesy.quick($0.position, at) }
    }

    /// The card of a place once visited.
    func openVisited(_ v: Visit) {
        if let it = own(v.role, v.stretch.at) { return openSaved(it) }
        if let name = v.name, !v.kind.isAddress { openFound(Found(best: Place(name: name, position: v.stretch.at, kind: v.kind, service: nil), by: [:])) } else { dropPin(v.stretch.at, nil) }
    }

    /// The person says where it was.
    func wasAt(_ p: VisitPanel, _ name: String, _ kind: Kind) {
        let `where` = p.address.flatMap { [$0.best.address.line, $0.best.address.city].compactMap { $0 }.joined(separator: ", ").orNil } ?? p.visit.where
        let v = p.visit
        p.visit = v.copy {
            $0.name = name
            $0.where = `where`
            $0.kind = kind
            $0.told = true
        }
        Task {
            try? await graph.days.rename(v, name, `where`, kind)
            loadDay(p.timeline)
        }
    }

    func openTrip(_ t: TimelinePanel, _ trip: Trip) {
        push(TripPanel(t, trip))
        map.fit(trip.stretch.shape)
    }

    /// The person says how they went.
    func wentBy(_ p: TripPanel, _ travel: Travel, _ line: LineSign?) {
        let trip = p.trip
        p.trip = trip.copy {
            $0.stretch = trip.stretch.copy { $0.travel = travel }
            $0.line = line
            $0.told = true
        }
        Task {
            try? await graph.days.correct(trip, travel, line)
            loadDay(p.timeline)
        }
    }

    /// Looks for the tram, bus or train that runs where the trip went, at that time.
    func findLine(_ p: TripPanel) {
        let m = p.trip.stretch
        p.lines = .Busy
        let days = graph.days!
        Task {
            guard let answer = try? await attempt(20_000, { try await days.lines(m) }) else { return }
            switch answer {
            case .success(let found): p.lines = .Ready(found.filter { $0.second > 0.45 }.map(\.first).take(4))
            case .failure(let e): p.lines = .Failed(e.failure)
            }
        }
    }

    func erase(_ t: TimelinePanel, _ e: any Episode) {
        back()
        Task {
            try? await graph.days.erase(e)
            loadDay(t)
        }
    }

    func eraseDay(_ p: TimelinePanel) {
        Task {
            try? await graph.days.erase(p.date)
            loadDay(p)
        }
    }

    // ----- Months -----

    func openCalendar(_ t: TimelinePanel) {
        let p = CalendarPanel(t)
        push(p)
        showMonth(p, p.month)
    }

    func showMonth(_ p: CalendarPanel, _ month: YearMonth) {
        p.month = month
        p.story = nil
        let stories = graph.days.month(month)
        Task {
            for await story in stories where p.month == month { p.story = story }
        }
    }

    func pickDay(_ p: CalendarPanel, _ date: LocalDate) {
        back()
        showDay(p.timeline, date)
    }

    func openHaunt(_ h: Haunt) {
        if let it = own(h.role, h.at) { return openSaved(it) }
        if let name = h.name, !h.kind.isAddress { openFound(Found(best: Place(name: name, position: h.at, kind: h.kind, service: nil), by: [:])) } else { dropPin(h.at, nil) }
    }

    // ----- How it is kept -----

    func openHistorySettings() {
        let p = HistoryPanel()
        push(p)
        measure(p)
    }

    private func measure(_ p: HistoryPanel) {
        let history = graph.history
        Task { p.extent = await history.extent() }
    }

    func setHistory(_ on: Bool) {
        graph.settings.change { $0.copy { $0.history = on } }
        PositionService.follow(graph)
    }

    func importHistory(_ p: HistoryPanel, _ url: URL) {
        p.busy = true
        let days = graph.days!
        let locale = graph.locale
        Task {
            let open = url.startAccessingSecurityScopedResource()
            defer { if open { url.stopAccessingSecurityScopedResource() } }
            do {
                guard let input = InputStream(url: url) else { throw CocoaError(.fileReadNoSuchFile) }
                defer { input.close() }
                let n = try await days.import(input)
                message = n == 0 ? string(.history_import_empty) : plural(.history_imported, n, n.formatted(.number.locale(locale)))
            } catch {
                message = string(.history_import_failed)
            }
            p.busy = false
            measure(p)
        }
    }

    func exportHistory(_ p: HistoryPanel, _ ready: @escaping (URL) -> Void) {
        p.busy = true
        let days = graph.days!
        write("beyondmaps.gpx", { try await days.exportAll($0) }, ready) { p.busy = false }
    }

    func exportDays(_ from: LocalDate, _ to: LocalDate, _ ready: @escaping (URL) -> Void) {
        let days = graph.days!
        write("\(from.toString()).gpx", { try await days.export($0, from, to) }, ready) {}
    }

    private func write(_ name: String, _ what: @escaping (OutputStream) async throws -> Void, _ ready: @escaping (URL) -> Void, _ done: @escaping () -> Void) {
        Task {
            let file = FileManager.default.temporaryDirectory.appendingPathComponent(name)
            do {
                try? FileManager.default.removeItem(at: file)
                guard let out = OutputStream(url: file, append: false) else { throw CocoaError(.fileWriteUnknown) }
                out.open()
                do {
                    try await what(out)
                    out.close()
                } catch {
                    out.close()
                    throw error
                }
                done()
                ready(file)
            } catch {
                try? FileManager.default.removeItem(at: file)
                done()
                message = string(.export_failed)
            }
        }
    }

    func placed(_ file: URL, _ result: Result<URL, Error>?) {
        switch result {
        case .success: message = string(.exported)
        case .failure:
            try? FileManager.default.removeItem(at: file)
            message = string(.export_failed)
        case nil: try? FileManager.default.removeItem(at: file)
        }
    }

    func eraseHistory(_ p: HistoryPanel) {
        let history = graph.history
        Task {
            do {
                try await history.eraseAll()
                measure(p)
                message = string(.history_erased)
            } catch {
                Log.w("History", "\(error)")
            }
        }
    }
}
