import Foundation

/// A live position on its way to whoever holds the link. A share is born from 32 random bytes, the secret, which travel
/// only after the `#` of its link, where browsers keep them. From it come the share's public name and the key that seals
/// every position: the relay passes on what it cannot read (web/CONTRACT.md).
final class ShareKeys {
    let secret: Data

    /// What the relay calls the share.
    let id: String
    private let key: Data
    private var about: String { "beyondmaps/v1/\(id)" }

    init(_ secret: Data) {
        self.secret = secret
        id = Sealing.write(Sealing.derive(secret, "beyondmaps/v1/id", 16))
        key = Sealing.derive(secret, "beyondmaps/v1/key")
    }

    func seal(_ position: LivePosition) throws -> Sealed { try Sealing.seal(key, about, Data(position.json.toString().utf8)) }

    func open(_ sealed: Sealed) throws -> LivePosition? { try Sealing.open(key, about, sealed).map { try LivePosition(json: JSON.parse($0)) } }

    /// The link to hand over.
    func link(_ server: String, _ path: String) -> String {
        var base = server
        while base.hasSuffix("/") { base.removeLast() }
        return "\(base)\(path)#\(Sealing.write(secret))"
    }

    static let SECRET = 32

    static func new() -> ShareKeys { ShareKeys(Sealing.random(SECRET)) }

    static func of(_ secret: String) -> ShareKeys? {
        guard let bytes = Sealing.read(secret), bytes.count == SECRET else { return nil }
        return ShareKeys(bytes)
    }
}

/// What one message tells the person watching. All but the position may be missing. Times in milliseconds since 1970.
struct LivePosition: Hashable {
    var v = 1
    var seq: Int

    /// When the phone was there, and when this was sent.
    var t: Int
    var sent: Int? = nil
    var lat: Double
    var lon: Double
    var acc: Double? = nil
    var alt: Double? = nil

    /// Meters per second, and degrees from north.
    var spd: Double? = nil
    var crs: Double? = nil

    /// `satellite`, `network` or `system`.
    var src: String? = nil
    var addr: String? = nil
    var town: String? = nil
    var country: String? = nil
    var name: String? = nil

    /// Battery in percent, and whether it is charging.
    var bat: Int? = nil
    var chg: Bool? = nil

    /// Where they are going, when they arrive, and how.
    var dest: String? = nil
    var eta: Int? = nil
    var mode: String? = nil

    /// Since when they have not moved.
    var still: Int? = nil
}

extension LivePosition {
    init(json: JSON) throws {
        guard let seq = json["seq"].long, let t = json["t"].long, let lat = json["lat"].num, let lon = json["lon"].num else { throw IllegalArgument("a position without its time or its place") }
        self.init(
            v: json["v"].int ?? 1, seq: seq, t: t, sent: json["sent"].long, lat: lat, lon: lon, acc: json["acc"].num, alt: json["alt"].num, spd: json["spd"].num, crs: json["crs"].num,
            src: json["src"].content, addr: json["addr"].content, town: json["town"].content, country: json["country"].content, name: json["name"].content, bat: json["bat"].int,
            chg: json["chg"].content.map { $0 == "true" }, dest: json["dest"].content, eta: json["eta"].long, mode: json["mode"].content, still: json["still"].long
        )
    }

    var json: JSON {
        let all: [(String, JSON)] = [
            ("v", JSON(v)), ("seq", JSON(seq)), ("t", JSON(t)), ("sent", .of(sent)), ("lat", JSON(lat)), ("lon", JSON(lon)), ("acc", .of(acc)), ("alt", .of(alt)), ("spd", .of(spd)),
            ("crs", .of(crs)), ("src", .of(src)), ("addr", .of(addr)), ("town", .of(town)), ("country", .of(country)), ("name", .of(name)), ("bat", .of(bat)),
            ("chg", chg.map { JSON($0) } ?? .null), ("dest", .of(dest)), ("eta", .of(eta)), ("mode", .of(mode)), ("still", .of(still)),
        ]
        // What is missing is not written.
        return JSON(all.filter { $0.1 != .null })
    }
}

/// The right to share through someone's relay: its address and a key of one's own.
struct Invitation: Hashable, Copying {
    var v = 1
    var server: String
    var key: String
    var name = ""

    private static let KEY = Pattern("[A-Za-z0-9_-]{43}")

    /// From a link (`https://host/join#…`, `beyondmaps://join?c=…`) or from its last part alone.
    static func parse(_ text: String) -> Invitation? {
        let t = text.trimmed
        let part =
            if t.lowercased().hasPrefix("beyondmaps://") {
                t.after("c=", or: "").before("&").before("#")
            } else if t.contains("#") {
                t.afterLast("#")
            } else {
                t
            }
        if part.isEmpty { return nil }
        guard let bytes = Sealing.read(part), let said = try? JSON.parse(String(decoding: bytes, as: UTF8.self)), let found = try? Invitation(json: said) else { return nil }
        if found.v != 1 || !KEY.matches(found.key) { return nil }
        guard let server = origin(found.server) else { return nil }
        return found.copy {
            $0.server = server
            $0.name = found.name.trimmed.take(40)
        }
    }

    /// An address as `https://host`, nothing after it; `http` only for this very machine, where a relay is tried out.
    static func origin(_ text: String) -> String? {
        var address = text.trimmed
        while address.hasSuffix("/") { address.removeLast() }
        // A name of letters, digits and dashes, an address of four numbers, or one in brackets: what else the system takes is no address here.
        guard address.allSatisfy(\.isASCII), let uri = URLComponents(string: address), let named = uri.encodedHost, !named.isEmpty else { return nil }
        let host = named.lowercased()
        guard HOST.matches(host) else { return nil }
        let here = host == "localhost" || host == "127.0.0.1"
        let scheme = uri.scheme?.lowercased()
        if scheme != "https" && !(scheme == "http" && here) { return nil }
        if !uri.percentEncodedPath.isEmpty || uri.percentEncodedQuery != nil || uri.percentEncodedFragment != nil || uri.percentEncodedUser != nil || uri.percentEncodedPassword != nil { return nil }
        return "\(scheme!)://\(host)" + (uri.port.map { ":\($0)" } ?? "")
    }

    private static let HOST = Pattern("(?:\\[[0-9a-f:.]+\\]|((25[0-5]|2[0-4][0-9]|[01]?[0-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|[01]?[0-9]?[0-9])|([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)*[a-z]([a-z0-9-]*[a-z0-9])?\\.?|[a-z0-9]([a-z0-9-]*[a-z0-9])?\\.?)\\z")
}

extension Invitation {
    init(json: JSON) throws {
        guard let server = json["server"].content, let key = json["key"].content else { throw IllegalArgument("an invitation without its server or its key") }
        self.init(v: json["v"].int ?? 1, server: server, key: key, name: json["name"].content ?? "")
    }
}
