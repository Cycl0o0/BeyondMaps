import Foundation

/// Why a service gave no answer, in the terms the interface explains.
enum Failure: String, CaseIterable, Hashable {
    /// No key in the app for this service.
    case NoKey

    /// The key was refused: revoked, expired or mistyped.
    case KeyRefused

    /// The key is good, but not for this.
    case Forbidden
    case NotFound
    case RateLimited

    /// The month's free allowance is spent, and the app is set to stay within it.
    case OverAllowance

    /// Through a site open to all: what it gives in a day is spent, its own day or this address's part of it.
    case OverDay
    case BadRequest
    case ServerError
    case Timeout
    case Offline
    case BadAnswer
}

struct ServiceException: Error, CustomStringConvertible {
    let failure: Failure
    let source: String
    let detail: String?

    init(_ failure: Failure, _ source: String, _ detail: String? = nil) {
        self.failure = failure
        self.source = source
        self.detail = detail
    }

    var message: String { "\(source): \(failure)" + (detail.map { " (\($0))" } ?? "") }
    var description: String { message }
}

/// The parameters of an address, in the order they are given. One without a value is left out.
struct Query: ExpressibleByDictionaryLiteral {
    private(set) var pairs: [(String, String?)] = []

    init() {}

    init(dictionaryLiteral elements: (String, String?)...) {
        for (key, value) in elements { self[key] = value }
    }

    /// A parameter given twice keeps its place and takes the last value.
    subscript(key: String) -> String? {
        get { pairs.first { $0.0 == key }?.1 }
        set {
            if let i = pairs.firstIndex(where: { $0.0 == key }) { pairs[i].1 = newValue } else { pairs.append((key, newValue)) }
        }
    }

    static func + (a: Query, b: Query) -> Query {
        var out = a
        for (key, value) in b.pairs { out[key] = value }
        return out
    }

    /// `a=1&b=two%20words`, or nil when nothing has a value.
    var encoded: String? {
        pairs.compactMap { key, value in value.map { Query.encode(key) + "=" + Query.encode($0) } }.joined(separator: "&").orNil
    }

    private static let plain = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._*")

    /// A name or a value, with every sign that means something in an address written as its code.
    static func encode(_ text: String) -> String { text.addingPercentEncoding(withAllowedCharacters: plain) ?? text }
}

/// What is asked of a server.
struct Request {
    var url: URL
    var method = "GET"
    var headers: [String: String] = [:]
    var body: Data? = nil

    func header(_ name: String) -> String? { headers.first { $0.key.caseInsensitiveCompare(name) == .orderedSame }?.value }

    mutating func removeHeader(_ name: String) {
        for key in headers.keys where key.caseInsensitiveCompare(name) == .orderedSame { headers[key] = nil }
    }
}

/// What a server answered, whatever it thinks of the request.
struct Response {
    var code: Int
    var headers: [String: String] = [:]
    var body = Data()

    var isSuccessful: Bool { (200..<300).contains(code) }

    func header(_ name: String) -> String? { headers.first { $0.key.caseInsensitiveCompare(name) == .orderedSame }?.value }
}

/// What carries requests: the network, or a test that answers in its place.
protocol Transport {
    func send(_ request: Request) async throws -> Response

    /// An answer read line by line as it comes; the lines are nil, and the answer whole, when the server refused.
    func stream(_ request: Request) async throws -> (Response, AsyncThrowingStream<String, Error>?)
}

extension Transport {
    func stream(_ request: Request) async throws -> (Response, AsyncThrowingStream<String, Error>?) {
        let answer = try await send(request)
        guard answer.isSuccessful else { return (answer, nil) }
        let lines = String(decoding: answer.body, as: UTF8.self).lines
        return (Response(code: answer.code, headers: answer.headers), AsyncThrowingStream { continuation in
            for line in lines { continuation.yield(line) }
            continuation.finish()
        })
    }
}

/// The network of the device.
final class Wire: NSObject, Transport, URLSessionTaskDelegate {
    private let waiting: TimeInterval
    private let lasting: TimeInterval

