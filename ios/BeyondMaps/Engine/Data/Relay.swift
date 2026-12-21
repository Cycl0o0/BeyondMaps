import Foundation

/// The relay's answer to a position: how many people have the page open.
struct Heard: Hashable {
    var viewers: Int
    var expiresAt: Int?
}

/// Whom the relay takes this phone for, and where its pages of live positions are: `path` for this person, with their
/// picture when the site is theirs, and `plain` for anyone.
struct Standing: Hashable {
    var name: String
    var path: String
    var plain: String
}

/// A sealed item of the vault, and its revision.
struct VaultItem: Hashable {
    var rev: Int
    var sealed: Sealed
}

/// The relay over HTTP, as `web/CONTRACT.md` describes it.
final class Relay {
    private let http: Http

    init(_ http: Http) { self.http = http }

    private func ask(_ method: String, _ url: String, _ key: String?, _ body: JSON? = nil) async throws -> JSON {
        guard let address = URL(string: url) else { throw IllegalArgument("not an address: \(url.before("?"))") }
        var request = Request(url: address, method: method)
        if let key { request.headers["Authorization"] = "Bearer \(key)" }
        if let body {
            request.headers["Content-Type"] = "application/json; charset=utf-8"
            request.body = Data(body.toString().utf8)
        } else if method == "PUT" || method == "POST" {
            request.body = Data()
        }
        let text = try await http.text(Relay.NAME, request, secret: key ?? "")
        if text.isEmpty { return .null }
        do {
            return try JSON.parse(text)
        } catch {
            throw ServiceException(.BadAnswer, Relay.NAME)
        }
    }

    // ----- A place or a way handed over -----

    /// An id for a link to a place or a way (web/CONTRACT.md, "Places and ways"): only it is kept on the site, which draws the
    /// page's map with Mapbox's for 30 days. Also who sends it, as the site names the owner. `key`: this phone's at the
    /// person's own site; none at a site open to all, which gives an id to whoever asks and names no one.
    func spot(_ server: String, _ key: String?) async throws -> Pair<String, String?> {
        let a = try await ask("POST", "\(server)/api/v1/spots", key, [:])
        guard let id = a["id"].str else { throw ServiceException(.BadAnswer, Relay.NAME) }
        return Pair(id, a["by"].str)
    }

    // ----- This phone -----

    /// The salt and the number of turns that a password is stretched with.
    func account(_ server: String) async throws -> Pair<Data, Int> {
        let a = try await ask("GET", "\(server)/api/v1/account", nil)
        let salt = a["salt"].str.flatMap(Sealing.read)
        let turns = a["iterations"].num?.toInt()
        // A server that asked for too few would learn the password.
        guard let salt, salt.count >= 16, let turns, (100_000...5_000_000).contains(turns) else { throw ServiceException(.BadAnswer, Relay.NAME) }
        return Pair(salt, turns)
    }

    /// Links this phone, and returns its key.
    func link(_ server: String, _ proof: String, _ name: String) async throws -> String {
        guard let key = try await ask("POST", "\(server)/api/v1/devices", nil, ["proof": JSON(proof), "name": JSON(name)])["key"].str else { throw ServiceException(.BadAnswer, Relay.NAME) }
        return key
    }

    func me(_ server: String, _ key: String) async throws -> Standing {
        let a = try await ask("GET", "\(server)/api/v1/me", key)
        let plain = a["live"].str ?? "/"
        return Standing(name: a["name"].str ?? "", path: a["own"].str ?? plain, plain: plain)
    }

    // ----- Shares -----

    /// - Parameter expiresAt: when the relay ends it by itself; nil: never. Returns what the relay made of it.
    func open(_ server: String, _ key: String, _ id: String, _ token: String, _ expiresAt: Int?) async throws -> Int? {
        try await ask("PUT", "\(server)/api/v1/shares/\(id)", key, [
            "writeTokenHash": JSON(Sealing.mark(token)),
            "expiresAt": .of(expiresAt),
        ])["expiresAt"].num?.toLong()
    }

    func send(_ server: String, _ id: String, _ token: String, _ seq: Int, _ position: Sealed) async throws -> Heard {
        let it = try await ask("POST", "\(server)/api/v1/shares/\(id)/updates", token, ["seq": JSON(seq), "iv": JSON(position.iv), "ct": JSON(position.ct)])
        return Heard(viewers: it["viewers"].num?.toInt() ?? 0, expiresAt: it["expiresAt"].num?.toLong())
    }

    func close(_ server: String, _ id: String, _ token: String) async throws {
        _ = try await ask("DELETE", "\(server)/api/v1/shares/\(id)", token)
    }

