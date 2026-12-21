import Foundation

/// A decoded Mapbox Vector Tile (MVT 2.1), the format of the four services, with the layers asked for.
final class VectorTile {
    let layers: [String: Layer]

    init(_ layers: [String: Layer]) { self.layers = layers }

    final class Layer {
        /// The size of the tile in its own units, usually 4096.
        let extent: Int
        let features: [Feature]

        init(_ extent: Int, _ features: [Feature]) {
            self.extent = extent
            self.features = features
        }
    }

    enum Shape: CaseIterable { case Unknown, Point, Line, Polygon }

    final class Feature {
        let shape: Shape
        private let properties: [String: Any]

        /// Points, lines or rings: x and y in turn.
        let parts: [[Int]]

        init(_ shape: Shape, _ properties: [String: Any], _ parts: [[Int]]) {
            self.shape = shape
            self.properties = properties
            self.parts = parts
        }

        func text(_ key: String) -> String? { (properties[key] as? String).clean() }
        func number(_ key: String) -> Double? { properties[key] as? Double }
    }

    /// Bytes that are not a tile.
    struct IOException: Error, CustomStringConvertible {
        let description: String

        init(_ description: String) { self.description = description }
    }

    /// Reads a tile; throws `IOException` when it is not one.
    static func read(_ bytes: Data, _ wanted: Set<String>) throws -> VectorTile {
        var layers = [String: Layer]()
        let r = Reader(Array(bytes), 0, bytes.count)
        while !r.done {
            let key = try toInt(r.varint())
            if key == 3 << 3 | 2 {
                if let (name, l) = try layer(try r.message(), wanted) { layers[name] = l }
            } else {
                try r.skip(key & 7)
            }
        }
        return VectorTile(layers)
    }

    private static func layer(_ r: Reader, _ wanted: Set<String>) throws -> (String, Layer)? {
        var name = ""
        var extent = 4096
        var keys = [String]()
        var values = [Any]()
        var raw = [Reader]()
        while !r.done {
            let key = try toInt(r.varint())
            switch key {
            case 1 << 3 | 2:
                name = try r.text()
                if !wanted.contains(name) { return nil }
            case 2 << 3 | 2: raw.append(try r.message())
            case 3 << 3 | 2: keys.append(try r.text())
            case 4 << 3 | 2: values.append(try value(try r.message()))
            case 5 << 3: extent = max(try toInt(r.varint()), 1)
            default: try r.skip(key & 7)
            }
        }
        return (name, Layer(extent, try raw.map { try feature($0, keys, values) }))
    }

    private static func feature(_ r: Reader, _ keys: [String], _ values: [Any]) throws -> Feature {
        var shape = Shape.Unknown
        var properties = [String: Any]()
        var parts = [[Int]]()
        while !r.done {
            let key = try toInt(r.varint())
            switch key {
            case 2 << 3 | 2:
                let tags = try r.message()
                while !tags.done {
                    let k = keys[safe: try toInt(tags.varint())]
                    let v = values[safe: try toInt(tags.varint())]
                    if let k, let v { properties[k] = v }
                }
            case 3 << 3: shape = Shape.allCases[safe: try toInt(r.varint())] ?? .Unknown
            case 4 << 3 | 2: parts = try geometry(try r.message())
            default: try r.skip(key & 7)
            }
        }
        return Feature(shape, properties, parts)
    }

    /// Numbers of every type are read as `Double`.
    private static func value(_ r: Reader) throws -> Any {
        var value: Any = false
        while !r.done {
            let key = try toInt(r.varint())
            switch key {
            case 1 << 3 | 2: value = try r.text()
            case 2 << 3 | 5: value = Double(Float(bitPattern: UInt32(truncatingIfNeeded: try r.fixed(4))))
            case 3 << 3 | 1: value = Double(bitPattern: UInt64(truncatingIfNeeded: try r.fixed(8)))
            case 4 << 3, 5 << 3: value = Double(try r.varint())
            case 6 << 3:
                let it = try r.varint()
                value = Double(Int(bitPattern: UInt(bitPattern: it) >> 1) ^ -(it & 1))
            case 7 << 3: value = try r.varint() != 0
            default: try r.skip(key & 7)
            }
        }
        return value
    }

    private static func geometry(_ r: Reader) throws -> [[Int]] {
        var parts = [[Int]]()
        var points = [Int]()
        // The cursor is 32-bit and wraps around.
        var x: Int32 = 0
        var y: Int32 = 0
        func add(_ a: Int, _ b: Int) {
            points.append(a)
            points.append(b)
        }
        func close() {
            if !points.isEmpty { parts.append(points) }
            points.removeAll(keepingCapacity: true)
        }
        while !r.done {
            let command = try toInt(r.varint())
            let count = Int(UInt32(truncatingIfNeeded: command) >> 3)
            switch command & 7 {
            case 1, 2:
                for _ in 0..<count {
                    x &+= zigzag(try r.varint())
                    y &+= zigzag(try r.varint())
                    if command & 7 == 1 { close() }
                    add(Int(x), Int(y))
                }
            case 7: if points.count >= 2 { add(points[0], points[1]) }
            default: throw IOException("unknown drawing command")
            }
        }
        close()
        return parts
    }

    private static func zigzag(_ n: Int) -> Int32 { Int32(truncatingIfNeeded: Int(bitPattern: UInt(bitPattern: n) >> 1) ^ -(n & 1)) }

    /// The low 32 bits: keys, counts and commands are 32-bit numbers.
    private static func toInt(_ n: Int) -> Int { Int(Int32(truncatingIfNeeded: n)) }

    /// The little of protocol buffers that tiles use.
    private final class Reader {
        private let bytes: [UInt8]
        private var at: Int
        private let end: Int

        init(_ bytes: [UInt8], _ at: Int, _ end: Int) {
            self.bytes = bytes
            self.at = at
            self.end = end
        }

        var done: Bool { at >= end }

        func varint() throws -> Int {
            var value = 0
            var shift = 0
            while shift < 64 {
                if at >= end { throw IOException("cut short") }
                let b = Int(bytes[at])
                at += 1
                value = value | ((b & 0x7f) &<< shift)
                if b & 0x80 == 0 { return value }
                shift += 7
            }
            throw IOException("number too long")
        }

        private func take(_ size: Int) throws -> Int {
            if size < 0 || size > end - at { throw IOException("cut short") }
            defer { at += size }
            return at
        }

        func message() throws -> Reader {
            let size = try varint()
            let start = try take(size)
            return Reader(bytes, start, at)
        }

        func text() throws -> String {
            let size = try varint()
            let start = try take(size)
            return String(decoding: bytes[start..<start + size], as: UTF8.self)
        }

        func fixed(_ size: Int) throws -> Int {
            let start = try take(size)
            var value = 0
            for i in stride(from: size - 1, through: 0, by: -1) { value = (value &<< 8) | Int(bytes[start + i]) }
            return value
        }

        func skip(_ wire: Int) throws {
            switch wire {
            case 0: _ = try varint()
            case 1: _ = try take(8)
            case 2: _ = try take(try varint())
            case 5: _ = try take(4)
            default: throw IOException("unknown field type")
            }
        }
    }
}
