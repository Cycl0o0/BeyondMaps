import Foundation
import UIKit

// Topo, the assistant: Grok writes, the app answers it with its own services, and shows what it found as it always
// does. What is sent to xAI is the conversation and what the tools found for it; the history only with leave.

private typealias Said = AskPanel.Said

/// Rounds of tools before an answer must come.
private let ROUNDS = 6

/// The conversation sent: the last `most` questions and what followed them.
func kept(_ input: [JSON], _ most: Int) -> [JSON] {
    let questions = input.indices.filter { input[$0]["role"].content == "user" }
    return questions.count <= most ? input : input.drop(questions[questions.count - most])
}

private let QUESTIONS = 10

/// Through a site that asks in the app's place, which takes no long letters: 160 kB at most.
private let QUESTIONS_THROUGH = 4

private let OUTPUT_MAX = 6_000

private let leaves = Mutex()

private struct Call {
    let callId: String
    let name: String
    let arguments: String
}

private extension JSON.Fields {
    func str(_ key: String) -> String? { self[key]?.content?.trimmed.orNil }
    func int(_ key: String) -> Int? { self[key]?.content.flatMap { Int($0) ?? Double($0).map { $0.roundToInt() } } }
    func yes(_ key: String) -> Bool { self[key]?.content == "true" }
}

private func missing(_ what: String) -> ServiceException { ServiceException(.NotFound, "BeyondMaps", what) }

private func round(_ p: LatLon) -> JSON { o(("lat", Double((p.lat * 1e4).roundToInt()) / 1e4), ("lon", Double((p.lon * 1e4).roundToInt()) / 1e4)) }
private func meters(_ m: Double) -> Int { m.roundToInt() }

/// When a closed place opens: `today 08:30`, `tomorrow 10:00`, `monday 09:00`.
private func opens(_ h: OpeningHours, _ now: ZonedDateTime) -> String? {
    guard case .Closed(let at?, let inDays) = h.status(now) else { return nil }
    let day =
        switch inDays {
        case 0: "today"
        case 1: "tomorrow"
        default: "\(DayOfWeek.of(at.day))".lowercased()
        }
    return "\(day) \(at.text)"
}

/// `2026-12-18T08:30`, local.
private func moment(_ text: String) -> Instant? {
    let t = Array(text.take(16))
    guard t.count == 16, t[10] == "T" || t[10] == "t", let day = LocalDate.parse(String(t[0..<10])), let time = LocalTime.parse(String(t[11..<16])) else { return nil }
    return day.atTime(time.hour, time.minute, ZoneId.systemDefault()).toInstant()
}

extension AppModel {
    /// Who the assistant is, the moment, and how to answer.
    private func instructions() -> String {
        let now = ZonedDateTime.now()
        let s = settings.value
        let saved = graph.saved.items.value.map { "\($0.name) (\($0.role.rawValue.lowercased()))" }.joined(separator: ", ").orNil ?? "none"
        let device = UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
        let season = yearInSeason(now.toLocalDate())
            ? "The app tells the person's year as \"Maps'Wrapped\": the year_summary tool reads it, and a row under your answer opens it."
            : "\"Maps'Wrapped\", the story of the person's year, is in the app from 6 November to 6 January only: asked for it at another time, say when it comes back. The year_summary tool gives a year's figures at any time."
        return """
            You are Topo, the assistant inside BeyondMaps, the personal map app of its owner, on their \(device). Speak to them as "you"; their pronouns are they/them.
            Now: \(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm", Locale(identifier: "en")).format(now)), time zone \(now.zone.identifier). The app speaks \(language() == "fr" ? "French" : "English"); units are \(s.units == .Imperial ? "imperial" : "metric"). Saved places: \(saved).
            Answer in the language of the person's last message, whatever the language of the app or of what the tools return, in one to four short sentences or a short list. When they write in French, say tu. Plain text: no emoji, no headings, no tables.
            Use the tools for every fact about places, addresses, positions, routes, public transport, traffic, shared vehicles, the map and the person's history: never invent a name, an address, a time, a line or a distance, and never describe a place from its coordinates alone. The map services are HERE, TomTom, Mapbox and Esri; public transport and shared vehicles come from Transitous, walks and rides by bike from Valhalla. When services disagree, say so and name them.
            What the tools find is shown on the map and as rows under your answer: do not repeat long lists. Pick, compare, and give what matters: minutes, distances, when to leave, CO2e.
            In tool arguments, places are "here" (where the person is), "map" (the middle of what the map shows), "home", "work", a saved place's name, a name or an address, "lat,lon", or "#n" for the n-th place of the last search.
            The history tools ask the person for their permission themselves, with buttons, once a conversation: call them as soon as the history is needed, and never ask for permission in words. If a tool says it was refused, say you cannot see the history.
            The weather is AccuWeather's, and its terms forbid giving it to an AI model: the weather tool shows it to the person and tells you nothing of it. After calling it, say that the weather is on their screen and that the row opens the hours and days to come; never state, guess or recall a temperature, a sky or a forecast.
            \(season)
            If a tool fails, say which service did not answer. When a tool fails or finds nothing, say so: never give a time, a distance or a place that no tool returned.
            """
    }

