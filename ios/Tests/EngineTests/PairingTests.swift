import CryptoKit
import XCTest
@testable import Engine

/// A browser and this phone, brought together by a code (web/CONTRACT.md, "A browser and a phone"). The phone must end
/// with what the page of the site ends with: its known answers (web/scripts/vectors.mjs) are held against the phone's own
/// working out, and the rest is played against a site that keeps what it is given, with nothing sent.
///
/// What the phone asks of that site is written in testdata/pairing.json, one request of each kind, and the tests of the
/// web version put each of them to the real site (web/test/open/pairing.test.ts): neither side changes alone. To write
/// the file again after the phone changed what it asks:
/// ./gradlew :app:testDebugUnitTest --tests '*PairingTest*' -Dpairing.write=true
final class PairingTests: XCTestCase {
    private let known = Testdata.json("../web/test/vectors.json")["pairing"]
    private var link: String { known["link"].str! }
    private var code: Data { Sealing.read(known["code"].str!)! }

    private func bytes(_ of: JSON?) -> Data { Sealing.read(of.str!)! }
    private func half(_ d: JSON?) throws -> P256.KeyAgreement.PrivateKey { try P256.KeyAgreement.PrivateKey(rawRepresentation: bytes(d)) }
    private func whole(_ key: Data) throws -> P256.KeyAgreement.PublicKey { try P256.KeyAgreement.PublicKey(x963Representation: key) }

    /// A whole number as large as the curve's, which the tests work out with: its parts of 32 bits, the lowest first.
    private struct Big: Comparable {
        let parts: [UInt32]

        init(parts: [UInt32]) {
            var kept = parts
            while kept.last == 0 { kept.removeLast() }
            self.parts = kept
        }

        init(_ bytes: Data) {
            let b = Array(bytes)
            var parts = [UInt32]()
            var end = b.count
            while end > 0 {
                parts.append(b[max(0, end - 4)..<end].reduce(0) { $0 << 8 | UInt32($1) })
                end -= 4
            }
            self.init(parts: parts)
        }

        func bit(_ i: Int) -> Bool { i / 32 < parts.count && (parts[i / 32] >> UInt32(i % 32)) & 1 == 1 }

        static func < (a: Big, b: Big) -> Bool {
            if a.parts.count != b.parts.count { return a.parts.count < b.parts.count }
            for i in stride(from: a.parts.count - 1, through: 0, by: -1) where a.parts[i] != b.parts[i] { return a.parts[i] < b.parts[i] }
            return false
        }

        static func + (a: Big, b: Big) -> Big {
            var out = [UInt32]()
            var carry: UInt64 = 0
            for i in 0..<max(a.parts.count, b.parts.count) {
                let sum = UInt64(a.parts[safe: i] ?? 0) + UInt64(b.parts[safe: i] ?? 0) + carry
                out.append(UInt32(truncatingIfNeeded: sum))
                carry = sum >> 32
            }
            return Big(parts: out + [UInt32(carry)])
        }

        /// `b` no larger than `a`.
        static func - (a: Big, b: Big) -> Big {
            var out = [UInt32]()
            var borrow: Int64 = 0
            for i in 0..<a.parts.count {
                var d = Int64(a.parts[i]) - Int64(b.parts[safe: i] ?? 0) - borrow
                borrow = d < 0 ? 1 : 0
                if d < 0 { d += 1 << 32 }
                out.append(UInt32(d))
            }
            return Big(parts: out)
        }

        static func * (a: Big, b: Big) -> Big {
            var out = [UInt64](repeating: 0, count: a.parts.count + b.parts.count + 1)
            for i in a.parts.indices {
                var carry: UInt64 = 0
                for j in b.parts.indices {
                    let t = out[i + j] + UInt64(a.parts[i]) * UInt64(b.parts[j]) + carry
                    out[i + j] = t & 0xFFFF_FFFF
                    carry = t >> 32
                }
                out[i + b.parts.count] += carry
            }
            return Big(parts: out.map { UInt32($0) })
        }

