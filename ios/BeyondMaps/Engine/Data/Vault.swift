import Foundation

/// The saved places as they are sealed: for the person's own site, and for a browser this phone is paired with.
struct Places: Hashable {
    var v = 1
    var places: [SavedPlace] = []
}

extension Places {
    init(json: JSON) throws {
        let all = json["places"] ?? []
        guard json.fields != nil, case .array(let items) = all else { throw IllegalArgument("no list of places") }
        self.init(v: json["v"].int ?? 1, places: try items.map(unsealed))
    }

    var json: JSON { ["v": JSON(v), "places": JSON(places.map(sealed))] }
}

/// A place as it is sealed: each of its fields written, but for one that is missing.
private func sealed(_ p: SavedPlace) -> JSON {
    var out: JSON = ["id": JSON(p.id), "name": JSON(p.name), "position": ["lat": JSON(p.position.lat), "lon": JSON(p.position.lon)], "kind": JSON(p.kind.rawValue), "role": JSON(p.role.rawValue)]
    if let place = p.where { out = out.with("where", JSON(place)) }
    return out.with("created", JSON(p.created)).with("updatedAt", JSON(p.updatedAt)).with("deleted", JSON(p.deleted))
}

/// A kind or a role this version does not know is not read as another one: the other side would lose it.
private func unsealed(_ json: JSON) throws -> SavedPlace {
    if let kind = json["kind"], Kind(rawValue: kind.content ?? "") == nil { throw IllegalArgument("a kind of place this version does not know") }
    if let role = json["role"], Role(rawValue: role.content ?? "") == nil { throw IllegalArgument("a role this version does not know") }
    return try SavedPlace(json: json)
}

private struct Phone: Hashable {
    var v = 1
    var secret: String? = nil
    var name: String? = nil
}

private extension Phone {
    init(json: JSON) throws {
        self.init(v: json["v"].int ?? 1, secret: json["secret"].content, name: json["name"].content)
    }

    var json: JSON {
        var out: JSON = ["v": JSON(v)]
        if let secret { out = out.with("secret", JSON(secret)) }
        if let name { out = out.with("name", JSON(name)) }
        return out
    }
}

/// What the phone and the person's own site share, sealed with a key that comes from their password: the site keeps what
/// it cannot read. The saved places, merged one by one, and the way to see where this phone is.
final class Vault {
    private let relay: Relay
    private let accounts: Accounts
    private let saved: SavedPlaces
    private let shares: Shares
    private let settings: () -> Settings
    private let one = Mutex()
    private let _outdated = MutableStateFlow(false)
    private let pending = NSLock()
    private var watching: [Watch] = []
    private var settling: Task<Void, Never>?
    private var following: Task<Void, Never>?

    /// The password of the site has changed since this phone was linked: it still shares, but can no longer read the vault.
    var outdated: StateFlow<Bool> { _outdated }

    init(_ relay: Relay, _ accounts: Accounts, _ saved: SavedPlaces, _ shares: Shares, _ settings: @escaping () -> Settings) {
        self.relay = relay
        self.accounts = accounts
        self.saved = saved
        self.shares = shares
        self.settings = settings
        // Each is told at once what it is: that is no change.
        var started = false
        watching.append(saved.all.watch { [weak self] _ in
            guard started, let self else { return }
            // Once they have been left alone for a while; a sync already begun is not stopped by a change.
            self.pending.withLock {
                self.settling?.cancel()
                self.settling = Task { [weak self] in
                    guard (try? await delay(2_500)) != nil else { return }
                    Task { [weak self] in _ = try? await self?.sync() }
                }
            }
        })
        watching.append(accounts.state.watch { [weak self] account in
            guard started, let self else { return }
            // One after the other, as they come.
            self.pending.withLock {
                let before = self.following
                self.following = Task { [weak self] in
                    await before?.value
                    guard let self else { return }
                    _outdated.value = false
                    if account != nil { _ = try? await sync() }
                }
            }
        })
        started = true
    }

    private func own() -> (Account, Data)? {
        guard let a = accounts.state.value, let key = a.vault.flatMap(Sealing.read) else { return nil }
        return (a, key)
    }

    private func read<T>(_ name: String, _ reader: (JSON) throws -> T) async throws -> (Int, T?) {
        guard case let (a, key)? = own() else { throw ServiceException(.NoKey, "vault") }
        guard let item = try await relay.read(a.server, a.key, name) else { return (0, nil) }
        guard let plain = Sealing.open(key, "beyondmaps/v1/vault/\(name)", item.sealed) else { throw ServiceException(.KeyRefused, "vault") }
        return (item.rev, try reader(JSON.parse(String(decoding: plain, as: UTF8.self))))
    }

    private func write<T>(_ name: String, _ from: Int, _ writer: (T) -> JSON, _ value: T) async throws -> Bool {
        guard case let (a, key)? = own() else { throw ServiceException(.NoKey, "vault") }
        return try await relay.write(a.server, a.key, name, from, Sealing.seal(key, "beyondmaps/v1/vault/\(name)", Data(writer(value).toString().utf8))) != nil
    }

    /// Brings the saved places of the phone and of the site together. Quietly: it is tried again at the next change or opening.
    @discardableResult
    func sync() async throws -> Bool {
        try await one.withLock {
            if own() == nil { return false }
            // The site may have learnt something since this phone was linked.
            do {
                try await accounts.refresh()
            } catch is CancellationError {
                throw CancellationError()
            } catch {}
            do {
                for _ in 0..<3 {
                    let (rev, there) = try await read("places", Places.init(json:))
                    let merged = SavedPlaces.merge(saved.all.value, there?.places ?? [])
                    saved.take(merged)
                    if let there, Set(merged) == Set(there.places) { return true }
                    if try await write("places", rev, \Places.json, Places(places: merged)) { return true }
                    // The site wrote in between: read again, merged again.
                }
                return false
            } catch let e as ServiceException {
                if e.message.contains("linked_before") { _outdated.value = true }
                return false
            } catch is IllegalArgument, is NotJSON {
                return false
            }
        }
    }

    /// Lets the person's own page follow this phone, by a share without an end whose secret only the vault holds.
    func showPhone(_ on: Bool) async throws {
        try await one.withLock {
            for s in await shares.running.filter(\.own) { await shares.stop(s.id) }
            let secret: String? = if on { try await shares.start(nil, own: true).secret } else { nil }
            for _ in 0..<3 {
                let name = settings().shareName
                if try await write("phone", read("phone", Phone.init(json:)).0, \Phone.json, Phone(secret: secret, name: name.isBlank ? nil : name)) { return }
            }
        }
    }
}
