import Foundation

/// A JSON value as it was written: an object keeps the order of its fields, a number its digits.
indirect enum JSON: Hashable {
    case null
    case bool(Bool)

    /// A number, by its digits.
    case number(String)
    case string(String)
    case array([JSON])
    case object(Fields)

    /// The fields of an object, in the order they were written.
    struct Fields: Hashable, Sequence {
        private(set) var keys: [String] = []
        private var values: [String: JSON] = [:]

        init() {}

        init(_ pairs: [(String, JSON)]) {
            for (key, value) in pairs { self[key] = value }
        }

        var count: Int { keys.count }
        var isEmpty: Bool { keys.isEmpty }

        func contains(_ key: String) -> Bool { values[key] != nil }

        subscript(key: String) -> JSON? {
            get { values[key] }
            set {
                if let newValue {
                    if values.updateValue(newValue, forKey: key) == nil { keys.append(key) }
                } else if values.removeValue(forKey: key) != nil {
                    keys.removeAll { $0 == key }
                }
            }
        }

        func makeIterator() -> IndexingIterator<[(key: String, value: JSON)]> { keys.map { (key: $0, value: values[$0]!) }.makeIterator() }

        static func == (a: Fields, b: Fields) -> Bool { a.values == b.values }

        func hash(into hasher: inout Hasher) { hasher.combine(values) }
    }

    init(_ value: String) { self = .string(value) }
    init(_ value: Bool) { self = .bool(value) }
    init(_ value: Int) { self = .number(String(value)) }

    /// A number that is not one (the result of a division by nothing) has no JSON: it is written as nothing.
    init(_ value: Double) { self = value.isFinite ? .number("\(value)") : .null }
    init(_ values: [JSON]) { self = .array(values) }
    init(_ fields: [(String, JSON)]) { self = .object(Fields(fields)) }

    static func of(_ value: String?) -> JSON { value.map { JSON($0) } ?? .null }
    static func of(_ value: Int?) -> JSON { value.map { JSON($0) } ?? .null }
    static func of(_ value: Double?) -> JSON { value.map { JSON($0) } ?? .null }

    /// The fields of an object; nil for anything else.
    var fields: Fields? {
        if case .object(let fields) = self { fields } else { nil }
    }

    /// This object with a field more, or with another value for it.
    func with(_ key: String, _ value: JSON) -> JSON {
        var fields = fields ?? Fields()
        fields[key] = value
        return .object(fields)
    }
}

extension JSON: ExpressibleByStringLiteral, ExpressibleByIntegerLiteral, ExpressibleByFloatLiteral, ExpressibleByBooleanLiteral, ExpressibleByArrayLiteral, ExpressibleByDictionaryLiteral, ExpressibleByNilLiteral {
    init(stringLiteral value: String) { self = .string(value) }
    init(integerLiteral value: Int) { self.init(value) }
    init(floatLiteral value: Double) { self.init(value) }
    init(booleanLiteral value: Bool) { self = .bool(value) }
    init(arrayLiteral elements: JSON...) { self = .array(elements) }
    init(dictionaryLiteral elements: (String, JSON)...) { self = .object(Fields(elements)) }
    init(nilLiteral: ()) { self = .null }
}

// ----- Reading -----

/// Why a text could not be read.
struct NotJSON: Error, CustomStringConvertible {
    let description: String
}

extension JSON {
    /// Reads a text; throws `NotJSON` when it is not one.
    static func parse(_ text: String) throws -> JSON { try parse(Array(text.utf8)) }

    static func parse(_ data: Data) throws -> JSON { try parse(Array(data)) }

    private static func parse(_ bytes: [UInt8]) throws -> JSON {
        var reader = Reader(bytes)
        reader.space()
        let value = try reader.value(0)
        reader.space()
        guard reader.at == bytes.count else { throw NotJSON(description: "something after the value, at \(reader.at)") }
        return value
    }

    private struct Reader {
        let b: [UInt8]
        var at = 0

