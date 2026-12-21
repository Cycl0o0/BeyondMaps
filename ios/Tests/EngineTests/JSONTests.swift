import XCTest
@testable import Engine

final class JSONTests: XCTestCase {
    func testAnswersAreReadAsTheyAreWritten() throws {
        let j = try JSON.parse(" {\"b\": 1, \"a\": [true, null, 12.50, \"x\\n\\u00e9\\ud83d\\ude00\"], \"c\": {\"d\": -0.5e3}, \"n\": \" 42 \"} ")
        XCTAssertEqual(j.fields?.keys, ["b", "a", "c", "n"])
        XCTAssertEqual(j["b"].int, 1)
        XCTAssertEqual(j["a"][0].bool, true)
        XCTAssertEqual(j["a"][1], JSON.null)
        XCTAssertNil(j["a"][1].str)
        // A number keeps its digits when it is read as a text.
        XCTAssertEqual(j["a"][2].str, "12.50")
        XCTAssertEqual(j["a"][2].num, 12.5)
        XCTAssertEqual(j["a"][3].content, "x\né😀")
        XCTAssertEqual(j["c"]["d"].num, -500)
        XCTAssertEqual(j["n"].str, "42")
        XCTAssertNil(j["missing"]["deeper"][3].str)
        XCTAssertEqual(j["a"].list.count, 4)
        XCTAssertEqual(j["b"].list.count, 0)
        XCTAssertFalse(j["a"][1].bool)
        XCTAssertEqual(try JSON.parse("[2.5, 46.0]").lonLat, LatLon(46.0, 2.5))
        XCTAssertNil(try JSON.parse("[200, 46.0]").lonLat)
        XCTAssertEqual(try JSON.parse("1e400").num, nil)
        XCTAssertEqual(try JSON.parse("3000000000").int, 2_147_483_647)
        XCTAssertEqual(try JSON.parse("3000000000").long, 3_000_000_000)
    }

    func testWhatIsNotJSONIsRefused() {
        for bad in ["", "{", "[1,]", "{\"a\":}", "{'a':1}", "01", "1.", "\"abc", "tru", "[1] 2", "{\"a\" 1}", "\"a\\x\"", "nul", "-", "\"\u{01}\""] {
            XCTAssertThrowsError(try JSON.parse(bad), bad)
        }
        XCTAssertNoThrow(try JSON.parse("\u{FEFF}{}"))
        XCTAssertNoThrow(try JSON.parse(String(repeating: "[", count: 400) + String(repeating: "]", count: 400)))
        XCTAssertThrowsError(try JSON.parse(String(repeating: "[", count: 600) + String(repeating: "]", count: 600)))
    }

    func testWhatIsWrittenReadsBackTheSame() throws {
        let j: JSON = ["name": "Café \"du\" Quai\n", "at": ["lat": 46.118, "lon": -0.4298], "n": 3, "yes": true, "no": nil, "list": [1, "two", 3.0], "empty": [:], "none": []]
        XCTAssertEqual(j.toString(), "{\"name\":\"Café \\\"du\\\" Quai\\n\",\"at\":{\"lat\":46.118,\"lon\":-0.4298},\"n\":3,\"yes\":true,\"no\":null,\"list\":[1,\"two\",3.0],\"empty\":{},\"none\":[]}")
        XCTAssertEqual(try JSON.parse(j.toString()), j)
        XCTAssertEqual(try JSON.parse(j.pretty()), j)
        XCTAssertEqual(JSON([("a", 1)]).pretty(), "{\n  \"a\": 1\n}")
        XCTAssertEqual(JSON("\u{01}").toString(), "\"\\u0001\"")
        XCTAssertEqual(JSON(Double.nan), .null)
        XCTAssertEqual(j.with("n", 4)["n"].int, 4)
        XCTAssertEqual(j.with("n", 4).fields?.keys.first, "name")
        // The order of the fields is how it is written, not what it is.
        XCTAssertEqual(try JSON.parse("{\"a\":1,\"b\":2}"), try JSON.parse("{\"b\":2,\"a\":1}"))
    }
}