        static func % (a: Big, m: Big) -> Big {
            var r = Big(parts: [])
            for i in stride(from: a.parts.count * 32 - 1, through: 0, by: -1) {
                r = r + r + Big(parts: [a.bit(i) ? 1 : 0])
                if !(r < m) { r = r - m }
            }
            return r
        }
    }

    /// The curve of the pairing, P-256: y² = x³ + ax + b, modulo p.
    private enum Curve {
        static let p = Big(Data([0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x00, 0x00, 0x01] + [UInt8](repeating: 0, count: 12) + [UInt8](repeating: 0xFF, count: 12)))
        static let a = p - Big(parts: [3])
        static let b = Big(Data(Array("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b").chunked(2).map { UInt8(String($0), radix: 16)! }))
    }

    private func xOf(_ point: P256.KeyAgreement.PublicKey) -> Big { Big(point.rawRepresentation.prefix(32)) }
    private func yOf(_ point: P256.KeyAgreement.PublicKey) -> Big { Big(point.rawRepresentation.suffix(32)) }

    /// The one item of a list, which must have one only.
    private func single<T>(_ list: [T]) throws -> T {
        XCTAssertEqual(list.count, 1)
        return try XCTUnwrap(list.first)
    }

    func testTheCodeIsAPointOfTheCurve() throws {
        let point = try XCTUnwrap(Pairing.point(code))
        XCTAssertEqual(xOf(point), Big(bytes(known["browser"]["x"])))
        XCTAssertEqual(yOf(point), Big(bytes(known["browser"]["y"])))
        // The other point with the same x is the one the other first byte names.
        let other = try XCTUnwrap(Pairing.point(Data([code[0] ^ 1]) + code[1..<33]))
        XCTAssertEqual(yOf(other), Curve.p - yOf(point))
        XCTAssertEqual(Pairing.whole(try whole(bytes(known["phone"]["key"]))), bytes(known["phone"]["key"]))

        var none = 0
        for x in 1...60 {
            if let found = Pairing.point(Data([2]) + Data(count: 31) + Data([UInt8(x)])) {
                let (fx, fy) = (xOf(found), yOf(found))
                XCTAssertEqual((fx * fx * fx + Curve.a * fx + Curve.b) % Curve.p, (fy * fy) % Curve.p)
                XCTAssertFalse(fy.bit(0))
            } else {
                none += 1
            }
        }
        // About one x in two is on the curve.
        XCTAssertTrue((15...45).contains(none))
        XCTAssertNil(Pairing.point(code.prefix(32)))
        XCTAssertNil(Pairing.point(Data([4]) + code[1..<33]))
        XCTAssertNil(Pairing.point(Data([2]) + Data(repeating: 0xFF, count: 32)))
    }

    func testBothEndWithTheSameKeyAndDigits() throws {
        let phoneKey = bytes(known["phone"]["key"])
        let phone = try XCTUnwrap(Pairing.agree(half(known["phone"]["d"]), code, phoneKey))
        XCTAssertEqual(Sealing.write(phone.key), known["key"].str)
        XCTAssertEqual(phone.check, known["check"].str)
        let browser = try Pairing.agree(half(known["browser"]["d"]), whole(phoneKey), code, phoneKey)
        XCTAssertEqual(Sealing.write(browser.key), known["key"].str)
        XCTAssertEqual(browser.check, known["check"].str)
        XCTAssertEqual(Pairing.id(code), known["id"].str)
        XCTAssertEqual(Pairing.about(Pairing.id(code), "hello"), known["hello"]["aad"].str)
        XCTAssertEqual(Pairing.about(Pairing.id(code), "sent"), known["sent"]["aad"].str)
    }

