import Foundation

/// Grok, by xAI, through its Responses API: the assistant's words as they are written, and the tools of the app it asks
/// for. Asked only when the person asks something; nothing is kept on xAI's side (`store: false`).
final class Grok {
    private let http: Http
    private let key: String
    private let quota: Quota

    init(_ http: Http, _ key: String, _ quota: Quota) {
        self.http = http
        self.key = key
        self.quota = quota
    }

    var available: Bool { !key.isEmpty }

    /// What comes of a request.
    enum Event: Hashable {
        /// A piece of the answer.
        case Text(String)

        /// A tool of the app to use, with its arguments as JSON.
        case Call(callId: String, name: String, arguments: String)

        /// The answer is whole, and what it cost in tokens.
        case Done(input: Int, output: Int)
    }

    /// `input`: the conversation so far, in the API's items; `tools`: the functions it may call.
    func respond(_ input: JSON, _ tools: JSON, model: String = Grok.MODEL) throws -> AsyncThrowingStream<Event, Error> {
        if !available { throw ServiceException(.NoKey, Grok.NAME) }
        let body: JSON = [
            "model": JSON(model),
            "input": input,
            "tools": tools,
            "store": false,
            "stream": true,
            "parallel_tool_calls": true,
        ]
        let request = Http.post(Grok.URL, body, headers: ["Authorization": "Bearer \(key)", "Accept": "text/event-stream"])
        return AsyncThrowingStream { continuation in
            let reading = Task {
                do {
                    try self.quota.spend(.Grok)
                    for try await line in self.http.lines(Grok.NAME, request, secret: self.key) {
                        if let event = try Grok.event(line) { continuation.yield(event) }
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in reading.cancel() }
        }
    }

    static let NAME = "Grok"
    private static let URL = "https://api.x.ai/v1/responses"

    /// The fastest of xAI's models at choosing tools: about a second to the first call.
    static let MODEL = "grok-4.20-0309-non-reasoning"

    /// One line of the stream: a piece of text, a call, the end; nil for all the rest.
    static func event(_ line: String) throws -> Event? {
        if !line.hasPrefix("data:") { return nil }
        let data = line.dropping(prefix: "data:").trimmed
        if data.isEmpty || data == "[DONE]" { return nil }
        guard let j = try? JSON.parse(data) else { return nil }
        switch j["type"].raw {
        case "response.output_text.delta":
            return j["delta"].raw.map { Event.Text($0) }
        case "response.output_item.done":
            let item = j["item"]
            guard item["type"].raw == "function_call" else { return nil }
            guard let callId = item["call_id"].raw, let name = item["name"].raw else { return nil }
            return .Call(callId: callId, name: name, arguments: item["arguments"].raw ?? "{}")
        case "response.completed":
            let u = j["response"]["usage"]
            return .Done(input: u["input_tokens"].int ?? 0, output: u["output_tokens"].int ?? 0)
        case "response.failed", "response.incomplete", "error":
            throw ServiceException(.ServerError, NAME, (j["response"]["error"]["message"] ?? j["message"] ?? j["error"]["message"]).raw ?? j["type"].raw)
        default:
            return nil
        }
    }
}

private extension Optional where Wrapped == JSON {
    /// Text as it is, spaces included: the pieces of an answer are glued back together.
    var raw: String? { self?.content }
}
