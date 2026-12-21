import Foundation

// What lists and numbers are asked all over the engine, and Swift has no word for.

extension Collection {
    /// The element at a place, or nil when there is none.
    subscript(safe index: Index) -> Element? { indices.contains(index) ? self[index] : nil }
}

extension Comparable {
    /// This value, kept between two others.
    func clamped(_ low: Self, _ high: Self) -> Self { min(max(self, low), high) }
}

extension Sequence {
    func sumOf<T: AdditiveArithmetic>(_ value: (Element) -> T) -> T { reduce(.zero) { $0 + value($1) } }

    /// In an order, those it does not tell apart staying as they were.
    func sortedWith(_ before: (Element, Element) -> Bool) -> [Element] {
        enumerated().sorted { a, b in before(a.element, b.element) || !before(b.element, a.element) && a.offset < b.offset }.map(\.element)
    }

    func sortedBy<T: Comparable>(_ key: (Element) -> T) -> [Element] { sortedWith { key($0) < key($1) } }

    func sortedByDescending<T: Comparable>(_ key: (Element) -> T) -> [Element] { sortedWith { key($0) > key($1) } }

    /// The first of those with the least of something; nil when there is none.
    func minBy<T: Comparable>(_ key: (Element) -> T) -> Element? { self.min { key($0) < key($1) } }

    func maxBy<T: Comparable>(_ key: (Element) -> T) -> Element? {
        var best: (Element, T)?
        for element in self {
            let k = key(element)
            if best == nil || k > best!.1 { best = (element, k) }
        }
        return best?.0
    }

    /// One of each: the first that gives a key.
    func distinctBy<K: Hashable>(_ key: (Element) -> K) -> [Element] {
        var seen = Set<K>()
        return filter { seen.insert(key($0)).inserted }
    }

    func associateBy<K: Hashable>(_ key: (Element) -> K) -> [K: Element] { Dictionary(map { (key($0), $0) }) { _, last in last } }

    func groupBy<K: Hashable>(_ key: (Element) -> K) -> [K: [Element]] { Dictionary(grouping: self, by: key) }
}

extension Sequence where Element: Hashable {
    func distinct() -> [Element] { distinctBy { $0 } }
}

extension Array {
    /// Each element with the one after it.
    func zipWithNext() -> [(Element, Element)] { Array<(Element, Element)>(zip(self, dropFirst())) }

    /// In runs of a size, the last one shorter when it has to be.
    func chunked(_ size: Int) -> [[Element]] { stride(from: 0, to: count, by: size).map { Array(self[$0..<Swift.min($0 + size, count)]) } }

    func take(_ count: Int) -> [Element] { Array(prefix(Swift.max(0, count))) }

    func takeLast(_ count: Int) -> [Element] { Array(suffix(Swift.max(0, count))) }

    func drop(_ count: Int) -> [Element] { Array(dropFirst(Swift.max(0, count))) }
}

extension String {
    /// This text when something is left of it.
    var orNil: String? { isEmpty ? nil : self }
}

/// Two things that go together.
struct Pair<A, B> {
    let first: A
    let second: B

    init(_ first: A, _ second: B) {
        self.first = first
        self.second = second
    }
}

extension Pair: Equatable where A: Equatable, B: Equatable {}
extension Pair: Hashable where A: Hashable, B: Hashable {}

extension Double {
    /// The nearest whole number, a half going up, held within 32 bits; 0 for what is not a number.
    func roundToInt() -> Int {
        if isNaN { return 0 }
        if self >= Double(Int32.max) { return Int(Int32.max) }
        if self <= Double(Int32.min) { return Int(Int32.min) }
        let down = rounded(.down)
        return Int(self - down >= 0.5 ? down + 1 : down)
    }
}

extension Double {
    /// The whole part, as the Android app takes it: what is not a number is 0, what is too large is the largest there is.
    func toInt() -> Int { isNaN ? 0 : Int(Swift.max(Swift.min(self, 2_147_483_647), -2_147_483_648)) }

    /// The whole part, for what counts milliseconds.
    func toLong() -> Int { isNaN ? 0 : self >= 9.2e18 ? Int.max : self <= -9.2e18 ? Int.min : Int(self) }
}

/// A value with something of it changed: `place.copy { $0.name = "…" }`.
protocol Copying {}

extension Copying {
    func copy(_ change: (inout Self) -> Void) -> Self {
        var copy = self
        change(&copy)
        return copy
    }
}

/// What is written in the device's log.
enum Log {
    static func w(_ tag: String, _ message: String) { NSLog("%@", "\(tag): \(message)") }
}

/// What was given is not what it has to be.
struct IllegalArgument: Error, CustomStringConvertible {
    let description: String

    init(_ description: String) { self.description = description }
}

func require(_ holds: Bool, _ otherwise: @autoclosure () -> String) throws {
    if !holds { throw IllegalArgument(otherwise()) }
}