    func testSealsAndOpensWhatThePageDoes() throws {
        let key = bytes(known["key"])
        let hello = known["hello"]
        XCTAssertEqual(try Sealing.seal(key, hello["aad"].str!, Data(hello["plaintext"].str!.utf8), bytes(hello["iv"])).ct, hello["ct"].str)
        for name in ["sent", "way"] {
            let v = known[name]
            let plain = String(decoding: try XCTUnwrap(Sealing.open(key, v["aad"].str!, Sealed(iv: v["iv"].str!, ct: v["ct"].str!))), as: UTF8.self)
            XCTAssertEqual(plain, v["plaintext"].str)
        }
        let cafe = Sending.Place(name: "Café des Sélénites", at: LatLon(46.11799, -0.42984))
        XCTAssertEqual(Sending.read(known["sent"]["plaintext"].str!), Pair(1766230000000, cafe))
        XCTAssertEqual(Sending.read(known["way"]["plaintext"].str!), Pair(1766230060000, Sending.Way(mode: .Walk, from: .Place(name: "Gare de Sainte-Lune", at: LatLon(46.1212, -0.4257)), to: cafe)))
        // Sealed for one thing, it does not open as another.
        XCTAssertNil(Sealing.open(key, Pairing.about(known["id"].str!, "places"), Sealed(iv: known["sent"]["iv"].str!, ct: known["sent"]["ct"].str!)))
    }

    func testReadsACodeAndNothingElse() throws {
        let read = try XCTUnwrap(PairCode.parse(" \(link)\n"))
        XCTAssertEqual(read.server, "https://open.example.org")
        XCTAssertEqual(read.host, "open.example.org")
        XCTAssertEqual(read.id, known["id"].str)
        XCTAssertEqual(read.code, code)
        XCTAssertEqual(PairCode.parse("http://localhost:5173/#pair:\(known["code"].str!)")?.server, "http://localhost:5173")

        let text = known["code"].str!
        for bad in [
            "", text, "https://open.example.org/", "https://open.example.org/#pair:", "https://open.example.org/#pair:\(text.dropLast(1))", "https://open.example.org/#pair:\(text)A",
            "http://open.example.org/#pair:\(text)", "https://open.example.org/join#pair:\(text)", "https://open.example.org/?x=1#pair:\(text)", "https://user@open.example.org/#pair:\(text)",
            "ftp://open.example.org/#pair:\(text)", "#pair:\(text)", "https://open.example.org/#pair:\(text.replacingOccurrences(of: "-", with: "+"))",
            // Forty-four letters that are no point of the curve: a first byte that names none, then an x that has none.
            "https://open.example.org/#pair:B\(text.dropFirst())", "https://open.example.org/#pair:Av\(String(repeating: "_", count: 42))8",
            "https://maps.example.org/join#k=abc", "geo:46.1,-0.4",
        ] { XCTAssertNil(PairCode.parse(bad), bad) }
    }