    // ----- What the phone and the web share -----

    /// Nil when there is nothing by this name yet.
    func read(_ server: String, _ key: String, _ name: String) async throws -> VaultItem? {
        do {
            let v = try await ask("GET", "\(server)/api/v1/vault/\(name)", key)
            guard let rev = v["rev"].num?.toLong() else { throw ServiceException(.BadAnswer, Relay.NAME) }
            return VaultItem(rev: rev, sealed: Sealed(iv: v["iv"].str ?? "", ct: v["ct"].str ?? ""))
        } catch let e as ServiceException {
            if e.failure == .NotFound { return nil }
            throw e
        }
    }

    /// Nil when someone else wrote since `from`: to be read again and merged.
    func write(_ server: String, _ key: String, _ name: String, _ from: Int, _ item: Sealed) async throws -> Int? {
        do {
            return try await ask("PUT", "\(server)/api/v1/vault/\(name)", key, ["baseRev": JSON(from), "iv": JSON(item.iv), "ct": JSON(item.ct)])["rev"].num?.toLong()
        } catch let e as ServiceException {
            if e.message.contains("\"newer\"") { return nil }
            throw e
        }
    }

    // ----- A browser and this phone (web/CONTRACT.md, "A browser and a phone") -----

    /// How the site took the phone's half of a pairing.
    enum Joined {
        case Done

        /// Another phone had read the code.
        case Taken

        /// The code is over, or the site pairs nothing.
        case Gone
    }

    /// What the site says of a pairing: the revision of what the two keep there, by name, and how many things wait for the phone.
    final class PairingState {
        let items: [String: Int]
        let sent: Int

        init(items: [String: Int], sent: Int) {
            self.items = items
            self.sent = sent
        }
    }

    /// Something a browser sent, as the site keeps it.
    final class Waiting {
        let n: Int
        let sealed: Sealed

        init(n: Int, sealed: Sealed) {
            self.n = n
            self.sealed = sealed
        }
    }

    /// The phone has read a code: its half, what it will be known by, and a first word sealed for the browser.
    func join(_ server: String, _ id: String, _ phoneKey: String, _ token: String, _ hello: Sealed) async throws -> Joined {
        do {
            _ = try await ask("POST", "\(server)/api/v1/pairings/\(id)/phone", nil, [
                "key": JSON(phoneKey),
                "tokenHash": JSON(Sealing.mark(token)),
                "hello": ["iv": JSON(hello.iv), "ct": JSON(hello.ct)],
            ])
            return .Done
        } catch let e as ServiceException {
            if e.failure == .NotFound { return .Gone }
            if e.message.contains("\"taken\"") { return .Taken }
            throw e
        }
    }

    /// Nil when the site knows no such pairing: it was undone, or forgotten.
    func pairing(_ server: String, _ id: String, _ token: String) async throws -> PairingState? {
        do {
            let a = try await ask("GET", "\(server)/api/v1/pairings/\(id)", token)
            var items = [String: Int]()
            for (name, item) in a["items"].fields ?? JSON.Fields() { items[name] = item["rev"].num?.toLong() ?? 0 }
            return PairingState(items: items, sent: a["sent"].num?.toInt() ?? 0)
        } catch let e as ServiceException {
            if e.failure == .NotFound { return nil }
            throw e
        }
    }

    /// Nil when the two keep nothing by this name yet.
    func item(_ server: String, _ id: String, _ token: String, _ name: String) async throws -> VaultItem? {
        do {
            let v = try await ask("GET", "\(server)/api/v1/pairings/\(id)/items/\(name)", token)
            guard let rev = v["rev"].num?.toLong() else { throw ServiceException(.BadAnswer, Relay.NAME) }
            return VaultItem(rev: rev, sealed: Sealed(iv: v["iv"].str ?? "", ct: v["ct"].str ?? ""))
        } catch let e as ServiceException {
            if e.failure == .NotFound { return nil }
            throw e
        }
    }

    /// Nil when the browser wrote since `from`: to be read again and merged.
    func keep(_ server: String, _ id: String, _ token: String, _ name: String, _ from: Int, _ item: Sealed) async throws -> Int? {
        do {
            return try await ask("PUT", "\(server)/api/v1/pairings/\(id)/items/\(name)", token, ["baseRev": JSON(from), "iv": JSON(item.iv), "ct": JSON(item.ct)])["rev"].num?.toLong()
        } catch let e as ServiceException {
            if e.message.contains("\"newer\"") { return nil }
            throw e
        }
    }

