import Foundation
@testable import Engine

/// The answers and the tiles the tests of every version read (testdata/README.md).
enum Testdata {
    private static let root = ProcessInfo.processInfo.environment["BEYONDMAPS_TESTDATA"].map { URL(fileURLWithPath: $0) }
        ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("testdata")

    static func url(_ path: String) -> URL { root.appendingPathComponent(path) }

    static func bytes(_ path: String) -> Data { try! Data(contentsOf: url(path)) }

    static func text(_ path: String) -> String { String(decoding: bytes(path), as: UTF8.self) }

    static func json(_ path: String) -> JSON { try! JSON.parse(bytes(path)) }

    /// One of the made-up answers of the services, by its name.
    static func answer(_ name: String) -> JSON { json("answers/\(name).json") }
}