    func testReadsOnlyTheSendingsItKnows() {
        func read(_ text: String) -> Sending? { Sending.read(text)?.second }
        func mode(_ text: String) -> TravelMode? { if case .Way(let mode, _, _)? = read(text) { mode } else { nil } }
        func name(_ text: String) -> String? { if case .Place(let name, _)? = read(text) { name } else { nil } }
        let to = #""to":{"n":"Mairie","p":[46.12,-0.42]}"#
        XCTAssertEqual(read(#"{"v":1,"at":5,"k":"place","n":"  Mairie ","p":[46.12,-0.42]}"#), .Place(name: "Mairie", at: LatLon(46.12, -0.42)))
        XCTAssertEqual(read(#"{"v":1,"at":5,"k":"route","m":"transit",\#(to)}"#), .Way(mode: .Transit, from: nil, to: .Place(name: "Mairie", at: LatLon(46.12, -0.42))))
        XCTAssertEqual(mode(#"{"v":1,"at":5,"k":"route","m":"cycle",\#(to)}"#), .Cycle)
        XCTAssertEqual(mode(#"{"v":1,"at":5,"k":"route","m":"drive",\#(to),"more":true}"#), .Drive)
        XCTAssertEqual(name(#"{"v":1,"at":5,"k":"place","n":"\#(String(repeating: "a", count: 900))","p":[1,2]}"#)?.count, 200)
        for bad in [
            "", "[]", "null", "{", #"{"v":2,"at":5,"k":"place","n":"Mairie","p":[46.12,-0.42]}"#, #"{"at":5,"k":"place","n":"Mairie","p":[46.12,-0.42]}"#,
            #"{"v":1,"k":"place","n":"Mairie","p":[46.12,-0.42]}"#, #"{"v":1,"at":0,"k":"place","n":"Mairie","p":[46.12,-0.42]}"#, #"{"v":1,"at":true,"k":"place","n":"Mairie","p":[46.12,-0.42]}"#,
            #"{"v":1,"at":5,"k":"spot","n":"Mairie","p":[46.12,-0.42]}"#, #"{"v":1,"at":5,"k":"place","p":[46.12,-0.42]}"#, #"{"v":1,"at":5,"k":"place","n":"  ","p":[46.12,-0.42]}"#,
            #"{"v":1,"at":5,"k":"place","n":"Mairie","p":[146.12,-0.42]}"#, #"{"v":1,"at":5,"k":"place","n":"Mairie","p":[46.12]}"#, #"{"v":1,"at":5,"k":"place","n":"Mairie","p":"46.12,-0.42"}"#,
            #"{"v":1,"at":5,"k":"place","n":"Mairie","p":[46.12,-200]}"#, #"{"v":1,"at":5,"k":"route","m":"fly",\#(to)}"#, #"{"v":1,"at":5,"k":"route",\#(to)}"#,
            #"{"v":1,"at":5,"k":"route","m":"walk"}"#, #"{"v":1,"at":5,"k":"route","m":"walk","f":{"n":"Gare"},\#(to)}"#, #"{"v":1,"at":5,"k":"route","m":"walk","f":null,\#(to)}"#,
        ] { XCTAssertNil(Sending.read(bad), bad) }
    }

    /// A site that pairs, as web/src/pairing.ts does: one pairing, without its limits. It keeps what it is given and reads none of it.
    private final class Site {
        var phone: JSON? = nil
        var items = [String: (Int, Sealed)]()
        var sent = [(Int, Sealed)]()
        var n = 0
        var gone = false
        var down = false
        var asked = [String]()

        /// Each kind of request, as it came: its method, its path, the names of what it carried, and whether it said who asks.
        var kinds = [String]()

        func send(_ sealed: Sealed) {
            n += 1
            sent.append((n, sealed))
        }

        func put(_ name: String, _ sealed: Sealed) {
            items[name] = ((items[name]?.0 ?? 0) + 1, sealed)
        }

        private func names(_ of: JSON?, _ under: String = "") -> [String] {
            (of?.fields).map { fields in fields.flatMap { name, value in value.fields != nil ? names(value, "\(under)\(name).") : [under + name] } } ?? []
        }

        private static let ID = Pattern("/pairings/[A-Za-z0-9_-]{22}")
        private static let N = Pattern("/sent/\\d+$")

        func answer(_ request: Request) -> (Int, String) {
            let path = request.url.encodedPath.dropping(prefix: "/api/v1/pairings/")
            asked.append("\(request.method) \(path)")
            if down { return (503, #"{"error":"unavailable"}"#) }
            let parts = path.components(separatedBy: "/")
            let said = request.body.flatMap { String(decoding: $0, as: UTF8.self).orNil }.map { try! JSON.parse($0) }
            let kind: JSON = [
                "method": JSON(request.method),
                "path": JSON(Site.N.replace(Site.ID.replace(request.url.encodedPath, "/pairings/<id>"), "/sent/<n>")),
                "sends": JSON(names(said).sorted().map { JSON($0) }),
                "as": JSON(request.header("Authorization") == nil ? "nobody" : "phone"),
            ]
            if !kinds.contains(kind.toString()) { kinds.append(kind.toString()) }
            let missing = (404, #"{"error":"not_found"}"#)
            if gone { return missing }
            if request.method == "POST" && parts[safe: 1] == "phone" {
                if phone != nil { return (409, #"{"error":"taken"}"#) }
                phone = said
                return (201, "{}")
            }
            // Only the phone that joined is known here.
            if request.header("Authorization").map({ Sealing.mark($0.dropping(prefix: "Bearer ")) }) != phone["tokenHash"].str { return missing }
            if request.method == "GET" && parts.count == 1 {
                let state: JSON = [
                    "phone": ["key": .of(phone["key"].str)],
                    "expiresAt": 0,
                    "items": .object(JSON.Fields(items.map { name, item in (name, ["rev": JSON(item.0), "updatedAt": 0]) })),
                    "sent": JSON(sent.count),
                ]
                return (200, state.toString())
            }
            if request.method == "DELETE" && parts.count == 1 {
                gone = true
                return (204, "")
            }
            if request.method == "GET" && parts[safe: 1] == "items" {
                guard case let (rev, s)? = items[parts[2]] else { return missing }
                return (200, #"{"rev":\#(rev),"iv":"\#(s.iv)","ct":"\#(s.ct)","updatedAt":0}"#)
            }
            if request.method == "PUT" && parts[safe: 1] == "items" {
                let rev = items[parts[2]]?.0 ?? 0
                if said["baseRev"].num?.toLong() != rev { return (409, #"{"error":"newer","rev":\#(rev)}"#) }
                items[parts[2]] = (rev + 1, Sealed(iv: said["iv"].str!, ct: said["ct"].str!))
                return (200, #"{"rev":\#(rev + 1)}"#)
            }
            if request.method == "GET" && parts[safe: 1] == "sent" {
                let all: JSON = ["sent": JSON(sent.map { n, s in ["n": JSON(n), "iv": JSON(s.iv), "ct": JSON(s.ct), "at": 0] as JSON })]
                return (200, all.toString())
            }
            if request.method == "DELETE" && parts[safe: 1] == "sent" {
                sent.removeAll { $0.0 <= Int(parts[2])! }
                return (204, "")
            }
            return (400, #"{"error":"bad_request"}"#)
        }
    }

    /// A phone with its saved places, a site, and the browser whose code is the known one.
    private final class Scene {
        let site: Site
        let prefs = Memory()
        let places: MutableStateFlow<[SavedPlace]>
        var clock = 1_766_230_000_000
        let unsent: Unsent
        private(set) var pairings: Pairings!
        let id: String
        private let test: PairingTests

        init(_ test: PairingTests, _ saved: [SavedPlace] = []) {
            self.test = test
            let site = Site()
            self.site = site
            places = MutableStateFlow(saved)
            unsent = Unsent { site.answer($0) }
            id = test.known["id"].str!
            pairings = Pairings(Relay(unsent.http()), prefs, places, { [places] in places.value = $0 }, "Pixel de Zoé", now: { [weak self] in self?.clock ?? 0 })
        }

        /// What the browser works out once the phone has joined.
        func browser() throws -> Agreed {
            let key = test.bytes(site.phone["key"])
            return try Pairing.agree(test.half(test.known["browser"]["d"]), test.whole(key), test.code, key)
        }

        func seal(_ name: String, _ text: String) throws -> Sealed { try Sealing.seal(browser().key, Pairing.about(id, name), Data(text.utf8)) }
        func open(_ name: String, _ sealed: Sealed) throws -> String { String(decoding: try XCTUnwrap(Sealing.open(browser().key, Pairing.about(id, name), sealed)), as: UTF8.self) }

        /// The person has typed the digits: the browser says its name.
        func confirm(_ name: String = "Firefox · macOS") throws { site.put("browser", try seal("browser", #"{"v":1,"name":"\#(name)"}"#)) }

        func join() async throws -> Paired {
            let joined = try await pairings.join(XCTUnwrap(PairCode.parse(test.link)))
            let done: Paired? = if case .Done(let with) = joined { with } else { nil }
            return try XCTUnwrap(done, "\(joined)")
        }

        func look() async throws -> [Received] { try await pairings.look() }
        func did(_ what: String) -> Int { site.asked.filter { $0 == what }.count }
    }

    /// Yesterday: a place removed long ago is no longer remembered at all.
    private let lately = currentTimeMillis() - 86_400_000

    private func place(_ name: String, _ lat: Double, _ at: Int) -> SavedPlace { SavedPlace(id: "id-\(name)", name: name, position: LatLon(lat, -0.42), created: lately / 1000, updatedAt: lately + at) }

    private func names(_ written: String) throws -> Set<String?> { Set(try JSON.parse(written)["places"].list.map { $0["name"].str }) }

    private func written(_ places: SavedPlace...) -> String { (["v": 1, "places": JSON(places.map(\.json))] as JSON).toString() }

    func testAPhoneThatReadsACodeSharesNothingBeforeTheDigitsAreTyped() async throws {
        let s = Scene(self, [place("Maison", 46.1, 0)])
        let with = try await s.join()
        // What went to the site: the phone's half whole, what it will be known by, and a word for the browser alone.
        XCTAssertEqual(s.site.asked, ["POST \(s.id)/phone"])
        XCTAssertEqual(s.site.phone["key"].str!.count, 87)
        XCTAssertEqual(s.site.phone["tokenHash"].str, Sealing.mark(with.token))
        XCTAssertEqual(with.token.count, 43)
        XCTAssertEqual(try s.open("hello", Sealed(iv: s.site.phone["hello"]["iv"].str!, ct: s.site.phone["hello"]["ct"].str!)), #"{"v":1,"name":"Pixel de Zoé"}"#)
        // The digits on the phone are the ones the browser waits for, and its key is the phone's.
        XCTAssertEqual(with.check, try s.browser().check)
        XCTAssertEqual(with.check!.count, 4)
        XCTAssertEqual(with.key, Sealing.write(try s.browser().key))
        XCTAssertNil(with.browser)
        XCTAssertEqual(s.pairings.items.value, [with])

        let first = try await s.look()
        XCTAssertEqual(first, [])
        XCTAssertEqual(s.site.asked, ["POST \(s.id)/phone", "GET \(s.id)"])
        XCTAssertTrue(s.site.items.isEmpty)

        // Kept from one start of the app to the next.
        XCTAssertEqual(Pairings(Relay(s.unsent.http()), s.prefs, s.places, { _ in }, "Pixel de Zoé").items.value, [with])

        try s.confirm()
        let second = try await s.look()
        XCTAssertEqual(second, [])
        let linked = try single(s.pairings.items.value)
        XCTAssertEqual(linked.browser, "Firefox · macOS")
        XCTAssertNil(linked.check)
        let there = try JSON.parse(s.open("places", XCTUnwrap(s.site.items["places"]).1))
        XCTAssertEqual(there["v"].num, 1.0)
        XCTAssertEqual(there["places"].list.map { Pair($0["id"].str, $0["name"].str) }, [Pair("id-Maison", "Maison")])
        XCTAssertEqual(LatLon.of(there["places"][0]["position"]["lat"].num, there["places"][0]["position"]["lon"].num), LatLon(46.1, -0.42))
        XCTAssertEqual(there["places"][0]["updatedAt"].num?.toLong(), lately)
    }

    func testThePlacesOfBothComeTogether() async throws {
        let home = place("Maison", 46.1, 0)
        let s = Scene(self, [home])
        _ = try await s.join()
        try s.confirm()
        _ = try await s.look()
        XCTAssertEqual(s.did("PUT \(s.id)/items/places"), 1)
        // Nothing has changed on either side: the site is asked how things are, and no more.
        let before = s.site.asked.count
        _ = try await s.look()
        XCTAssertEqual(Array(s.site.asked.dropFirst(before)), ["GET \(s.id)"])

        // The browser saves a place, and removes the phone's.
        let cafe = place("Café", 46.2, 1_000)
        s.site.put("places", try s.seal("places", written(home.copy { $0.deleted = true; $0.updatedAt = lately + 2_000 }, cafe)))
        _ = try await s.look()
        XCTAssertEqual(s.places.value.filter { !$0.deleted }.map(\.name), ["Café"])
        XCTAssertTrue(try XCTUnwrap(s.places.value.first { $0.name == "Maison" }).deleted)
        // The phone had nothing to add: it writes nothing back.
        XCTAssertEqual(s.did("PUT \(s.id)/items/places"), 1)

        // The phone saves one.
        let work = place("Travail", 46.3, 3_000)
        s.places.value = s.places.value + [work]
        _ = try await s.look()
        XCTAssertEqual(s.did("PUT \(s.id)/items/places"), 2)
        XCTAssertEqual(try names(s.open("places", XCTUnwrap(s.site.items["places"]).1)), ["Maison", "Café", "Travail"])
    }

    func testWhatTheBrowserSendsIsOpenedOnce() async throws {
        let s = Scene(self)
        _ = try await s.join()
        try s.confirm()
        let sent = try s.seal("sent", #"{"v":1,"at":1766230000500,"k":"place","n":"Café des Sélénites","p":[46.11799,-0.42984]}"#)
        s.site.send(sent)
        s.site.send(try s.seal("sent", #"{"v":1,"at":1766230000900,"k":"route","m":"walk","to":{"n":"Gare","p":[46.1212,-0.4257]}}"#))
        // Not a sending, and something sealed for another use: neither is opened, neither stops the rest.
        s.site.send(try s.seal("sent", #"{"v":1,"at":1766230000950,"k":"shout"}"#))
        s.site.send(try s.seal("places", #"{"v":1,"at":1766230000960,"k":"place","n":"Ailleurs","p":[1,2]}"#))
        let got = try await s.look()
        XCTAssertEqual(got.map(\.sending), [.Place(name: "Café des Sélénites", at: LatLon(46.11799, -0.42984)), .Way(mode: .Walk, from: nil, to: .Place(name: "Gare", at: LatLon(46.1212, -0.4257)))])
        XCTAssertEqual(got.map(\.n), [1, 2])
        // Until the app says it took them, they wait.
        let again = try await s.look()
        XCTAssertEqual(again, got)
        try await s.pairings.took(got)
        XCTAssertEqual(s.did("DELETE \(s.id)/sent/2"), 1)
        XCTAssertEqual(s.site.sent.map { $0.0 }, [3, 4])
        // What is left has nothing for this phone: it is cleared away.
        let left = try await s.look()
        XCTAssertEqual(left, [])
        XCTAssertTrue(s.site.sent.isEmpty)

        // The site gives the same sealed thing again: it is not opened twice.
        s.site.send(sent)
        let twice = try await s.look()
        XCTAssertEqual(twice, [])
        XCTAssertTrue(s.site.sent.isEmpty)
        XCTAssertEqual(try single(s.pairings.items.value).taken, [1766230000500, 1766230000900])
    }

    func testAPairingUndoneOrLeftUnfinishedIsForgotten() async throws {
        // Another phone had read the code.
        do {
            let s = Scene(self)
            s.site.phone = ["key": "x", "tokenHash": "y"]
            let joined = try await s.pairings.join(XCTUnwrap(PairCode.parse(link)))
            XCTAssertEqual(joined, .Taken)
            XCTAssertTrue(s.pairings.items.value.isEmpty)
        }
        // The code was over.
        do {
            let s = Scene(self)
            s.site.gone = true
            let joined = try await s.pairings.join(XCTUnwrap(PairCode.parse(link)))
            XCTAssertEqual(joined, .Gone)
            XCTAssertTrue(s.pairings.items.value.isEmpty)
        }
        // The browser gave up after wrong digits: the site knows the pairing no more.
        do {
            let s = Scene(self, [place("Maison", 46.1, 0)])
            _ = try await s.join()
            s.site.gone = true
            _ = try await s.look()
            XCTAssertTrue(s.pairings.items.value.isEmpty)
            XCTAssertEqual(s.places.value.count, 1)
        }
        // The digits were never typed: after an hour the phone undoes it, at the site too.
        do {
            let s = Scene(self)
            _ = try await s.join()
            s.clock += Pairings.UNSURE_MS - 1
            _ = try await s.look()
            XCTAssertEqual(s.pairings.items.value.count, 1)
            s.clock += 2
            _ = try await s.look()
            XCTAssertTrue(s.pairings.items.value.isEmpty)
            XCTAssertEqual(s.did("DELETE \(s.id)"), 1)
        }
        // A name only the browser could have sealed: one written by someone else leaves the pairing unfinished.
        do {
            let s = Scene(self)
            _ = try await s.join()
            s.site.put("browser", try Sealing.seal(Data(repeating: 7, count: 32), Pairing.about(s.id, "browser"), Data(#"{"v":1,"name":"Intrus"}"#.utf8)))
            _ = try await s.look()
            XCTAssertNil(try single(s.pairings.items.value).browser)
            XCTAssertFalse(s.site.items.keys.contains("places"))
        }
        // A site that does not answer changes nothing.
        do {
            let s = Scene(self)
            _ = try await s.join()
            try s.confirm()
            s.site.down = true
            let looked = try await s.look()
            XCTAssertEqual(looked, [])
            XCTAssertEqual(s.pairings.items.value.count, 1)
            s.site.down = false
            _ = try await s.look()
            XCTAssertEqual(try single(s.pairings.items.value).browser, "Firefox · macOS")
        }
        // Undone from the phone: forgotten here at once, and the site is told.
        do {
            let s = Scene(self)
            let with = try await s.join()
            try s.confirm()
            _ = try await s.look()
            try await s.pairings.unpair(single(s.pairings.items.value))
            XCTAssertTrue(s.pairings.items.value.isEmpty)
            XCTAssertTrue(s.site.gone)
            XCTAssertNotNil(with)
        }
    }

    func testAsksWhatTheSiteTakes() async throws {
        let home = place("Maison", 46.1, 0)
        let s = Scene(self, [home])
        _ = try await s.join()
        _ = try await s.look()
        try s.confirm()
        _ = try await s.look()
        s.site.put("places", try s.seal("places", written(home, place("Café", 46.2, 1_000))))
        s.site.send(try s.seal("sent", #"{"v":1,"at":1766230000500,"k":"place","n":"Café des Sélénites","p":[46.11799,-0.42984]}"#))
        try await s.pairings.took(s.look())
        try await s.pairings.unpair(single(s.pairings.items.value))

        let asked = "[\n" + s.site.kinds.map { "  \($0)" }.joined(separator: ",\n") + "\n]\n"
        XCTAssertEqual(asked, Testdata.text("pairing.json"), "testdata/pairing.json is no longer what the app asks: how to write it again is said above this class")
    }

    func testABrowserThatWroteMeanwhileIsReadAgain() async throws {
        let home = place("Maison", 46.1, 0)
        let s = Scene(self, [home])
        _ = try await s.join()
        try s.confirm()
        _ = try await s.look()
        // The browser writes between the phone's reading and its writing: the phone's own writing is refused once.
        let cafe = place("Café", 46.2, 1_000)
        let work = place("Travail", 46.3, 3_000)
        s.places.value = s.places.value + [work]
        var once = true
        let real = s.site
        let unsent = Unsent { request in
            if once && request.method == "PUT" && request.url.encodedPath.hasSuffix("/items/places") {
                once = false
                real.put("places", try! s.seal("places", self.written(home, cafe)))
            }
            return real.answer(request)
        }
        let pairings = Pairings(Relay(unsent.http()), s.prefs, s.places, { s.places.value = $0 }, "Pixel de Zoé", now: { s.clock })
        _ = try await pairings.look()
        XCTAssertEqual(Set(s.places.value.map(\.name)), ["Maison", "Café", "Travail"])
        XCTAssertEqual(try names(s.open("places", XCTUnwrap(real.items["places"]).1)), ["Maison", "Café", "Travail"])
        XCTAssertFalse(once)
    }
}