        init(_ bytes: [UInt8]) {
            b = bytes
            // A byte order mark says nothing.
            if b.starts(with: [0xEF, 0xBB, 0xBF]) { at = 3 }
        }

        mutating func space() {
            while at < b.count, b[at] == 0x20 || b[at] == 0x0A || b[at] == 0x0D || b[at] == 0x09 { at += 1 }
        }

        func bad(_ what: String) -> NotJSON { NotJSON(description: "\(what), at \(at)") }

        mutating func value(_ depth: Int) throws -> JSON {
            guard depth < 512 else { throw bad("too deep") }
            guard at < b.count else { throw bad("ends early") }
            switch b[at] {
            case UInt8(ascii: "{"):
                at += 1
                var fields = [(String, JSON)]()
                space()
                if at < b.count, b[at] == UInt8(ascii: "}") {
                    at += 1
                    return .object(Fields())
                }
                while true {
                    space()
                    guard at < b.count, b[at] == UInt8(ascii: "\"") else { throw bad("a name was expected") }
                    let key = try string()
                    space()
                    guard at < b.count, b[at] == UInt8(ascii: ":") else { throw bad("a colon was expected") }
                    at += 1
                    space()
                    fields.append((key, try value(depth + 1)))
                    space()
                    guard at < b.count else { throw bad("ends early") }
                    if b[at] == UInt8(ascii: ",") {
                        at += 1
                    } else if b[at] == UInt8(ascii: "}") {
                        at += 1
                        return .object(Fields(fields))
                    } else {
                        throw bad("a comma was expected")
                    }
                }
            case UInt8(ascii: "["):
                at += 1
                var items = [JSON]()
                space()
                if at < b.count, b[at] == UInt8(ascii: "]") {
                    at += 1
                    return .array(items)
                }
                while true {
                    space()
                    items.append(try value(depth + 1))
                    space()
                    guard at < b.count else { throw bad("ends early") }
                    if b[at] == UInt8(ascii: ",") {
                        at += 1
                    } else if b[at] == UInt8(ascii: "]") {
                        at += 1
                        return .array(items)
                    } else {
                        throw bad("a comma was expected")
                    }
                }
            case UInt8(ascii: "\""):
                return .string(try string())
            case UInt8(ascii: "t"):
                try word("true")
                return .bool(true)
            case UInt8(ascii: "f"):
                try word("false")
                return .bool(false)
            case UInt8(ascii: "n"):
                try word("null")
                return .null
            default:
                return .number(try number())
            }
        }

        private mutating func word(_ word: String) throws {
            let w = Array(word.utf8)
            guard at + w.count <= b.count, Array(b[at..<at + w.count]) == w else { throw bad("not a value") }
            at += w.count
        }

        private mutating func number() throws -> String {
            let start = at
            func digit(_ i: Int) -> Bool { i < b.count && b[i] >= 0x30 && b[i] <= 0x39 }
            if at < b.count, b[at] == UInt8(ascii: "-") { at += 1 }
            guard digit(at) else { throw bad("not a value") }
            if b[at] == 0x30 { at += 1 } else { while digit(at) { at += 1 } }
            if at < b.count, b[at] == UInt8(ascii: "."), digit(at + 1) {
                at += 1
                while digit(at) { at += 1 }
            }
            if at < b.count, b[at] == UInt8(ascii: "e") || b[at] == UInt8(ascii: "E") {
                var i = at + 1
                if i < b.count, b[i] == UInt8(ascii: "+") || b[i] == UInt8(ascii: "-") { i += 1 }
                if digit(i) {
                    at = i
                    while digit(at) { at += 1 }
                }
            }
            return String(decoding: b[start..<at], as: UTF8.self)
        }

