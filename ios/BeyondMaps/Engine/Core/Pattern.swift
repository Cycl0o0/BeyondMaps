import Foundation

/// A regular expression, and what the engine asks of one.
struct Pattern {
    struct Match {
        /// What was found.
        let value: String

        /// What was found and each of its groups; a group that took nothing is empty.
        let groupValues: [String]
        let range: Range<String.Index>
    }

    private let regex: NSRegularExpression

    /// The same, held to the whole text: the first way it is found is not always one that takes all of it (`a|ab`).
    private let entire: NSRegularExpression

    init(_ pattern: String, ignoreCase: Bool = false) {
        let options: NSRegularExpression.Options = ignoreCase ? [.caseInsensitive] : []
        regex = try! NSRegularExpression(pattern: pattern, options: options)
        entire = try! NSRegularExpression(pattern: "(?:\(pattern))\\z", options: options)
    }

    private func match(_ result: NSTextCheckingResult, in text: String) -> Match {
        let groups = (0..<result.numberOfRanges).map { i in Range(result.range(at: i), in: text).map { String(text[$0]) } ?? "" }
        return Match(value: groups[0], groupValues: groups, range: Range(result.range, in: text)!)
    }

    /// The first place it is found.
    func find(_ text: String) -> Match? {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)).map { match($0, in: text) }
    }

    func findAll(_ text: String) -> [Match] {
        regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).map { match($0, in: text) }
    }

    /// Found when the whole text is one.
    func matchEntire(_ text: String) -> Match? {
        let whole = NSRange(text.startIndex..., in: text)
        return entire.firstMatch(in: text, options: [.anchored], range: whole).flatMap { $0.range == whole ? match($0, in: text) : nil }
    }

    func matches(_ text: String) -> Bool { matchEntire(text) != nil }

    func containsMatchIn(_ text: String) -> Bool { find(text) != nil }

    /// With `$1` for what a group took.
    func replace(_ text: String, _ with: String) -> String {
        regex.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: with)
    }

    func replace(_ text: String, _ transform: (Match) -> String) -> String {
        var out = ""
        var at = text.startIndex
        for found in findAll(text) {
            out += text[at..<found.range.lowerBound]
            out += transform(found)
            at = found.range.upperBound
        }
        return out + text[at...]
    }

    func split(_ text: String) -> [String] {
        var out = [String]()
        var at = text.startIndex
        for found in findAll(text) {
            out.append(String(text[at..<found.range.lowerBound]))
            at = found.range.upperBound
        }
        return out + [String(text[at...])]
    }
}
