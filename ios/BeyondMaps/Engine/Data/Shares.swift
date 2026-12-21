import Foundation

/// Why a share is over.
enum Ending: String, CaseIterable, Hashable {
    case Stopped

    /// Its time was up.
    case Expired

    /// They got where they were going.
    case Arrived

    /// The relay ended it.
    case Refused
}

/// Where a share ends by itself.
struct Goal: Hashable {
    var name: String
    var at: LatLon
}

extension Goal {
    init(json: JSON) throws {
        guard let name = json["name"].content, let at = LatLon.of(json["at"]["lat"].num, json["at"]["lon"].num) else { throw IllegalArgument("a goal without its name or its place") }
        self.init(name: name, at: at)
    }

    var json: JSON { ["name": JSON(name), "at": ["lat": JSON(at.lat), "lon": JSON(at.lon)]] }
}

/// One live position handed over, kept on the phone. Once it is over, its keys are erased and it stays listed for a day.
struct Share: Hashable, Copying, Filed {
    var id: String
    var secret: String
    var token: String
    var server: String
    var path = "/"
    var since: Int

    /// When it ends by itself; nil: when it is stopped.
    var until: Int? = nil
    var goal: Goal? = nil

    /// For whom, as the person wrote it.
    var label: String? = nil

    /// For the person's own page on the web: there is no link to hand over.
    var own = false

    /// Started with a trip, and over with it.
    var trip = false

    /// Stopped here, and the relay does not know yet.
    var ending = false
    var ended: Int? = nil
    var why: Ending? = nil

    var running: Bool { ended == nil && !ending }
    var link: String? { running ? ShareKeys.of(secret)?.link(server, path) : nil }
}

extension Share {
    init(json: JSON) throws {
        guard let id = json["id"].content, let secret = json["secret"].content, let token = json["token"].content, let server = json["server"].content, let since = json["since"].long else {
            throw IllegalArgument("a share without its keys, its relay or its start")
        }
        self.init(
            id: id, secret: secret, token: token, server: server, path: json["path"].content ?? "/", since: since, until: json["until"].long, goal: try json["goal"].map(Goal.init(json:)),
            label: json["label"].content, own: json["own"].bool, trip: json["trip"].bool, ending: json["ending"].bool, ended: json["ended"].long, why: json["why"].content.flatMap(Ending.init(rawValue:))
        )
    }

    var json: JSON {
        var out: JSON = ["id": JSON(id), "secret": JSON(secret), "token": JSON(token), "server": JSON(server), "path": JSON(path), "since": JSON(since)]
        if let until { out = out.with("until", JSON(until)) }
        if let goal { out = out.with("goal", goal.json) }
        if let label { out = out.with("label", JSON(label)) }
        out = out.with("own", JSON(own)).with("trip", JSON(trip)).with("ending", JSON(ending))
        if let ended { out = out.with("ended", JSON(ended)) }
        if let why { out = out.with("why", JSON(why.rawValue)) }
        return out
    }
}

/// What becomes of a share's messages since the app runs.
struct Pulse: Hashable, Copying {
    var viewers = 0
    var sentAt: Int? = nil

    /// Why the last one did not go through.
    var trouble: Failure? = nil
    var tries = 0
    var triedAt = 0
}

/// Says how often a position is worth sending. Each message wakes the radio: nobody watching, few are sent, and fewer
/// still for the person's `own` page, which runs all day long.
func pause(watched: Bool, moving: Bool, own: Bool = false) -> Int {
    if watched && moving { return 3_000 }
    if watched { return 30_000 }
    if own { return moving ? 30_000 : 300_000 }
    if moving { return 15_000 }
    // The page shows a position as live for two minutes.
    return 110_000
}

/// The live positions this phone hands over: starting one, sending the position to those that run, ending them.
@MainActor
final class Shares {
    let relay: Relay
    private let accounts: Accounts
    private let settings: () -> Settings
    private let file: ListFile<Share>
    var items: StateFlow<[Share]> { file.items }
    let _pulses = MutableStateFlow<[String: Pulse]>([:])
    var pulses: StateFlow<[String: Pulse]> { _pulses }