    /// What the browser sent and this phone has not taken, the oldest first.
    func sent(_ server: String, _ id: String, _ token: String) async throws -> [Waiting] {
        try await ask("GET", "\(server)/api/v1/pairings/\(id)/sent", token)["sent"].list.compactMap { s in
            guard let n = s["n"].num?.toLong() else { return nil }
            return Waiting(n: n, sealed: Sealed(iv: s["iv"].str ?? "", ct: s["ct"].str ?? ""))
        }
    }

    /// The phone has what was sent, up to `n`.
    func took(_ server: String, _ id: String, _ token: String, _ n: Int) async throws {
        _ = try await ask("DELETE", "\(server)/api/v1/pairings/\(id)/sent/\(n)", token)
    }

    func unpair(_ server: String, _ id: String, _ token: String) async throws {
        _ = try await ask("DELETE", "\(server)/api/v1/pairings/\(id)", token)
    }

    private static let NAME = "relay"
}

/// Where this phone shares through, and as whom. `vault`: the key of what it shares with the web page of the same person.
struct Account: Hashable, Copying {
    var server: String
    var key: String
    var path = "/"
    var name = ""
    var vault: String? = nil
    var plain: String

    init(server: String, key: String, path: String = "/", name: String = "", vault: String? = nil, plain: String? = nil) {
        self.server = server
        self.key = key
        self.path = path
        self.name = name
        self.vault = vault
        self.plain = plain ?? path
    }

    var host: String { server.after("://") }

    /// The person's own site, and not someone else's relay.
    var own: Bool { vault != nil }
}

extension Account {
    init(json: JSON) throws {
        guard let server = json["server"].content, let key = json["key"].content else { throw IllegalArgument("an account without its server or its key") }
        self.init(server: server, key: key, path: json["path"].content ?? "/", name: json["name"].content ?? "", vault: json["vault"].content, plain: json["plain"].content)
    }

    var json: JSON {
        var out: JSON = ["server": JSON(server), "key": JSON(key), "path": JSON(path), "name": JSON(name)]
        if let vault { out = out.with("vault", JSON(vault)) }
        return out.with("plain", JSON(plain))
    }
}

/// Links this phone to the person's own site by their password, or to a relay by an invitation.
final class Accounts {
    private let relay: Relay
    private let prefs: Prefs
    private let device: String
    private let _state: MutableStateFlow<Account?>
    var state: StateFlow<Account?> { _state }

    init(_ relay: Relay, _ prefs: Prefs, _ device: String) {
        self.relay = relay
        self.prefs = prefs
        self.device = device
        _state = MutableStateFlow(Accounts.load(prefs))
    }

    private static func load(_ prefs: Prefs) -> Account? { prefs.getString("account", nil).flatMap { try? Account(json: JSON.parse($0)) } }

    private func keep(_ a: Account?) {
        _state.value = a
        if let a { prefs.putString("account", a.json.toString()) } else { prefs.remove("account") }
    }

    /// The site this phone was last linked to: what the field of its address starts with.
    var site: String { prefs.getString("site", nil) ?? "" }

    /// The password is stretched here and leaves the phone in no form; what is sent proves that it is known.
    func link(_ server: String, _ password: String) async throws -> Account {
        let account = try await relay.account(server)
        let root = Sealing.stretch(password, account.first, account.second)
        let key = try await relay.link(server, Sealing.write(Sealing.derive(root, Accounts.PROOF)), device)
        let linked = try await finish(Account(server: server, key: key, vault: Sealing.write(Sealing.derive(root, Accounts.VAULT))))
        prefs.putString("site", server)
        return linked
    }

    func accept(_ i: Invitation) async throws -> Account { try await finish(Account(server: i.server, key: i.key, name: i.name)) }

    private func finish(_ a: Account) async throws -> Account {
        let me = try await relay.me(a.server, a.key)
        let done = a.copy {
            $0.path = me.path
            $0.plain = me.plain
            $0.name = a.name.isEmpty ? me.name : a.name
        }
        keep(done)
        return done
    }

    /// Asks again where the pages are: the site changes, the link with it stays.
    func refresh() async throws {
        guard let a = state.value else { return }
        let me = try await relay.me(a.server, a.key)
        if state.value == a && (me.path != a.path || me.plain != a.plain) {
            keep(a.copy {
                $0.path = me.path
                $0.plain = me.plain
            })
        }
    }

    func leave() { keep(nil) }

    /// What was typed as the address of a site, as `https://host`; nil when it is not one.
    static func address(_ typed: String) -> String? {
        let it = typed.trimmed
        return Invitation.origin(it.contains("://") ? it : "https://\(it)")
    }

    static let PROOF = "beyondmaps/v1/proof"
    static let VAULT = "beyondmaps/v1/vault"
}