    /// `waiting`: seconds without a byte before giving up; `lasting`: seconds for the whole answer.
    init(waiting: TimeInterval = 15, lasting: TimeInterval = 20) {
        self.waiting = waiting
        self.lasting = lasting
    }

    private lazy var session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = waiting
        configuration.timeoutIntervalForResource = lasting
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
    }()

    /// Keys travel in queries and headers: they must not follow a redirection elsewhere.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    private func asked(_ request: Request) -> URLRequest {
        var out = URLRequest(url: request.url)
        out.httpMethod = request.method
        out.httpBody = request.body
        for (name, value) in request.headers { out.setValue(value, forHTTPHeaderField: name) }
        return out
    }

    private func headers(_ response: URLResponse) -> (Int, [String: String]) {
        guard let http = response as? HTTPURLResponse else { return (0, [:]) }
        var out = [String: String]()
        for (name, value) in http.allHeaderFields { out["\(name)"] = "\(value)" }
        return (http.statusCode, out)
    }

    func send(_ request: Request) async throws -> Response {
        let (data, response) = try await session.data(for: asked(request))
        let (code, headers) = headers(response)
        return Response(code: code, headers: headers, body: data.count > Http.MAX_BODY ? data.prefix(Http.MAX_BODY) : data)
    }

    func stream(_ request: Request) async throws -> (Response, AsyncThrowingStream<String, Error>?) {
        let (bytes, response) = try await session.bytes(for: asked(request))
        let (code, headers) = headers(response)
        var answer = Response(code: code, headers: headers)
        guard answer.isSuccessful else {
            for try await byte in bytes.prefix(Http.MAX_BODY) { answer.body.append(byte) }
            return (answer, nil)
        }
        return (answer, AsyncThrowingStream { continuation in
            let reading = Task {
                do {
                    for try await line in bytes.lines { continuation.yield(line) }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in reading.cancel() }
        })
    }
}

/// The shared HTTP client: JSON in and out, errors put in common terms, keys never in a message.
final class Http {
    private let transport: Transport

    /// The site that asks in the app's place, for a build that names one: every request comes by it.
    let doors: Doors?

    init(_ transport: Transport = Wire(), doors: Doors? = nil) {
        self.transport = transport
        self.doors = doors
    }

    func json(_ source: String, _ request: Request, secret: String = "") async throws -> JSON {
        let body = try await text(source, request, secret: secret)
        do {
            return try JSON.parse(body)
        } catch {
            throw ServiceException(.BadAnswer, source, "not JSON")
        }
    }

    func text(_ source: String, _ request: Request, secret: String = "") async throws -> String {
        let answer = try await send(source, request)
        let body = String(decoding: answer.body, as: UTF8.self)
        if !answer.isSuccessful { throw told(Http.failure(source, answer.code, body, secret)) }
        return body
    }

    /// A refusal is written in the log, or it would be seen nowhere. What was asked stays out of it, unless the app is being worked on.
    private func told(_ e: ServiceException) -> ServiceException {
        Log.w("Services", BuildConfig.DEBUG ? e.message : "\(e.source): \(e.failure)")
        return e
    }

    /// An answer that is not text: a tile, an image.
    func bytes(_ source: String, _ request: Request, secret: String = "") async throws -> Data {
        let answer = try await send(source, request)
        if !answer.isSuccessful { throw told(Http.failure(source, answer.code, String(decoding: answer.body, as: UTF8.self), secret)) }
        return answer.body
    }

    /// Where a link redirects to, without going there.
    func redirect(_ url: String) async throws -> String? {
        guard let address = URL(string: url) else { return nil }
        return try await send("link", Request(url: address, headers: ["User-Agent": "Mozilla/5.0"])).header("Location")
    }

