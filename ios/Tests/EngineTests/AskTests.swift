import XCTest
@testable import Engine

/// Topo: the places it names, the questions typed in the search, its words, and the stream of Grok.
final class AskTests: XCTestCase {
    /// Grok writes "ici" for "here" as often as not.
    func testPlacesAsTheAssistantNamesThem() {
        for w in [nil, "", "here", "ici", "Ma position", "près de moi", "où je suis"] as [String?] { XCTAssertEqual(Reference.of(w), .Here, w ?? "nil") }
        XCTAssertEqual(Reference.of("la carte"), .Shown)
        XCTAssertEqual(Reference.of("Maison"), .Home)
        XCTAssertEqual(Reference.of("chez moi"), .Home)
        XCTAssertEqual(Reference.of("boulot"), .Work)
        XCTAssertEqual(Reference.of("46.1185,-0.43"), .At(LatLon(46.1185, -0.43)))
        XCTAssertEqual(Reference.of("#2"), .Result(2))
        XCTAssertEqual(Reference.of("n°3"), .Result(3))
        XCTAssertEqual(Reference.of(" Halle aux Comètes "), .Named("Halle aux Comètes"))
    }

    func testAQuestionGoesToTopo() {
        for q in ["un café calme ouvert ?", "Où manger vegan près d'ici", "comment aller à la gare", "how far is the beach", "trouve-moi une pharmacie de garde", "le prochain tram pour rentrer à la maison"] {
            XCTAssertTrue(Questions.like(q), q)
        }
        for q in ["boulangerie", "Halle aux Comètes", "12 rue des Marées", "où"] { XCTAssertFalse(Questions.like(q), q) }
    }

    func testItsWordsReadAsText() {
        let lines = Prose.read("**Café du Quai** est ouvert.\n- à *200 m*\n2. `Vieux-Port`\n## Ensuite")
        XCTAssertEqual(lines[0].parts, [Prose.Part(text: "Café du Quai", bold: true), Prose.Part(text: " est ouvert.", bold: false)])
        XCTAssertEqual(lines[1].mark, "•")
        XCTAssertEqual(lines[1].parts.map(\.text).joined(), "à 200 m")
        XCTAssertEqual(lines[2].mark, "2.")
        XCTAssertEqual(lines[2].parts.map(\.text), ["Vieux-Port"])
        XCTAssertEqual(lines[3].parts, [Prose.Part(text: "Ensuite", bold: true)])
        XCTAssertNil(lines[3].mark)
    }

    /// Lines as xAI's Responses API streams them, on 18 December 2026: text in pieces, a call whole, then the end.
    func testTheStreamOfGrok() throws {
        let text = try [
            "event: response.output_text.delta",
            #"data: {"sequence_number": 4, "type": "response.output_text.delta", "content_index": 0, "delta": "Bonjour", "item_id": "msg_1", "output_index": 0, "logprobs": []}"#,
            #"data: {"sequence_number": 5, "type": "response.output_text.delta", "content_index": 0, "delta": " !", "item_id": "msg_1", "output_index": 0, "logprobs": []}"#,
            #"data: {"sequence_number": 6, "type": "response.output_text.done", "content_index": 0, "item_id": "msg_1", "output_index": 0, "text": "Bonjour !"}"#,
            "",
        ].compactMap { try Grok.event($0) }
        XCTAssertEqual(text, [.Text("Bonjour"), .Text(" !")])
        let call = try Grok.event(#"data: {"sequence_number": 5, "type": "response.output_item.done", "item": {"arguments": "{\"query\":\"boulangerie\",\"near\":\"ici\"}", "call_id": "call-d3c0-0", "name": "search_places", "type": "function_call", "id": "fc_1", "status": "completed"}, "output_index": 0}"#)
        XCTAssertEqual(call, .Call(callId: "call-d3c0-0", name: "search_places", arguments: #"{"query":"boulangerie","near":"ici"}"#))
        // The message item, done, is no call.
        XCTAssertNil(try Grok.event(#"data: {"type": "response.output_item.done", "item": {"type": "message", "content": []}}"#))
        XCTAssertEqual(try Grok.event(#"data: {"type": "response.completed", "response": {"usage": {"input_tokens": 444, "output_tokens": 20}}}"#), .Done(input: 444, output: 20))
        do {
            _ = try Grok.event(#"data: {"type": "response.failed", "response": {"error": {"message": "overloaded"}}}"#)
            XCTFail("a failure was read as an answer")
        } catch let e as ServiceException {
            XCTAssertEqual(e.failure, .ServerError)
        }
    }

    /// xAI refuses a tool whose parameters are not an object.
    func testEveryToolIsWellFormed() throws {
        XCTAssertEqual(SCHEMAS.list.count, 16)
        for t in SCHEMAS.list {
            XCTAssertEqual(t["type"].content, "function")
            let name = try XCTUnwrap(t["name"].content)
            XCTAssertNotNil(name.range(of: "^[a-z_]+$", options: .regularExpression), name)
            let p = t["parameters"]
            XCTAssertEqual(p["type"].content, "object")
            let properties = Set(try XCTUnwrap(p["properties"]?.fields).keys)
            for r in p["required"].list { XCTAssertTrue(properties.contains(r.content ?? ""), "\(name): \(r)") }
        }
        XCTAssertEqual(Set(SCHEMAS.list.compactMap { $0["name"].content }).count, 16)
    }

    /// AccuWeather's terms keep its data from AI models: the assistant learns that the weather is shown, and nothing of it.
    func testTheWeatherIsShownNotTold() throws {
        let told = try XCTUnwrap(skyShown("Sainte-Lune").fields)
        XCTAssertEqual(Set(told.keys), ["shown", "place", "note"])
        XCTAssertEqual(told["place"].content, "Sainte-Lune")
        // Not a figure in it, whatever the weather was.
        XCTAssertFalse(skyShown("Sainte-Lune").toString().contains { $0.isNumber })
        XCTAssertEqual(skyShown(nil)["place"].content, "the point asked for")
        let tool = try XCTUnwrap(SCHEMAS.list.first { $0["name"].content == "weather" })
        XCTAssertTrue(tool["description"].content?.contains("not told its figures") == true)
    }
}
