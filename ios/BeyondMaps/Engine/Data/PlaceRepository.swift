import Foundation

/// How one service did on a question.
enum Reply: Hashable {
    case Gave(count: Int)
    case Failed(failure: Failure)
}

struct SearchResult: Hashable {
    let places: [Found]
    let replies: [Service: Reply]

    /// Some services have not answered yet.
    let waiting: Bool

    /// The services in the order they answered.
    let order: [Service]

    init(places: [Found], replies: [Service: Reply], waiting: Bool, order: [Service]? = nil) {
        self.places = places
        self.replies = replies
        self.waiting = waiting
        self.order = order ?? Service.allCases.filter { replies[$0] != nil }
    }

    /// The replies in the order they came.
    var answers: [(service: Service, reply: Reply)] { order.compactMap { s in replies[s].map { (s, $0) } } }

    /// The reason to give when there is nothing to show: none when a service did answer.
    var failure: Failure? {
        let all = answers
        guard let first = all.first, case .Failed(let failure) = first.reply else { return nil }
        for answer in all { if case .Gave = answer.reply { return nil } }
        return failure
    }
}

/// A value that may itself be nil, told apart from no value at all.
private struct Held<T> {
    let value: T
}

/// Runs `block`, turning a failure into a value. Cancellation goes through.
func attempt<T>(_ limitMs: Int, _ block: @escaping () async throws -> T) async throws -> Result<T, Error> {
    do {
        guard let held = try await withTimeoutOrNil(limitMs, { Held(value: try await block()) }) else {
            try Task.checkCancellation()
            return .failure(ServiceException(.Timeout, "request"))
        }
        return .success(held.value)
    } catch is CancellationError {
        throw CancellationError()
    } catch let e as ServiceException {
        return .failure(e)
    } catch {
        // An answer of an unforeseen shape is that service's failure, not the app's.
        return .failure(ServiceException(.BadAnswer, "request", "\(error)"))
    }
}

extension Error {
    var failure: Failure { (self as? ServiceException)?.failure ?? .BadAnswer }
}

extension Result {
    /// The value, or nil for a failure.
    var value: Success? { try? get() }
}

/// Puts a question about places to the four services at once, and makes one answer of theirs.
final class PlaceRepository {
    private let mapbox: MapboxPlaces
    private let here: HerePlaces
    private let tomtom: TomTomPlaces
    private let esri: EsriPlaces
    private let services: [PlaceService]
    private var available: [PlaceService] { services.filter(\.available) }

    init(_ mapbox: MapboxPlaces, _ here: HerePlaces, _ tomtom: TomTomPlaces, _ esri: EsriPlaces) {
        self.mapbox = mapbox
        self.here = here
        self.tomtom = tomtom
        self.esri = esri
        services = [mapbox, here, tomtom, esri]
    }

    /// The services that can be asked: those with a key.
    var asked: Set<Service> { Set(available.map(\.service)) }

    /// What the services have said so far, written by one at a time.
    private final class Answers: @unchecked Sendable {
        private let lock = NSLock()
        var lists: [Service: [Place]] = [:]
        var replies: [Service: Reply] = [:]
        var order: [Service] = []

        func locked<T>(_ work: (Answers) -> T) -> T {
            lock.lock()
            defer { lock.unlock() }
            return work(self)
        }
    }

