import Foundation

/// Where the phone is, as one would say it. Times in milliseconds since 1970.
struct Here: Hashable, Copying {
    var fix: Fix

    /// When the phone was last known to be there.
    var at: Int

    /// The one of the person's own places this is.
    var place: SavedPlace? = nil
    var address: Place? = nil

    /// Since when they have not moved; nil on the way.
    var still: Int? = nil

    var street: String? { address.map { $0.address.line ?? $0.name } }

    /// What to call it: the name they gave it, else the street, else the figures.
    var title: String { place?.name ?? street ?? fix.position.decimal() }

    /// What goes under the title without repeating it.
    var under: String? { place != nil ? street : address?.address.town ?? address?.address.area }

    /// Meters per second when it is a movement, and not the trembling of the position.
    var speed: Double? { fix.speed.flatMap { $0 >= 0.8 && still == nil ? $0 : nil } }
}

/// Puts the positions of the phone into words, for the people it is shared with. One service is asked for the address,
/// and only after a real move.
@MainActor
final class Presence {
    private let prefs: Prefs
    private let places: StateFlow<[SavedPlace]>

    /// Somebody reads the words: without it, no address is asked for.
    private let read: () -> Bool
    private let address: (LatLon) async throws -> Place?
    private let clock: () -> Int
    private let uptime: () -> Int
    private let _here = MutableStateFlow<Here?>(nil)
    var here: StateFlow<Here?> { _here }

    /// Where they stopped, and when: kept when the app is closed, or each update would start the stay again.
    private var anchor: Pair<LatLon, Int>?

    /// The position the address is of.
    private var asked: LatLon?
    private var askedAt = 0
    private var words: Pair<LatLon, Place>?

    init(_ prefs: Prefs, _ places: StateFlow<[SavedPlace]>, _ read: @escaping () -> Bool, _ address: @escaping (LatLon) async throws -> Place?, clock: @escaping () -> Int = currentTimeMillis, uptime: @escaping () -> Int = elapsedRealtime) {
        self.prefs = prefs
        self.places = places
        self.read = read
        self.address = address
        self.clock = clock
        self.uptime = uptime
        anchor = prefs.getString("anchor", nil).flatMap { kept in
            let p = kept.components(separatedBy: " ")
            guard p.count > 2, let lat = Double(p[0]), let lon = Double(p[1]), let at = Int(p[2]), let position = LatLon.of(lat, lon) else { return nil }
            return Pair(position, at)
        }
    }

    func take(_ fix: Fix) {
        let at = clock() - max(uptime() - fix.elapsedMs, 0)
        let vague = fix.accuracyM ?? 100.0
        let before = anchor
        if before == nil || Geodesy.quick(before!.first, fix.position) > max(60.0, vague + 25) || at < before!.second {
            anchor = Pair(fix.position, at)
            prefs.putString("anchor", "\(fix.position.lat) \(fix.position.lon) \(at)")
        }
        let still = anchor.flatMap { at - $0.second >= Presence.STILL_MS ? $0.second : nil }
        let last = _here.value
        // At rest, a rough position now and then only confirms the good one.
        let best: Fix =
            if let last, still != nil, last.still != nil, vague > (last.fix.accuracyM ?? 100.0), Geodesy.quick(last.fix.position, fix.position) < vague + 25 {
                Fix(
                    position: last.fix.position, accuracyM: last.fix.accuracyM, speed: nil, course: nil, altitudeM: last.fix.altitudeM, altitudeAccuracyM: last.fix.altitudeAccuracyM,
                    provider: last.fix.provider, elapsedMs: fix.elapsedMs
                )
            } else {
                fix
            }
        _here.value = Here(fix: best, at: at, place: own(best.position), address: words.flatMap { Geodesy.quick($0.first, best.position) < max(120.0 + (best.speed ?? 0.0) * 20, best.accuracyM ?? 0.0) ? $0.second : nil }, still: still)
        ask(best, still != nil)
    }

    private func own(_ at: LatLon) -> SavedPlace? {
        places.value.filter { $0.role != .Parked && Geodesy.quick($0.position, at) < ($0.role == .Favorite ? 50 : 80) }.minBy { Geodesy.quick($0.position, at) }
    }

    /// Asks for the address of a position, when it is worth it: a real move since the last one, and not at each corner on the road.
    private func ask(_ fix: Fix, _ still: Bool) {
        let vague = fix.accuracyM ?? 1_000.0
        if !read() || vague > 200 { return }
        let now = clock()
        let fast = (fix.speed ?? 0.0) > 4
        let moved = asked.map { Geodesy.quick($0, fix.position) } ?? Double.greatestFiniteMagnitude
        if moved < max(fast ? 60.0 : 20.0, vague * 0.7) || now - askedAt < (fast ? 15_000 : still ? 60_000 : 8_000) { return }
        asked = fix.position
        askedAt = now
        let at = fix.position
        let address = address
        Task {
            let found: Place? = (try? await attempt(10_000, { try await address(at) }))?.value ?? nil
            if asked != at { return }
            // Asked again at the next position, a little later.
            guard let found else {
                asked = nil
                return
            }
            words = Pair(at, found)
            _here.value = _here.value?.copy { $0.address = found }
        }
    }

    /// Asks for the words now, for someone who has just begun to read them.
    func refresh() {
        if let h = _here.value { ask(h.fix, h.still != nil) }
    }

    /// Standing still for a red light is not staying.
    private static let STILL_MS = 180_000
}
