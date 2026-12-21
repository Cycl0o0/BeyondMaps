import CryptoKit
import Foundation

/// What a browser and this phone end with: the key they seal with, and four digits that only the two can work out.
final class Agreed {
    let key: Data
    let check: String

    init(key: Data, check: String) {
        self.key = key
        self.check = check
    }
}

/// A browser and this phone, brought together by a code the browser shows and the phone reads with its camera
/// (web/CONTRACT.md, "A browser and a phone"). The code is the browser's half of a key agreement, and the phone's half
/// goes back through the site, which so never has the key the two seal with.
enum Pairing {
    private static let ID = "beyondmaps/v1/pairing/id"
    private static let KEY = "beyondmaps/v1/pairing/key"
    private static let CHECK = "beyondmaps/v1/pairing/check"

    /// What the site calls a pairing. It comes from the code, which the site is never given.
    static func id(_ code: Data) -> String { Sealing.write(Sealing.derive(code, ID, 16)) }

    /// What something sealed belongs to: it cannot pass for something else, nor for another pairing's.
    static func about(_ id: String, _ name: String) -> String { "beyondmaps/v1/pairing/\(id)/\(name)" }

    /// A point written short (2 or 3 by whether y is even, then x), found again on the curve. Nil when it is on none.
    static func point(_ short: Data) -> P256.KeyAgreement.PublicKey? {
        if short.count != 33 || (short.first != 2 && short.first != 3) { return nil }
        return try? P256.KeyAgreement.PublicKey(compressedRepresentation: short)
    }

    /// A point written whole: 4, x, y.
    static func whole(_ point: P256.KeyAgreement.PublicKey) -> Data { point.x963Representation }

    /// The phone's half of a pairing: made for one code, and kept no longer than it takes to agree.
    static func half() -> P256.KeyAgreement.PrivateKey { P256.KeyAgreement.PrivateKey() }

    /// From the phone's own half and the code. Both public halves go into it as they travelled, the code then the
    /// phone's (`phoneKey`, written whole). Nil when the code is no point of the curve.
    static func agree(_ own: P256.KeyAgreement.PrivateKey, _ code: Data, _ phoneKey: Data) throws -> Agreed? {
        guard let theirs = point(code) else { return nil }
        return try agree(own, theirs, code, phoneKey)
    }

    /// From one's own half and the other's.
    static func agree(_ own: P256.KeyAgreement.PrivateKey, _ theirs: P256.KeyAgreement.PublicKey, _ code: Data, _ phoneKey: Data) throws -> Agreed {
        let secret = try own.sharedSecretFromKeyAgreement(with: theirs).withUnsafeBytes { Data($0) }
        let salt = Data(SHA256.hash(data: code + phoneKey))
        let number = Sealing.derive(secret, CHECK, 4, salt).reduce(0) { n, b in (n << 8) | Int(b) }
        return Agreed(key: Sealing.derive(secret, KEY, Sealing.KEY, salt), check: String(format: "%04d", number % 10_000))
    }
}

/// What the code of a browser says: the site it is open on, and its half of the agreement.
final class PairCode {
    let server: String
    let code: Data
    let id: String
    var host: String { server.after("://") }

    private init(_ server: String, _ code: Data) {
        self.server = server
        self.code = code
        id = Pairing.id(code)
    }

    private static let MARK = "#pair:"
    private static let CODE = Pattern("[A-Za-z0-9_-]{44}")

    /// From what the camera read, or what was pasted: `https://host/#pair:<code>`. Nil for anything else.
    static func parse(_ text: String) -> PairCode? {
        let t = text.trimmed
        guard let at = t.range(of: MARK) else { return nil }
        guard let server = Invitation.origin(String(t[..<at.lowerBound])) else { return nil }
        let written = String(t[at.upperBound...])
        guard CODE.matches(written), let code = Sealing.read(written) else { return nil }
        return Pairing.point(code) == nil ? nil : PairCode(server, code)
    }
}

/// A browser this phone is paired with.
struct Paired: Hashable, Copying {
    var server: String
    var id: String

    /// What this phone is known by at the site.
    var token: String

    /// The key the two seal with.
    var key: String
    var since: Int

    /// How the browser calls itself. Nil until it has said so, which it does once the person has typed `check` there.
    var browser: String? = nil

    /// The digits to type in the browser, for as long as it has not heard them.
    var check: String? = nil