        private mutating func string() throws -> String {
            at += 1
            let start = at
            // Most have nothing to undo: they are taken as they are.
            while at < b.count, b[at] != UInt8(ascii: "\""), b[at] != UInt8(ascii: "\\"), b[at] >= 0x20 { at += 1 }
            guard at < b.count, b[at] >= 0x20 else { throw bad("a text that does not end") }
            if b[at] == UInt8(ascii: "\"") {
                defer { at += 1 }
                return String(decoding: b[start..<at], as: UTF8.self)
            }
            var out = Array(b[start..<at])
            while true {
                guard at < b.count, b[at] >= 0x20 else { throw bad("a text that does not end") }
                let c = b[at]
                at += 1
                if c == UInt8(ascii: "\"") { return String(decoding: out, as: UTF8.self) }
                guard c == UInt8(ascii: "\\") else {
                    out.append(c)
                    continue
                }
                guard at < b.count else { throw bad("a text that does not end") }
                let e = b[at]
                at += 1
                switch e {
                case UInt8(ascii: "\""), UInt8(ascii: "\\"), UInt8(ascii: "/"): out.append(e)
                case UInt8(ascii: "b"): out.append(0x08)
                case UInt8(ascii: "f"): out.append(0x0C)
                case UInt8(ascii: "n"): out.append(0x0A)
                case UInt8(ascii: "r"): out.append(0x0D)
                case UInt8(ascii: "t"): out.append(0x09)
                case UInt8(ascii: "u"):
                    var unit = try hex()
                    // Two halves of one sign, written one after the other.
                    if (0xD800...0xDBFF).contains(unit), at + 1 < b.count, b[at] == UInt8(ascii: "\\"), b[at + 1] == UInt8(ascii: "u") {
                        let back = at
                        at += 2
                        let low = try hex()
                        if (0xDC00...0xDFFF).contains(low) { unit = 0x10000 + ((unit - 0xD800) << 10) + (low - 0xDC00) } else { at = back }
                    }
                    out.append(contentsOf: Array(String(Character(Unicode.Scalar(unit) ?? "\u{FFFD}")).utf8))
                default: throw bad("an escape that means nothing")
                }
            }
        }

        private mutating func hex() throws -> UInt32 {
            guard at + 4 <= b.count, let unit = UInt32(String(decoding: b[at..<at + 4], as: UTF8.self), radix: 16) else { throw bad("an escape that means nothing") }
            at += 4
            return unit
        }
    }
}

// ----- Writing -----

extension JSON {
    /// On one line, with nothing between its parts.
    func toString() -> String {
        var out = ""
        write(&out, nil, 0)
        return out
    }

    /// One field or item a line, two spaces deeper at each level.
    func pretty() -> String {
        var out = ""
        write(&out, "  ", 0)
        return out
    }

    private func write(_ out: inout String, _ indent: String?, _ depth: Int) {
        func line(_ depth: Int) {
            guard let indent else { return }
            out += "\n" + String(repeating: indent, count: depth)
        }
        switch self {
        case .null: out += "null"
        case .bool(let value): out += value ? "true" : "false"
        case .number(let digits): out += digits
        case .string(let text): JSON.quote(text, &out)
        case .array(let items):
            if items.isEmpty {
                out += "[]"
                return
            }
            out += "["
            for (i, item) in items.enumerated() {
                if i > 0 { out += "," }
                line(depth + 1)
                item.write(&out, indent, depth + 1)
            }
            line(depth)
            out += "]"
        case .object(let fields):
            if fields.isEmpty {
                out += "{}"
                return
            }
            out += "{"
            for (i, field) in fields.enumerated() {
                if i > 0 { out += "," }
                line(depth + 1)
                JSON.quote(field.key, &out)
                out += indent == nil ? ":" : ": "
                field.value.write(&out, indent, depth + 1)
            }
            line(depth)
            out += "}"
        }
    }

    private static func quote(_ text: String, _ out: inout String) {
        out += "\""
        for scalar in text.unicodeScalars {
            switch scalar {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            case "\u{08}": out += "\\b"
            case "\u{0C}": out += "\\f"
            default:
                if scalar.value < 0x20 { out += String(format: "\\u%04x", scalar.value) } else { out.unicodeScalars.append(scalar) }
            }
        }
        out += "\""
    }
}
