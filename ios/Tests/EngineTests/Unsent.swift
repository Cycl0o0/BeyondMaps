import Foundation
@testable import Engine

/// The end of the line for a test: what was about to leave is kept, and answered from here. Nothing is sent.
final class Unsent: Transport {
    private let answer: (Request) -> (Int, String)
    private let lock = NSLock()
    private var kept: [Request] = []

    init(_ answer: @escaping (Request) -> (Int, String) = { _ in (200, "{}") }) { self.answer = answer }

    var asked: [Request] { lock.withLock { kept } }

    func send(_ request: Request) async throws -> Response {
        lock.withLock { kept.append(request) }
        let (status, body) = answer(request)
        return Response(code: status, headers: ["Content-Type": "application/json"], body: Data(body.utf8))
    }

    /// The app's client, ending here after the doors of a site when one is given.
    func http(_ doors: Doors? = nil) -> Http { Http(self, doors: doors) }
}