    /// Asks every service. The first result comes when all have answered or after `GRACE_MS`, whichever is first; later
    /// answers complete it.
    private func askAll(_ lead: Service, _ arrange: @escaping ([Found]) -> [Found] = { $0 }, _ ask: @escaping (PlaceService) async throws -> [Place]) -> AsyncStream<SearchResult> {
        let all = available
        return AsyncStream { continuation in
            let task = Task {
                if all.isEmpty {
                    continuation.yield(SearchResult(places: [], replies: [.Mapbox: .Failed(failure: .NoKey)], waiting: false))
                    continuation.finish()
                    return
                }
                let answers = Answers()
                let started = DispatchTime.now().uptimeNanoseconds
                func publish(_ a: Answers) { continuation.yield(SearchResult(places: arrange(Agreement.merge(a.lists, lead)), replies: a.replies, waiting: a.replies.count < all.count, order: a.order)) }
                await withTaskGroup(of: Bool.self) { group in
                    group.addTask {
                        try? await delay(PlaceRepository.GRACE_MS)
                        if Task.isCancelled { return false }
                        answers.locked { a in if a.lists.values.contains(where: { !$0.isEmpty }) && a.replies.count < all.count { publish(a) } }
                        return false
                    }
                    for service in all {
                        group.addTask {
                            guard let answer = try? await attempt(PlaceRepository.LIMIT_MS, { try await ask(service) }) else { return true }
                            answers.locked { a in
                                switch answer {
                                case .success(let list):
                                    a.lists[service.service] = list
                                    a.replies[service.service] = .Gave(count: list.count)
                                case .failure(let e):
                                    a.replies[service.service] = .Failed(failure: e.failure)
                                }
                                a.order.append(service.service)
                                let late = (DispatchTime.now().uptimeNanoseconds - started) / 1_000_000 >= UInt64(PlaceRepository.GRACE_MS)
                                if a.replies.count == all.count || (late && (try? answer.get())?.isEmpty == false) { publish(a) }
                            }
                            return true
                        }
                    }
                    var answered = 0
                    for await service in group where service {
                        answered += 1
                        if answered == all.count { group.cancelAll() }
                    }
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    func search(_ text: String, _ near: LatLon?, _ within: Bounds? = nil) -> AsyncStream<SearchResult> {
        askAll(.Here, { [self] in nearby($0, near) }) { try await $0.search(text, near, within, $0.service == .Mapbox ? 10 : 20) }
    }

    func category(_ category: Category, _ name: String, _ center: LatLon, _ radiusM: Double) -> AsyncStream<SearchResult> {
        askAll(.Here, { list in list.filter { Geodesy.quick($0.best.position, center) <= radiusM * 1.1 }.sortedBy { Geodesy.quick($0.best.position, center) } }) {
            try await $0.category(category, name, center, radiusM, 40)
        }
    }

    /// Suggestions for what is being typed: HERE's, with Mapbox's places and addresses.
    func suggest(_ text: String, _ near: LatLon?) async throws -> [Suggestion] {
        async let fromHere = attempt(PlaceRepository.SUGGEST_MS) { try await self.here.suggest(text, near) }
        async let places = attempt(PlaceRepository.SUGGEST_MS) { try await self.mapbox.suggestPlaces(text, near) }
        async let addresses = attempt(PlaceRepository.SUGGEST_MS) { try await self.mapbox.suggestAddresses(text, near) }
        let hereAnswer = try await fromHere
        let placesAnswer = try await places
        let addressesAnswer = try await addresses
        let hereItems = (try? hereAnswer.get()) ?? []
        let hereAddresses = hereItems.filter { $0.second?.kind.isAddress == true }.count
        let mapboxPlaces = (try? placesAnswer.get()) ?? []
        let mapboxAddresses = (try? addressesAnswer.get()) ?? []
        // Typing an address and typing a name call for different orders: the service that recognised one decides.
        let address = text.contains { $0.isNumber } && (hereAddresses > 0 || mapboxAddresses.contains { $0.kind == .Address })
        let merged = Agreement.merge([.Here: hereItems.compactMap(\.second), .Mapbox: address ? mapboxAddresses + mapboxPlaces : mapboxPlaces + mapboxAddresses], .Here)
        if merged.isEmpty, case .failure(let e) = hereAnswer, case .failure = placesAnswer, case .failure = addressesAnswer { throw e }
        return hereItems.filter { $0.second == nil }.prefix(1).map { Suggestion.OfText($0.first) } + nearby(merged, near).prefix(9).map { Suggestion.OfPlace($0) }
    }

    /// Namesakes at the other end of the country go when there is one around the corner.
    private func nearby(_ list: [Found], _ near: LatLon?) -> [Found] {
        guard let near else { return list }
        func away(_ f: Found) -> Double { Geodesy.quick(f.best.position, near) }
        if !list.contains(where: { !$0.best.kind.isAddress && away($0) < 30_000 }) { return list }
        return list.filter { $0.best.kind.isAddress || away($0) < 150_000 }
    }

    /// Asks the services that have not spoken yet about a place, so that its facts can be compared. `within`: how far the
    /// answers may be, for places that share their name with the next one of their kind. `heard`: told of each answer as it comes.
    func describe(_ found: Found, _ within: Double = .greatestFiniteMagnitude, heard: @escaping @MainActor (Service) -> Void = { _ in }) async throws -> Found {
        let place = found.best
        if place.kind.isAddress { return found }
        let others = available.filter { found.by[$0.service] == nil }
        let more: [Service: Place] = try await withThrowingTaskGroup(of: (Service, Place)?.self) { group in
            for service in others {
                group.addTask {
                    let answer = try await attempt(PlaceRepository.LIMIT_MS) { try await service.lookup(place.name, place.position) }
                    guard let list = try? answer.get(),
                          let chosen = list.filter({ c in (Agreement.same(place, c) || found.by.values.contains { Agreement.same($0, c) }) && Geodesy.quick(c.position, place.position) < within })
                              .min(by: { Geodesy.quick($0.position, place.position) < Geodesy.quick($1.position, place.position) }) else { return nil }
                    await heard(service.service)
                    return (service.service, chosen)
                }
            }
            var all: [Service: Place] = [:]
            for try await pair in group { if let (s, p) = pair { all[s] = p } }
            return all
        }
        var by: [Service: Place] = [:]
        for s in Service.allCases { if let p = found.by[s] ?? more[s] { by[s] = p } }
        if by.isEmpty { return found }
        let best = Agreement.best(by)
        // Picked on the map, it stays where it was touched.
        return Found(best: best.copy { $0.name = place.name; $0.kind = place.kind == .Place ? best.kind : place.kind; $0.position = found.by.isEmpty ? place.position : best.position }, by: by)
    }

    /// The address at a point, as the services see it.
    func address(_ at: LatLon, heard: @escaping @MainActor (Service) -> Void = { _ in }) async throws -> Found? {
        let answers: [(Service, Result<Place?, Error>)] = try await withThrowingTaskGroup(of: (Int, Service, Result<Place?, Error>).self) { group in
            for (i, s) in available.enumerated() {
                group.addTask {
                    let r = try await attempt(PlaceRepository.LIMIT_MS) { try await s.reverse(at) }
                    if case .success(let p) = r, p != nil { await heard(s.service) }
                    return (i, s.service, r)
                }
            }
            var all: [(Int, Service, Result<Place?, Error>)] = []
            for try await a in group { all.append(a) }
            return all.sortedBy { $0.0 }.map { ($0.1, $0.2) }
        }
        var by: [Service: Place] = [:]
        for (s, r) in answers { if case .success(let p?) = r { by[s] = p } }
        if by.isEmpty {
            for (_, r) in answers { if case .failure(let e) = r { throw e } }
            return nil
        }
        // An answer far from the point is about somewhere else.
        let close = by.filter { Geodesy.quick($0.value.position, at) < 150 }
        let near = close.isEmpty ? by : close
        return Found(best: Agreement.best(near), by: near)
    }

    /// The address at a point from one service only: the fewer who know where one has been, the better.
    func addressBy(_ at: LatLon, _ first: Service = .Here) async throws -> Place? {
        guard let service = available.first(where: { $0.service == first }) ?? available.first else { return nil }
        return try await service.reverse(at)
    }

    func extras(_ found: Found) async throws -> PlaceExtras? {
        guard let id = found.by[.Mapbox]?.sourceId else { return nil }
        if found.best.kind.isAddress { return nil }
        async let record = attempt(PlaceRepository.LIMIT_MS) { try await self.mapbox.extras(id) }
        async let rating = attempt(PlaceRepository.LIMIT_MS) { try await self.mapbox.rating(id) }
        let a = try? (try await record).get()
        let b = try? (try await rating).get()
        if a == nil && b == nil { return nil }
        return PlaceExtras(photos: (a?.photos ?? []).isEmpty ? b?.photos ?? [] : a!.photos, rating: b?.rating, attributes: a?.attributes ?? [], busy: a?.busy ?? [:], closedForGood: a?.closedForGood ?? false)
    }

    private static let GRACE_MS = 700
    private static let LIMIT_MS = 9_000
    private static let SUGGEST_MS = 4_000
}