    /// The lines of an answer as they come: words written while they are read.
    func lines(_ source: String, _ request: Request, secret: String = "") -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            let reading = Task {
                do {
                    let request = self.named(request)
                    let route = try self.doors?.through(request)
                    var (answer, lines) = try await self.transport.stream(route?.request ?? request)
                    if !answer.isSuccessful {
                        if let route, let doors = self.doors { answer = try doors.heard(answer, route.door, route.path, request) }
                        throw Http.failure(source, answer.code, String(decoding: answer.body, as: UTF8.self), secret)
                    }
                    guard let lines else { throw ServiceException(.BadAnswer, source, "no body") }
                    for try await line in lines { continuation.yield(line) }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: self.map(source, error))
                }
            }
            continuation.onTermination = { _ in reading.cancel() }
        }
    }

    private func named(_ request: Request) -> Request {
        if request.header("User-Agent") != nil { return request }
        var request = request
        request.headers["User-Agent"] = Http.USER_AGENT
        return request
    }

    private func send(_ source: String, _ request: Request) async throws -> Response {
        do {
            let request = named(request)
            guard let doors else { return try await transport.send(request) }
            return try await doors.intercept(request, transport.send)
        } catch {
            throw map(source, error)
        }
    }

    private func map(_ source: String, _ e: Error) -> Error {
        if e is ServiceException || e is CancellationError { return e }
        guard let e = e as? URLError else { return ServiceException(.Offline, source, "\(type(of: e))") }
        switch e.code {
        case .cancelled: return CancellationError()
        case .timedOut: return ServiceException(.Timeout, source)
        default: return ServiceException(.Offline, source, "URLError \(e.code.rawValue)")
        }
    }

    static let MAX_BODY = 24 * 1024 * 1024

    /// How the app names itself to the services: what it is, and where its source can be read when the build says.
    static let USER_AGENT: String = {
        let source = BuildConfig.SOURCE_URL.filter { ("!"..."~").contains($0) }
        return "BeyondMaps/\(BuildConfig.VERSION_NAME) (iOS)" + (source.isEmpty ? "" : " +\(source)")
    }()

    static func get(_ base: String, _ query: Query = [:], headers: [String: String] = [:]) -> Request {
        Request(url: url(base, query), headers: headers)
    }

    static func post(_ base: String, _ body: JSON, _ query: Query = [:], headers: [String: String] = [:]) -> Request {
        var all = headers
        if !all.keys.contains(where: { $0.caseInsensitiveCompare("Content-Type") == .orderedSame }) { all["Content-Type"] = "application/json; charset=utf-8" }
        return Request(url: url(base, query), method: "POST", headers: all, body: Data(body.toString().utf8))
    }

    private static func url(_ base: String, _ query: Query) -> URL {
        guard var parts = URLComponents(string: base) else { preconditionFailure("not an address: \(base.before("?"))") }
        if let more = query.encoded { parts.percentEncodedQuery = parts.percentEncodedQuery.map { $0 + "&" + more } ?? more }
        return parts.url!
    }

    /// A part of a path that comes from outside: a name, an id.
    static func segment(_ text: String) -> String { Query.encode(text) }

    static func failure(_ source: String, _ status: Int, _ body: String, _ secret: String) -> ServiceException {
        let shown = body.take(300)
        let detail = Pattern("\\s+").replace(secret.isEmpty ? shown : shown.replacingOccurrences(of: secret, with: "…"), " ")
        let kind: Failure =
            switch status {
            case 401, 498, 499: .KeyRefused
            case 403: .Forbidden
            case 404: .NotFound
            case 429: .RateLimited
            case 400...499: .BadRequest
            default: .ServerError
            }
        return ServiceException(kind, source, "HTTP \(status) \(detail)")
    }
}

/// Keeps requests to a shared community server apart, as its operators ask.
final class Pace {
    private let intervalMs: Int
    private let mutex = Mutex()
    private var last = 0

    init(_ intervalMs: Int) { self.intervalMs = intervalMs }

    func wait() async throws {
        try await mutex.withLock {
            let left = last + intervalMs - elapsedMillis()
            if last != 0 && left > 0 { try await delay(left) }
            last = elapsedMillis()
        }
    }
}
