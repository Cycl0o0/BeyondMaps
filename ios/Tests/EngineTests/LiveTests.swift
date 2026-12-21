import XCTest
@testable import Engine

/// The phone must say exactly what the relay and the pages of the site understand: their known answers (web/scripts/vectors.mjs).
final class LiveTests: XCTestCase {
    private let known = Testdata.json("../web/test/vectors.json")
    private var site: String { known["invite"]["server"].str! }
    private func hex(_ text: String) -> Data { Data(Array(text).chunked(2).map { UInt8(String($0), radix: 16)! }) }

    func testKeysOutOfASecret() throws {
        // RFC 5869, first case.
        XCTAssertEqual(
            Sealing.derive(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("f0f1f2f3f4f5f6f7f8f9"), 42, hex("000102030405060708090a0b0c")),
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
        )
        let keys = try XCTUnwrap(ShareKeys.of(known["secret"].str!))
        XCTAssertEqual(keys.id, known["shareId"].str)
        // The link as the site writes it, whatever path its page of a live position has.
        let path = known["link"].str!.dropping(prefix: site).before("#")
        XCTAssertEqual(keys.link("\(site)/", path), known["link"].str)
        XCTAssertEqual(keys.link(site, "/"), "\(site)/#" + known["secret"].str!)
        XCTAssertEqual(Sealing.mark(known["writeToken"].str!), known["writeTokenHash"].str)
        XCTAssertNil(ShareKeys.of("too short"))
    }

    func testOpensWhatTheRelayKnows() throws {
        let keys = try XCTUnwrap(ShareKeys.of(known["secret"].str!))
        let p = try XCTUnwrap(keys.open(Sealed(iv: known["iv"].str!, ct: known["ct"].str!)))
        let said = try JSON.parse(known["plaintext"].str!)
        XCTAssertEqual(p.lat, said["lat"].num!, accuracy: 1e-9)
        XCTAssertEqual(p.seq, said["seq"].num!.toLong())
        // Another share cannot open it.
        XCTAssertNil(try ShareKeys.new().open(Sealed(iv: known["iv"].str!, ct: known["ct"].str!)))
    }

    func testSaysOnlyWhatItKnows() throws {
        let keys = ShareKeys.new()
        let p = LivePosition(seq: 7, t: 1_797_253_402_000, lat: 46.1178, lon: -0.4292, acc: 4.0, dest: "Gare de Sainte-Lune", eta: 1_797_254_000_000)
        let sealed = try keys.seal(p)
        XCTAssertEqual(try keys.open(sealed), p)
        XCTAssertNotEqual(sealed.ct, try keys.seal(p).ct, "the same twice looks different")
        let text = p.json.toString()
        XCTAssertFalse(text.contains("null") || text.contains("bat"), text)
        XCTAssertTrue(text.contains("\"v\":1"), text)
    }

    func testAPasswordIsStretched() {
        // RFC 7914, section 11: PBKDF2-HMAC-SHA256.
        XCTAssertEqual(Sealing.stretch("passwd", Data("salt".utf8), 1), hex("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc"))
        XCTAssertEqual(Sealing.stretch("Password", Data("NaCl".utf8), 80_000), hex("4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56"))
        // An accent typed in one character or in two is the same password.
        XCTAssertEqual(Sealing.stretch("\u{00e9}t\u{00e9}", Data(count: 16), 10), Sealing.stretch("e\u{0301}te\u{0301}", Data(count: 16), 10))
    }

    func testInvitations() throws {
        let expected = known["invite"]
        for text in [expected["link"].str!, expected["appLink"].str!, expected["payload"].str!, " \(expected["link"].str!)\n"] {
            let i = try XCTUnwrap(Invitation.parse(text))
            XCTAssertEqual(i.key, expected["key"].str)
            XCTAssertEqual(i.server, site)
            XCTAssertEqual(i.name, expected["name"].str)
        }
        for wrong in ["", "hello", "\(site)/live#" + known["secret"].str!, String(expected["link"].str!.dropLast(9))] { XCTAssertNil(Invitation.parse(wrong), wrong) }
        XCTAssertEqual(Invitation.origin("https://Maps.Example.org/"), "https://maps.example.org")
        XCTAssertEqual(Invitation.origin("http://localhost:5173"), "http://localhost:5173")
        for wrong in ["http://maps.example.org", "https://maps.example.org/x", "https://me@maps.example.org", "maps.example.org"] { XCTAssertNil(Invitation.origin(wrong), wrong) }
        // What is typed in the field of the site: the address alone is enough.
        XCTAssertEqual(Accounts.address(" Maps.Example.org/ "), "https://maps.example.org")
        XCTAssertEqual(Accounts.address("https://maps.example.org:8443"), "https://maps.example.org:8443")
        for wrong in ["", "maps.example.org/app", "http://maps.example.org", "not an address"] { XCTAssertNil(Accounts.address(wrong), wrong) }
    }
}