    // ----- Asking -----

    func openAsk(_ question: String? = nil) {
        if guidance.value != nil { return }
        let p = AskPanel()
        if panel is SearchPanel { replace(p) } else { push(p) }
        if let question, !question.isBlank { ask(p, question) }
    }

    /// A new conversation: what was said goes, the map is left as it is.
    func restart(_ p: AskPanel) {
        p.job?.cancel()
        p.said.removeAll()
        p.input.removeAll()
        p.history = nil
        p.places = []
        p.routes = []
        p.rentals = []
        p.reach = nil
        p.busy = false
    }

    /// After a failure: the same conversation, asked again.
    func retry(_ p: AskPanel) {
        if p.busy { return }
        p.said.removeAll { $0 is Said.Problem }
        p.job = Task { [weak self] in await self?.converse(p) }
    }

    func stop(_ p: AskPanel) {
        p.job?.cancel()
        // What was being used will not answer any more.
        for case let s as Said.Use in p.said where !s.done { s.done = true }
        p.busy = false
    }

    func ask(_ p: AskPanel, _ text: String) {
        let question = text.trimmed
        if question.isEmpty || p.busy { return }
        p.text = ""
        p.said.append(Said.Question(question))
        p.input.append(o(("role", "user"), ("content", question)))
        // The map shows what is found; the answer is a gesture away.
        card.settle(.Half)
        p.job = Task { [weak self] in await self?.converse(p) }
    }

    private func converse(_ p: AskPanel) async {
        p.busy = true
        defer { p.busy = false }
        do {
            for round in 1...ROUNDS {
                let answer = Said.Answer()
                var calls: [Call] = []
                let events = try graph.grok.respond(JSON([o(("role", "system"), ("content", instructions()))] + kept(p.input, graph.doors == nil ? QUESTIONS : QUESTIONS_THROUGH)), SCHEMAS)
                for try await e in events {
                    switch e {
                    case .Text(let delta):
                        if answer.text.isEmpty { p.said.append(answer) }
                        answer.text += delta
                    case .Call(let callId, let name, let arguments):
                        calls.append(Call(callId: callId, name: name, arguments: arguments))
                    case .Done:
                        break
                    }
                }
                try Task.checkCancellation()
                if !answer.text.isBlank { p.input.append(o(("role", "assistant"), ("content", answer.text))) }
                if calls.isEmpty || round == ROUNDS { break }
                // A search numbers the places that the other calls of the round may name: it goes first.
                var outputs: [String: JSON] = [:]
                for batch in [calls.filter { $0.name == "search_places" }, calls.filter { $0.name != "search_places" }] {
                    try await withThrowingTaskGroup(of: (String, JSON).self) { group in
                        for c in batch { group.addTask { @MainActor in (c.callId, try await self.use(p, c)) } }
                        for try await (id, out) in group { outputs[id] = out }
                    }
                }
                try Task.checkCancellation()
                // The calls go in with what came of them: a call without its answer would be refused next time.
                for c in calls { p.input.append(o(("type", "function_call"), ("call_id", c.callId), ("name", c.name), ("arguments", c.arguments))) }
                for c in calls { p.input.append(o(("type", "function_call_output"), ("call_id", c.callId), ("output", (outputs[c.callId] ?? .null).toString().take(OUTPUT_MAX)))) }
            }
        } catch is CancellationError {
        } catch {
            p.said.append(Said.Problem(error.failure))
        }
    }