    /// When the last things taken from it were sent, by its own clock: none of them is taken twice.
    var taken: [Int] = []

    var host: String { server.after("://") }
}

extension Paired {
    init(json: JSON) throws {
        guard let server = json["server"].content, let id = json["id"].content, let token = json["token"].content, let key = json["key"].content, let since = json["since"].long else {
            throw IllegalArgument("a pairing without its site, its keys or its start")
        }
        self.init(server: server, id: id, token: token, key: key, since: since, browser: json["browser"].content, check: json["check"].content, taken: try json["taken"].list.map { at in
            guard let n = at.long else { throw IllegalArgument("a time that is no number") }
            return n
        })
    }

    var json: JSON {
        var out: JSON = ["server": JSON(server), "id": JSON(id), "token": JSON(token), "key": JSON(key), "since": JSON(since)]
        if let browser { out = out.with("browser", JSON(browser)) }
        if let check { out = out.with("check", JSON(check)) }
        return out.with("taken", JSON(taken.map { JSON($0) }))
    }
}

/// What a browser sends the phone: a place, or a way by its two ends and how one goes.
enum Sending: Hashable {
    case Place(name: String, at: LatLon)

    /// `from` nil: from where the phone is.
    indirect case Way(mode: TravelMode, from: Sending?, to: Sending)

    private static let MODES: [String: TravelMode] = ["drive": .Drive, "transit": .Transit, "walk": .Walk, "cycle": .Cycle]

    private static func place(_ of: JSON?) -> Sending? {
        guard let name = of["n"].str?.trimmed.take(200).orNil else { return nil }
        guard let at = LatLon.of(of["p"][0].num, of["p"][1].num) else { return nil }
        return .Place(name: name, at: at)
    }

    /// Reads what a browser sealed, with when it was sent. Nil for what is no sending this phone knows: it comes
    /// from the person's own browser, and is still read as if it could say anything.
    static func read(_ text: String) -> Pair<Int, Sending>? {
        guard let said = try? JSON.parse(text) else { return nil }
        if said["v"].num != 1.0 { return nil }
        guard let at = said["at"].num?.toLong(), at > 0 else { return nil }
        switch said["k"].str {
        case "place":
            return place(said).map { Pair(at, $0) }
        case "route":
            guard let mode = said["m"].str.flatMap({ MODES[$0] }) else { return nil }
            guard let to = place(said["to"]) else { return nil }
            // A start that cannot be read is not taken for none.
            var from: Sending? = nil
            if let f = said["f"] {
                guard let start = place(f) else { return nil }
                from = start
            }
            return Pair(at, .Way(mode: mode, from: from, to: to))
        default:
            return nil
        }
    }
}

/// What a browser sent, to open: `n` is its number at the site, `at` when it was sent.
struct Received: Hashable {
    var from: Paired
    var n: Int
    var at: Int
    var sending: Sending
}

/// How reading a code ended.
enum Joining: Hashable {
    /// The site has this phone's half: the digits of `with` are for the person to type in the browser.
    case Done(with: Paired)

    /// Another phone had read the code.
    case Taken

    /// The code is over, or its site pairs nothing.
    case Gone
}

/// The browsers this phone is paired with. With each it keeps the saved places the same on both, merged one by one, and
/// takes what the browser sends. Nothing is pushed to a phone: the site is asked when the app is looked at.
final class Pairings {
    private let relay: Relay
    private let prefs: Prefs

    /// The saved places, those removed lately included, and what takes them once merged.
    private let places: StateFlow<[SavedPlace]>
    private let take: ([SavedPlace]) -> Void
    private let device: String
    private let now: () -> Int
    private let one = Mutex()
    private let _items: MutableStateFlow<[Paired]>
    private let lock = NSRecursiveLock()
    private let pending = NSLock()
    private var watching: Watch?
    private var settling: Task<Void, Never>?

    /// Those whose browser has yet to hear the digits included: their `Paired.browser` is nil.
    var items: StateFlow<[Paired]> { _items }

    /// The places as they were when a pairing last had them brought together, and the revision the site then had.
    private final class Settled {
        let rev: Int
        let places: [SavedPlace]

        init(_ rev: Int, _ places: [SavedPlace]) {
            self.rev = rev
            self.places = places
        }
    }

    private var settled = [String: Settled]()

