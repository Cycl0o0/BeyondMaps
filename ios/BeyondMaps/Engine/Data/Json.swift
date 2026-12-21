import Foundation

// Reading answers: a field that is missing or of another type is nil, never a failure.

extension JSON {
    subscript(key: String) -> JSON? { fields?[key] }

    subscript(index: Int) -> JSON? {
        if case .array(let items) = self { items[safe: index] } else { nil }
    }

    var list: [JSON] {
        if case .array(let items) = self { items } else { [] }
    }

    /// What a text, a number or a yes holds, as it is written.
    var content: String? {
        switch self {
        case .string(let text): text
        case .number(let digits): digits
        case .bool(let value): value ? "true" : "false"
        default: nil
        }
    }

    /// A text, cleaned for display; numbers are read as text too.
    var str: String? { content.clean() }
    var num: Double? { content.flatMap(Double.init).flatMap { $0.isFinite ? $0 : nil } }
    var int: Int? { num?.toInt() }
    var long: Int? { num?.toLong() }
    var bool: Bool { content == "true" }

    /// A `[longitude, latitude]` pair.
    var lonLat: LatLon? { LatLon.of(self[1].num, self[0].num) }
}

extension Optional where Wrapped == JSON {
    subscript(key: String) -> JSON? { self?[key] }
    subscript(index: Int) -> JSON? { self?[index] }

    var list: [JSON] { self?.list ?? [] }
    var fields: JSON.Fields? { self?.fields }
    var content: String? { self?.content }
    var str: String? { self?.str }
    var num: Double? { self?.num }
    var int: Int? { self?.int }
    var long: Int? { self?.long }
    var bool: Bool { self?.bool == true }
    var lonLat: LatLon? { self?.lonLat }
}

func instant(_ text: String?) -> Instant? { text.flatMap(Instant.parse) }