    /// The person's leave to read the history, asked once a conversation.
    private func leave(_ p: AskPanel, _ label: String) async throws -> Bool {
        try await leaves.withLock {
            if let history = p.history { return history }
            let asked = Said.Leave(label)
            p.said.append(asked)
            let given: Bool = try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { asked.answer = $0 }
            } onCancel: {
                Task { @MainActor in
                    asked.answer?.resume(throwing: CancellationError())
                    asked.answer = nil
                }
            }
            asked.given = given
            p.history = given
            return given
        }
    }

    func answer(_ l: AskPanel.Said.Leave, _ given: Bool) {
        l.given = given
        l.answer?.resume(returning: given)
        l.answer = nil
    }

    /// Uses a tool, shows it, and tells the assistant what came of it.
    private func use(_ p: AskPanel, _ c: Call) async throws -> JSON {
        let args = (try? JSON.parse(c.arguments))?.fields ?? JSON.Fields()
        guard let tool = TOOLS.first(where: { $0.name == c.name }) else { return o(("error", "There is no tool called \(c.name).")) }
        let label = self.label(c.name, args, p)
        // The history is asked for before it is read.
        var allowed = true
        if tool.private { allowed = try await leave(p, label) }
        let use = Said.Use(c.name, label.capitalizedFirst, args.map { "\($0.key): \($0.value.content ?? $0.value.toString())" }.joined(separator: " · "))
        p.said.append(use)
        if !allowed {
            use.told = string(.ask_refused)
            use.done = true
            return o(("error", "The person did not allow reading their history."))
        }
        do {
            let out = try await run(p, c.name, args, use)
            use.done = true
            return out
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            use.failure = error.failure
            use.done = true
            // Not even AccuWeather's refusal is given to the model: its terms keep what it answers from AI models.
            let told = c.name == "weather" ? nil : (error as? ServiceException)?.message
            return o(("error", told ?? "BeyondMaps: \(graph.words.failure(error.failure))"))
        }
    }

    /// What the person reads while a tool is used: « café » près de toi, À vélo vers la gare.
    private func label(_ name: String, _ a: JSON.Fields, _ p: AskPanel) -> String {
        func spot(_ key: String) -> String { a.str(key).map { word($0, p) } ?? string(.ask_you) }
        switch name {
        case "map_context": return string(.ask_use_map)
        case "where_am_i": return string(.ask_use_here)
        case "address": return string(.ask_use_address, spot("place"))
        case "what_is_here": return string(.ask_use_around, spot("place"))
        case "search_places": return string(.ask_use_search, a.str("query") ?? "", spot("near"))
        case "place_details": return string(.ask_use_details, spot("place"))
        case "directions":
            let key: Texts =
                switch a.str("mode") {
                case "transit": .ask_use_transit
                case "walk": .ask_use_walk
                case "cycle": .ask_use_cycle
                default: .ask_use_drive
                }
            return string(key, spot("to"))
        case "departures": return string(.ask_use_departures, spot("at"))
        case "shared_vehicles": return string(.ask_use_rentals, spot("near"))
        case "traffic": return string(.ask_use_traffic, spot("near"))
        case "reach": return string(.ask_use_reach, a.int("minutes") ?? 15, spot("from"))
        case "saved_places": return string(.ask_use_saved)
        case "history_day": return string(.ask_use_day, a.str("date").map { text in LocalDate.parse(text).map { dayOf($0, graph.locale) } ?? text } ?? "")
        case "year_summary": return string(yearInSeason() ? .ask_use_year : .ask_use_year_plain, a.int("year") ?? LocalDate.now().year)
        case "show_on_map": return string(.ask_use_show, spot("place"))
        case "weather": return string(.ask_use_weather, spot("place"))
        default: return name
        }
    }

    /// A place as the person would say it: `toi`, `la maison`, `#2`… or as written.
    private func word(_ text: String, _ p: AskPanel) -> String {
        switch Reference.of(text) {
        case .Here: string(.ask_you)
        case .Shown: string(.ask_the_map)
        case .Home: string(.home)
        case .Work: string(.work)
        case .Result(let index): p.places[safe: index - 1]?.best.name ?? text
        default: text.take(40)
        }
    }

    // ----- Places named in a question -----

    fileprivate struct Spot {
        let name: String?
        let at: LatLon
        let found: Found?

        init(_ name: String?, _ at: LatLon, _ found: Found? = nil) {
            self.name = name
            self.at = at
            self.found = found
        }
    }

    /// The place a tool's argument names, found as the app would find it.
    private func locate(_ text: String?, _ p: AskPanel, _ otherwise: Reference = .Here) async throws -> Spot {
        let saved = graph.saved.items.value
        switch text?.isBlank != false ? otherwise : Reference.of(text) {
        case .Here:
            if let at = fix.value?.position { return Spot(nil, at) }
            if let c = map.center { return Spot(string(.ask_the_map), c) }
            throw missing("no position")
        case .Shown:
            guard let c = map.center else { throw missing("no map") }
            return Spot(string(.ask_the_map), c)
        case .Home:
            guard let s = saved.first(where: { $0.role == .Home }) else { throw missing("no home saved") }
            return Spot(s.name, s.position)
        case .Work:
            guard let s = saved.first(where: { $0.role == .Work }) else { throw missing("no work saved") }
            return Spot(s.name, s.position)
        case .At(let at):
            return Spot(nil, at)
        case .Result(let index):
            guard let f = p.places[safe: index - 1] else { throw missing("no place #\(index)") }
            return Spot(f.best.name, f.best.entrance ?? f.best.position, f)
        case .Named(let named):
            let name = named.folded()
            if let s = saved.first(where: { $0.name.folded() == name }) { return Spot(s.name, s.position) }
            if let f = p.places.first(where: { $0.best.name.folded() == name }) { return Spot(f.best.name, f.best.entrance ?? f.best.position, f) }
            let near = fix.value?.position ?? map.center
            let places = graph.places
            let result: SearchResult? = try await withTimeoutOrNil(12_000) { () async -> SearchResult? in
                for await r in places.search(named, near) where !r.waiting { return r }
                return nil
            } ?? nil
            guard let found = result?.places.first else { throw missing("nothing found for \(named)") }
            return Spot(found.best.name, found.best.entrance ?? found.best.position, found)
        }
    }

    /// The address of a point by each service, and whether they agree.
    private func addresses(_ at: LatLon) async throws -> JSON {
        let places = graph.places
        let found: Found? = try await withTimeoutOrNil(10_000) { try await places.address(at) } ?? nil
        let by = Service.allCases.compactMap { s in found?.by[s].map { (s.label, $0.where ?? $0.name) } }
        let agree = by.map { $0.1.folded().take(24) }.distinct().count <= 1
        return o(("address", found?.best.where ?? found?.best.name), ("by_service", fields(by)), ("services_agree", agree))
    }

    // ----- The tools -----

    private func run(_ p: AskPanel, _ name: String, _ a: JSON.Fields, _ use: Said.Use) async throws -> JSON {
        switch name {
        case "map_context":
            let below = stack[safe: stack.count - 2]
            let looking: JSON? =
                switch below {
                case let b as PlacePanel:
                    o(
                        ("place", b.found.best.name), ("kind", b.found.best.kind.rawValue), ("category", b.found.best.category), ("address", b.found.best.where), ("position", round(b.found.best.position)),
                        ("services", Service.allCases.filter(b.found.services.contains).map(\.label))
                    )
                case let b as DirectionsPanel:
                    b.route.map { r in
                        o(("route", "\(b.mode.rawValue.lowercased()) to \(b.stops.last.flatMap { $0?.name } ?? "null")"), ("duration_min", (r.durationS / 60).roundToInt()), ("distance_m", meters(r.distanceM)), ("via", r.summary))
                    }
                case let b as StopPanel:
                    o(("stop", b.name), ("position", round(b.position)))
                case let b as RentalPanel:
                    o(("shared_vehicles", b.rental.station ?? b.rental.operator.name), ("operator", b.rental.operator.name))
                case let b as TimelinePanel:
                    o(("history_day", b.date.toString()))
                case let b as YearPanel:
                    o(("year", b.year))
                default:
                    nil
                }
            let center = map.center
            use.told = center.map { String(format: "%.4f, %.4f", locale: graph.locale, $0.lat, $0.lon) }
            let away = (fix.value?.position).flatMap { here in center.map { meters(Geodesy.distance(here, $0)) } }
            return o(
                ("map_center", center.map { round($0) }), ("zoom", Double((map.zoom * 10).roundToInt()) / 10), ("view", settings.value.view.rawValue.lowercased()),
                ("base_map", graph.styles.shown(settings.value.base).rawValue), ("looking_at", looking), ("position_known", fix.value != nil),
                ("person_to_center_m", away)
            )
        case "where_am_i":
            guard let f = fix.value else { throw missing("the position is not known: location off or not allowed") }
            look(f.position)
            let said = try await addresses(f.position)
            use.told = said.fields?.str("address")
            return o(
                ("position", round(f.position)), ("accuracy_m", f.accuracyM?.roundToInt()), ("speed_kmh", f.speed.map { ($0 * 3.6).roundToInt() }), ("heading_deg", f.course?.roundToInt()),
                ("altitude_m", f.altitudeM?.roundToInt()), ("source", f.provider), ("address", said)
            )
        case "address":
            let spot = try await locate(a.str("place"), p)
            look(spot.at)
            let said = try await addresses(spot.at)
            use.told = said.fields?.str("address")
            return said
        case "what_is_here":
            let spot = try await locate(a.str("place"), p)
            look(spot.at)
            let points = graph.points
            let info: PointInfo? = try await withTimeoutOrNil(12_000) { () async -> PointInfo? in
                for await i in points.at(spot.at) where !i.waiting { return i }
                return nil
            } ?? nil
            let sun = Sun.on(LocalDate.now(), spot.at)
            let zone = ZoneId.systemDefault()
            use.told = info?.around.first { $0.name != nil }?.name
            let words = graph.words
            let heights = info.map { i in fields(Service.allCases.compactMap { s in i.heights[s].map { (s.label, $0.roundToInt()) } }) }
            let around = info.map { i in
                i.around.take(25).map { n in o(("name", n.name), ("what", n.kind ?? n.trait.rawValue), ("distance_m", meters(n.distance)), ("services", Service.allCases.filter(n.by.contains).map(\.label))) }
            }
            let failed = info.map { i in fields(Service.allCases.compactMap { s in i.failed[s].map { (s.label, words.failure($0)) } }) }
            return o(
                ("point", round(spot.at)), ("dms", spot.at.dms()), ("plus_code", Grids.plusCode(spot.at)),
                ("utm", Grids.utm(spot.at).map { "\($0.zone) \($0.east.roundToInt()) \($0.north.roundToInt())" }),
                ("lambert93", Grids.lambert93(spot.at).map { "\($0.east.roundToInt()) \($0.north.roundToInt())" }),
                ("elevation_m_by_service", heights), ("around", around), ("services_failed", failed),
                ("sunrise", sun.rise.map { String(format: "%02d:%02d", $0.atZone(zone).hour, $0.atZone(zone).minute) }),
                ("sunset", sun.set.map { String(format: "%02d:%02d", $0.atZone(zone).hour, $0.atZone(zone).minute) })
            )
        case "search_places":
            let near = try await locate(a.str("near"), p)
            guard let query = a.str("query") else { throw missing("nothing to look for") }
            let places = graph.places
            let result: SearchResult? = try await withTimeoutOrNil(14_000) { () async -> SearchResult? in
                for await r in places.search(query, near.at) where !r.waiting { return r }
                return nil
            } ?? nil
            var list = result?.places ?? []
            // A word may match a place across the world: those around are kept when there are any.
            let close = list.filter { Geodesy.quick($0.best.position, near.at) <= 50_000 }
            if !close.isEmpty { list = close }
            let now = ZonedDateTime.now()
            // None is open: those that are closed are told, with when they open, rather than nothing.
            let shut = a.yes("open_now") && !list.isEmpty && list.allSatisfy { $0.best.hours?.status(now).isOpen == false }
            if a.yes("open_now") && !shut { list = list.filter { $0.best.hours?.status(now).isOpen != false } }
            list = list.take(8)
            p.places = list
            use.shown = .Places(list)
            use.told = plural(.ask_places, list.count, list.count)
            let me = near.name == nil ? fix.value?.position : nil
            if !list.isEmpty { map.fit(list.map(\.best.position) + [me].compactMap { $0 }, maxZoom: 16) }
            let found = list.enumerated().map { i, f in
                let b = f.best
                return o(
                    ("n", i + 1), ("name", b.name), ("what", b.category ?? b.kind.rawValue), ("address", b.where), ("distance_m", meters(Geodesy.distance(near.at, b.position))),
                    ("open_now", b.hours?.status(now).isOpen), ("opens", b.hours.flatMap { opens($0, now) }), ("rating", b.rating), ("services", Service.allCases.filter(f.services.contains).map(\.label))
                )
            }
            return o(("near", near.name ?? "the person"), ("none_open_now", shut ? true : nil), ("places", found))
        case "place_details":
            let spot = try await locate(a.str("place"), p)
            let places = graph.places
            let asked = spot.found ?? Found.of(Place(name: spot.name ?? "", position: spot.at, kind: .Place, service: nil))
            let described: Found? = try await withTimeoutOrNil(12_000) { try await places.describe(asked) }
            guard let found = described ?? spot.found else { throw missing("no details") }
            let b = found.best
            // The places keep their numbers: the one described takes the place of what it was, or comes last.
            if let i = p.places.firstIndex(where: { $0 == spot.found }) { p.places[i] = found } else { p.places.append(found) }
            use.shown = .Places([found])
            use.told = b.name
            let now = ZonedDateTime.now()
            let hours = b.hours.map { h in fields(DayOfWeek.allCases.map { d in ("\(d)".lowercased(), (h.ranges(d).isEmpty ? ["closed"] : h.ranges(d)).joined(separator: ", ")) }) }
            return o(
                ("name", b.name), ("what", b.category ?? b.kind.rawValue), ("address", b.where), ("phone", b.phone), ("website", b.website), ("rating", b.rating), ("reviews", b.reviews),
                ("price", b.price), ("open_now", b.hours?.status(now).isOpen), ("opens", b.hours.flatMap { opens($0, now) }),
                ("hours", hours),
                ("services", Service.allCases.filter(found.services.contains).map(\.label)),
                ("distance_from_person_m", fix.value.map { meters(Geodesy.distance($0.position, b.position)) })
            )
        case "directions":
            let from = try await locate(a.str("from"), p)
            let to = try await locate(a.str("to"), p, .Shown)
            let mode: TravelMode =
                switch a.str("mode") {
                case "transit": .Transit
                case "walk": .Walk
                case "cycle": .Cycle
                default: .Drive
                }
            let timing = a.str("arrive_by").flatMap(moment).map { Timing.ArriveBy($0) } ?? a.str("leave_at").flatMap(moment).map { Timing.DepartAt($0) } ?? .Now
            let request = graph.request([from.at, to.at], mode, timing)
            // Every service's ways, as many as answer within a few seconds.
            let routes = graph.routes
            var list: [Route] = []
            _ = try await withTimeoutOrNil(9_000) { for try await found in routes.all(request) { list = found } }
            if list.isEmpty { list = try await routes.routes(request) }
            if list.isEmpty { throw missing("no route") }
            p.routes = list
            use.shown = .Routes(list: list, from: RouteStop(name: from.name, position: from.at), to: RouteStop(name: to.name, position: to.at), mode: mode)
            use.told = Format.duration(list[0].durationS)
            map.fit(list[0].geometry)
            let car = settings.value.car
            let first = list[0]
            // What each service says of the first way, or of its own quickest when it gives another.
            let services: [(String, JSON)] = list.flatMap { $0.said.map(\.router) }.distinct().compactMap { router in
                let own = first.said.first { $0.router == router }
                guard let e = own ?? list.compactMap({ r in r.said.first { $0.router == router } }).minBy(\.durationS) else { return nil }
                return (router.label, o(("duration_min", (e.durationS / 60).roundToInt()), ("distance_m", meters(e.distanceM)), ("same_way_as_first", own != nil)))
            }
            return o(
                ("from", from.name ?? "the person"), ("to", to.name), ("mode", mode.rawValue.lowercased()),
                ("routes", list.take(3).map { brief($0, car) }),
                ("services", services.count > 1 ? fields(services) : nil)
            )
        case "departures":
            let spot = try await locate(a.str("at"), p)
            let list = try await graph.transit.departures(spot.at, 300, 50)
            guard let board = Boards.near(list, spot.at, { self.lines($0) }) else { throw missing("no departures near \(spot.name ?? "here")") }
            use.shown = .Lines(board)
            use.told = board.stop
            let f = graph.format
            let lines = board.lines.take(10).map { l in
                let next = l.next.filter { $0.time.isAfter(Instant.now().minusSeconds(60)) }.take(3).map { d in
                    o(("time", f.time(d.time)), ("real_time", d.realtime), ("delay_min", d.delay), ("cancelled", d.cancelled ? true : nil))
                }
                return o(("line", l.line), ("towards", l.headsign), ("next", next), ("disruptions", l.told.here.isEmpty ? nil : l.told.here.map(\.alert.title)))
            }
            return o(("stop", board.stop), ("distance_m", meters(Geodesy.distance(spot.at, board.position))), ("lines", lines))
        case "shared_vehicles":
            let spot = try await locate(a.str("near"), p)
            let all = try await graph.transit.rentals(spot.at, RENTALS_AROUND_M)
            let near = Rentals.nearest(all, spot.at)
            p.rentals = all
            use.shown = .Rentals(near)
            use.told = plural(.ask_spots, near.count, near.count)
            let spots = near.take(8).map { r in
                o(
                    ("operator", r.operator.name), ("station", r.station), ("vehicles", r.fleet.map { "\($0.count) \($0.ride.rawValue.lowercased())\($0.electric ? " electric" : "")" }),
                    ("free_docks", r.docks), ("distance_m", meters(Geodesy.distance(spot.at, r.at)))
                )
            }
            return o(("near", spot.name ?? "the person"), ("spots", spots))
        case "traffic":
            let spot = try await locate(a.str("near"), p)
            let area = Geodesy.boundsAround(spot.at, 5_000.0)
            let incidents = try await graph.incidents.within(area).sortedBy { Geodesy.quick($0.at, spot.at) }.take(12)
            use.told = plural(.incidents, incidents.count, incidents.count)
            let told = incidents.map { i in
                o(("what", i.kind), ("text", i.text), ("road", i.road), ("delay_min", i.delayS.map { ($0 / 60).roundToInt() }), ("distance_m", meters(Geodesy.distance(spot.at, i.at))))
            }
            return o(("near", spot.name ?? "the person"), ("incidents", told))
        case "reach":
            let spot = try await locate(a.str("from"), p)
            let minutes = (a.int("minutes") ?? 15).clamped(5, 60)
            let mode: TravelMode =
                switch a.str("mode") {
                case "transit": .Transit
                case "walk": .Walk
                case "cycle": .Cycle
                default: .Drive
                }
            let reach = try await graph.reach.find(spot.at, mode, minutes)
            p.reach = reach
            let points = reach.areas.flatMap { $0 }.flatMap { $0 }
            if !points.isEmpty { map.fit(points, maxZoom: 15) }
            use.told = string(.ask_reach_told, minutes)
            let far = reach.areas.last?.flatMap { $0 }.map { Geodesy.distance(spot.at, $0) }.max()
            let stops = reach.stops.sortedBy(\.minutes).take(20).map { o(("name", $0.name), ("minutes", $0.minutes)) }
            return o(("from", spot.name ?? "the person"), ("minutes", minutes), ("mode", mode.rawValue.lowercased()), ("farthest_m", far.map { meters($0) }), ("stops", stops.isEmpty ? nil : stops))
        case "saved_places":
            let all = graph.saved.items.value
            use.told = plural(.ask_places, all.count, all.count)
            let here = fix.value?.position
            return o(("places", all.map { s in o(("name", s.name), ("role", s.role.rawValue.lowercased()), ("address", s.where), ("distance_from_person_m", here.map { meters(Geodesy.distance($0, s.position)) })) }))
        case "history_day":
            guard let date = a.str("date").flatMap({ LocalDate.parse($0) }) else { throw missing("no date") }
            let days = graph.days!
            let read = try await withTimeoutOrNil(15_000) { () async -> DayStory? in
                var last: DayStory?
                for await story in days.of(date) { last = story }
                return last
            }
            guard let story = read ?? nil else { throw missing("the day could not be read") }
            use.shown = .Day(date)
            let f = graph.format
            func clock(_ t: Int) -> String { f.time(Instant.ofEpochMilli(t), .systemDefault()) }
            use.told = f.distance(story.totals.allMeters).description
            let episodes: [JSON] = story.episodes.compactMap { e in
                if let v = e as? Visit {
                    return o(("place", v.name ?? v.where), ("role", v.role?.rawValue.lowercased()), ("from", clock(v.stretch.from)), ("to", clock(v.stretch.to)))
                }
                if let t = e as? Trip {
                    return o(("trip", t.stretch.travel.rawValue.lowercased()), ("line", t.line?.name), ("from", clock(t.stretch.from)), ("to", clock(t.stretch.to)), ("distance_m", meters(t.stretch.meters)))
                }
                return nil
            }
            return o(("date", date.toString()), ("recorded", !story.empty), ("distance_m", meters(story.totals.allMeters)), ("episodes", episodes))
        case "year_summary":
            let year = a.int("year") ?? LocalDate.now().year
            let days = graph.days!
            let read = try await withTimeoutOrNil(45_000) { () async -> YearStory? in
                for await story in days.year(year) where story.read == nil { return story }
                return nil
            }
            guard let story = read ?? nil else { throw missing("the year could not be read in time") }
            let y = story.year
            use.shown = .Year(year)
            use.told = graph.format.distance(y.totals.allMeters).description
            let f = graph.format
            let ways: [(String, Int)] = Travel.allCases.compactMap { t in t == .Unknown ? nil : y.totals.meters[t].map { (t.rawValue.lowercased(), meters($0)) } }
            let places: [JSON] = story.haunts.take(6).map { o(("name", $0.name), ("visits", $0.times), ("hours", ($0.seconds / 3600).roundToInt())) }
            let lines: [JSON] = y.lines.take(6).map { o(("line", $0.line.name), ("rides", $0.times)) }
            let longest: JSON? = y.longest.map { o(("date", $0.day.toString()), ("distance_m", meters($0.meters))) }
            let farthest: JSON? = y.farthest.map { o(("date", $0.day.toString()), ("distance_m", meters($0.meters)), ("town", story.far)) }
            let best: [(String, JSON)] = records(y).map { r in (string(r.name), o(("value", r.best.value.roundToInt()), ("date", r.best.day.toString()), ("way", r.best.travel?.rawValue.lowercased()))) }
            let streak: JSON? = y.streak.map { o(("days", $0.days), ("from", $0.first.toString())) }
            let away: [JSON] = story.away.take(6).map { o(("town", $0.first), ("nights", $0.second)) }
            let sojourn: JSON? = y.sojourn.map { o(("nights", $0.nights), ("from", $0.first.minusDays(1).toString()), ("town", story.sojourn)) }
            let usual: JSON? = y.usual.map { u in o(("times", u.times), ("hours", (u.seconds / 3600).roundToInt()), ("way", u.travel.rawValue.lowercased()), ("between", story.usual.map { [$0.first, $0.second] })) }
            return o(
                ("year", year), ("distance_m", meters(y.totals.allMeters)), ("hours_moving", (y.totals.allSeconds / 3600).roundToInt()), ("days_recorded", y.days.count), ("days_out", y.out), ("trips", y.trips),
                ("by_way", fields(ways)), ("places", y.spots.count), ("towns", story.towns.take(10)), ("top_places", places), ("lines", lines), ("longest_day", longest), ("farthest_from_home", farthest),
                ("records", fields(best)), ("busiest_weekday", bestWeekday(y).map { String(describing: DayOfWeek.of($0 + 1)).lowercased() }), ("usual_departure_hour", peakHour(y)),
                ("share_of_time_at_home", y.atHome.map { ($0 * 100).roundToInt() }), ("most_days_out_in_a_row", streak), ("nights_at_home", y.nights.values.filter { $0 }.count), ("nights_away", y.nightsAway),
                ("nights_away_by_town", away), ("longest_stay_away", sojourn), ("trip_made_most_often", usual), ("distance_text", f.distance(y.totals.allMeters).description)
            )
        case "weather":
            let spot = try await locate(a.str("place"), p)
            let place = try await graph.weather.place(spot.at)
            let now = try await graph.weather.now(place)
            use.shown = .Sky(at: spot.at, glance: Glance(place: place, now: now))
            // The town AccuWeather answers for, when it is not the name that was asked.
            use.told = spot.name.map { place.label.caseInsensitiveCompare($0) == .orderedSame } == true ? nil : place.label
            return skyShown(spot.name)
        case "show_on_map":
            let spot = try await locate(a.str("place"), p)
            map.goTo(spot.at, Double(a.int("zoom") ?? 16).clamped(3.0, 18.0))
            use.told = spot.name
            return o(("shown", spot.name ?? "the point"), ("point", round(spot.at)))
        default:
            return o(("error", "unknown tool"))
        }
    }

    /// The map goes to the point a tool is about, close enough to see what is there.
    private func look(_ at: LatLon) { map.goTo(at, max(map.zoom, 16.0)) }

    /// A route in a few figures, for the assistant: what it needs to compare and tell.
    private func brief(_ r: Route, _ car: Emissions.Car) -> JSON {
        let f = graph.format
        // The services that give this same way, and the time each says it takes.
        let by = r.said.isEmpty ? nil : fields(r.said.map { ($0.router.label, ($0.durationS / 60).roundToInt()) })
        let legs = r.legs.filter { !$0.isWalk || $0.seconds >= 120 }.map { l in
            o(
                ("way", l.isWalk ? "walk" : l.mode.lowercased()), ("line", l.line), ("towards", l.headsign), ("from", l.from.name), ("to", l.to.name),
                ("leaves", f.time(l.departure)), ("arrives", f.time(l.arrival)), ("delay_min", l.delay), ("cancelled", l.cancelled ? true : nil),
                ("disruptions", l.told.here.isEmpty ? nil : l.told.here.map(\.alert.title))
            )
        }
        let late = r.typicalS.map { ((r.durationS - $0) / 60).roundToInt() }.flatMap { $0 != 0 ? $0 : nil }
        return o(
            ("duration_min", (r.durationS / 60).roundToInt()), ("distance_m", meters(r.distanceM)), ("arrival", f.time(r.arrivalAt(Instant.now()))),
            ("departure", r.departure.map { f.time($0) }), ("via", r.summary.orNil), ("co2e_g", Emissions.of(r, car)?.roundToInt()),
            ("late_vs_usual_min", late), ("toll", r.toll.map { "\($0.amount) \($0.currency)" } ?? (r.hasToll ? "yes" : nil)),
            ("incidents", r.incidents.isEmpty ? nil : r.incidents.count), ("quiet_by_bike", r.quiet ? true : nil), ("transfers", r.legs.isEmpty ? nil : r.transfers),
            ("by", by),
            ("legs", legs.isEmpty ? nil : legs)
        )
    }
}