    init(_ relay: Relay, _ prefs: Prefs, _ places: StateFlow<[SavedPlace]>, _ take: @escaping ([SavedPlace]) -> Void, _ device: String, now: @escaping () -> Int = currentTimeMillis) {
        self.relay = relay
        self.prefs = prefs
        self.places = places
        self.take = take
        self.device = device
        self.now = now
        _items = MutableStateFlow(Pairings.load(prefs))
        var started = false
        watching = places.watch { [weak self] _ in
            // The places as they are at the start are no change.
            guard started, let self else { return }
            // Once they have been left alone for a while; a look already begun is not stopped by a change.
            self.pending.withLock {
                self.settling?.cancel()
                self.settling = Task { [weak self] in
                    guard (try? await delay(Pairings.SETTLE_MS)) != nil else { return }
                    Task { [weak self] in
                        guard let self, items.value.contains(where: { $0.browser != nil }) else { return }
                        _ = try? await look()
                    }
                }
            }
        }
        started = true
    }

    private static func load(_ prefs: Prefs) -> [Paired] { prefs.getString(KEPT, nil).flatMap { try? JSON.parse($0).list.map(Paired.init(json:)) } ?? [] }

    private func keep(_ list: [Paired]) {
        lock.withLock {
            _items.value = list
            prefs.putString(Pairings.KEPT, JSON(list.map(\.json)).toString())
        }
    }

    /// Changes one pairing, or drops it when `with` answers nil. Returns it as it is after, nil when it is no longer there.
    @discardableResult
    private func change(_ id: String, _ with: (Paired) -> Paired?) -> Paired? {
        lock.withLock {
            let next = items.value.compactMap { $0.id == id ? with($0) : $0 }
            if next != items.value { keep(next) }
            return next.first { $0.id == id }
        }
    }

    /// What the site need not have heard right now: it learns of it another time, or does without.
    private func quietly(_ say: () async throws -> Void) async throws {
        do {
            try await say()
        } catch is ServiceException {
            // Not now.
        }
    }

    /// This phone has read a code: its half goes to the site, with a first word that only the browser can open. Nothing
    /// else is shared until the person has typed the digits in the browser, which then says its name (`look`).
    func join(_ code: PairCode) async throws -> Joining {
        let half = Pairing.half()
        let phoneKey = Pairing.whole(half.publicKey)
        guard let agreed = try Pairing.agree(half, code.code, phoneKey) else { return .Gone }
        let token = Sealing.write(Sealing.random(32))
        let hello = try Sealing.seal(agreed.key, Pairing.about(code.id, "hello"), Data((["v": 1, "name": JSON(device.take(60))] as JSON).toString().utf8))
        switch try await relay.join(code.server, code.id, Sealing.write(phoneKey), token, hello) {
        case .Taken: return .Taken
        case .Gone: return .Gone
        case .Done: break
        }
        let with = Paired(server: code.server, id: code.id, token: token, key: Sealing.write(agreed.key), since: now(), check: agreed.check)
        keep(items.value.filter { $0.id != with.id } + [with])
        return .Done(with: with)
    }

    /// Looks at each pairing, or at `only` one: whether its browser has heard the digits, the places of both, and what
    /// the browser sent, which is returned for the app to open and then to say it `took`. Quietly: a site that does not
    /// answer is asked again the next time.
    func look(_ only: String? = nil) async throws -> [Received] {
        try await one.withLock {
            var out = [Received]()
            for p in items.value {
                if only != nil && p.id != only { continue }
                do {
                    out += try await lookAt(p)
                } catch is ServiceException {
                    // Not now.
                } catch is IllegalArgument, is NotJSON {
                    // Sealed by the browser, and not what this phone reads: left as it is.
                }
            }
            // Undone meanwhile, it opens nothing.
            return out.filter { r in items.value.contains { $0.id == r.from.id } }
        }
    }