    var running: [Share] { items.value.filter(\.running) }

    /// The person has the list of their shares open: who watches is asked for more often.
    var looked = false
    var watched: Bool { running.contains { (_pulses.value[$0.id]?.viewers ?? 0) > 0 } }

    init(_ dir: URL, _ relay: Relay, _ accounts: Accounts, _ settings: @escaping () -> Settings) {
        self.relay = relay
        self.accounts = accounts
        self.settings = settings
        file = ListFile(dir.appendingPathComponent("shares.json"))
        let day = currentTimeMillis() - 24 * 3_600_000
        if items.value.contains(where: { ($0.ended ?? Int.max) < day }) { file.change { l in l.filter { !(($0.ended ?? Int.max) < day) } } }
    }

    /// - Throws: `ServiceException` when the relay cannot be reached, or refuses
    func start(_ until: Int?, _ goal: Goal? = nil, _ label: String? = nil, own: Bool = false, trip: Bool = false) async throws -> Share {
        guard let a = accounts.state.value else { throw ServiceException(.NoKey, "relay") }
        let keys = ShareKeys.new()
        let token = Sealing.write(Sealing.random(32))
        let now = currentTimeMillis()
        // One that ends on arrival has an end all the same, should the phone never get there.
        let end = try await relay.open(a.server, a.key, keys.id, token, until ?? goal.map { _ in now + Shares.GOAL_MS })
        let path = settings().sharePicture ? a.path : a.plain
        let share = Share(id: keys.id, secret: Sealing.write(keys.secret), token: token, server: a.server, path: path, since: now, until: end, goal: goal, label: label?.trimmed.take(40).orNil, own: own, trip: trip)
        file.change { $0 + [share] }
        return share
    }

    /// Nothing more is sent from now on; the relay is told at once, or as soon as it can be reached.
    func stop(_ id: String, _ why: Ending = .Stopped) async {
        file.change { l in l.map { s in s.id == id && s.running ? s.copy { $0.ending = true; $0.why = why } : s } }
        await settle()
    }

    func stopAll() async {
        file.change { l in l.map { s in s.running ? s.copy { $0.ending = true; $0.why = .Stopped } : s } }
        await settle()
    }

    /// The trip is over, arrived or given up: so are the shares that were to last as long.
    func endTrips(_ arrived: Bool) async {
        for s in running.filter(\.trip) { await stop(s.id, arrived ? .Arrived : .Stopped) }
    }

    func forget(_ id: String) { file.change { l in l.filter { !($0.id == id && $0.ended != nil) } } }

    /// Tells the relay about the shares that were stopped.
    func settle() async {
        let relay = relay
        for s in items.value.filter(\.ending) {
            guard let answer = try? await attempt(15_000, { try await relay.close(s.server, s.id, s.token) }) else { return }
            let told: Failure? = if case .failure(let e) = answer { e.failure } else { nil }
            // One it does not know any more is over too.
            if told == nil || told == .NotFound || told == .KeyRefused { end(s, s.why ?? .Stopped) }
        }
    }

    func end(_ s: Share, _ why: Ending) {
        let over = s.copy {
            $0.secret = ""
            $0.token = ""
            $0.ending = false
            $0.ended = currentTimeMillis()
            $0.why = why
        }
        file.change { l in l.map { $0.id == s.id ? over : $0 } }
        _pulses.update { all in all.filter { $0.key != s.id } }
    }

    func stopArrived(_ s: Share) async {
        file.change { l in l.map { it in it.id == s.id && it.running ? it.copy { $0.ending = true; $0.why = .Arrived } : it } }
        await settle()
    }

    private static let GOAL_MS = 24 * 3_600_000
    static let ARRIVED_M = 90.0
}