    private func lookAt(_ p: Paired) async throws -> [Received] {
        guard let state = try await relay.pairing(p.server, p.id, p.token) else {
            // Undone from the browser, or forgotten by the site: nothing ties this phone any more.
            change(p.id) { _ in nil }
            settled[p.id] = nil
            return []
        }
        guard let key = Sealing.read(p.key) else { return [] }
        var with = p
        if with.browser == nil {
            let item = try await state.items["browser"] != nil ? relay.item(p.server, p.id, p.token, "browser") : nil
            guard let said = item.flatMap({ Sealing.open(key, Pairing.about(p.id, "browser"), $0.sealed) }) else {
                // The digits were never typed: a pairing left at that is undone.
                if now() - p.since > Pairings.UNSURE_MS {
                    change(p.id) { _ in nil }
                    try await quietly { try await relay.unpair(p.server, p.id, p.token) }
                }
                return []
            }
            let name = (try? JSON.parse(String(decoding: said, as: UTF8.self)))?["name"].str?.take(60) ?? ""
            guard let changed = change(p.id, { it in it.copy { $0.browser = name; $0.check = nil } }) else { return [] }
            with = changed
        }
        try await share(with, key, state.items["places"] ?? 0)
        return state.sent > 0 ? try await received(with, key) : []
    }

    /// Brings the saved places of the phone and of the browser together, as the vault does with the person's own site.
    private func share(_ p: Paired, _ key: Data, _ there: Int) async throws {
        // Nothing has changed on either side since the last time.
        if let s = settled[p.id], s.rev == there, s.places == places.value { return }
        let about = Pairing.about(p.id, "places")
        var kept = there != 0
        for _ in 0..<3 {
            let item = try await kept ? relay.item(p.server, p.id, p.token, "places") : nil
            let theirs = try item.map { it in
                guard let plain = Sealing.open(key, about, it.sealed) else { throw ServiceException(.KeyRefused, Pairings.NAME) }
                return try Places(json: JSON.parse(String(decoding: plain, as: UTF8.self))).places
            }
            let merged = SavedPlaces.merge(places.value, theirs ?? [])
            take(merged)
            // Changed here while this was going on: it is all looked at again the next time.
            let mine = places.value == merged ? places.value : nil
            let rev: Int? =
                if let item, let theirs, Set(merged) == Set(theirs) {
                    item.rev
                } else {
                    try await relay.keep(p.server, p.id, p.token, "places", item?.rev ?? 0, Sealing.seal(key, about, Data(Places(places: merged).json.toString().utf8)))
                }
            if let rev {
                settled[p.id] = mine.map { Settled(rev, $0) }
                return
            }
            // The browser wrote in between: read again, merged again.
            kept = true
        }
    }

    private func received(_ p: Paired, _ key: Data) async throws -> [Received] {
        let waiting = try await relay.sent(p.server, p.id, p.token)
        let good = waiting.compactMap { s -> Received? in
            guard let text = Sealing.open(key, Pairing.about(p.id, "sent"), s.sealed).map({ String(decoding: $0, as: UTF8.self) }) else { return nil }
            guard let read = Sending.read(text) else { return nil }
            // Kept by the site and given twice, it is still opened once.
            return p.taken.contains(read.first) ? nil : Received(from: p, n: s.n, at: read.first, sending: read.second)
        }.distinctBy { $0.at }
        // Nothing in it for this phone: it need not wait there.
        if good.isEmpty && !waiting.isEmpty { try await quietly { try await relay.took(p.server, p.id, p.token, waiting.map(\.n).max()!) } }
        return good
    }

    /// The app has opened what was sent: it is not taken twice, and the site forgets it.
    func took(_ all: [Received]) async throws {
        let byPairing = all.groupBy { $0.from.id }
        // In the order they come.
        for id in all.map(\.from.id).distinct() {
            let list = byPairing[id]!
            guard let p = change(id, { it in it.copy { $0.taken = (it.taken + list.map(\.at)).takeLast(Pairings.REMEMBERED) } }) else { continue }
            try await quietly { try await relay.took(p.server, p.id, p.token, list.map(\.n).max()!) }
        }
    }

    /// Undoes a pairing: here at once, and at the site, where the browser learns of it. The places stay on both.
    func unpair(_ p: Paired) async throws {
        change(p.id) { _ in nil }
        try await quietly { try await relay.unpair(p.server, p.id, p.token) }
    }

    private static let NAME = "pairing"
    private static let KEPT = "pairings"
    private static let SETTLE_MS = 2_500

    /// How many sendings are remembered as taken: more than the site ever keeps waiting.
    private static let REMEMBERED = 40

    /// How long the browser is waited for to hear the digits: as long as the site waits (web/src/pairing.ts).
    static let UNSURE_MS = 3_600_000
}
