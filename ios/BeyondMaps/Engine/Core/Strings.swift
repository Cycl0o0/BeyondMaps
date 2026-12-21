import Foundation

extension String {
    /// What comes before the first of a mark; all of it when the mark is not there.
    func before(_ mark: String) -> String { range(of: mark).map { String(self[..<$0.lowerBound]) } ?? self }

    /// What comes after the first of a mark; all of it, or what is given, when the mark is not there.
    func after(_ mark: String, or missing: String? = nil) -> String { range(of: mark).map { String(self[$0.upperBound...]) } ?? missing ?? self }

    func beforeLast(_ mark: String) -> String { range(of: mark, options: .backwards).map { String(self[..<$0.lowerBound]) } ?? self }

    func afterLast(_ mark: String, or missing: String? = nil) -> String { range(of: mark, options: .backwards).map { String(self[$0.upperBound...]) } ?? missing ?? self }

    func dropping(prefix: String) -> String { hasPrefix(prefix) ? String(dropFirst(prefix.count)) : self }

    func dropping(suffix: String) -> String { hasSuffix(suffix) ? String(dropLast(suffix.count)) : self }

    /// Without the spaces and the line ends around it.
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }

    /// Nothing but spaces, or nothing at all.
    var isBlank: Bool { trimmed.isEmpty }

    /// Its lines, whichever way they end.
    var lines: [String] { replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n").components(separatedBy: "\n") }

    /// Its first letter as a capital, the rest as it is.
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }

    func take(_ count: Int) -> String { String(prefix(Swift.max(0, count))) }
}

extension URL {
    private var parts: URLComponents? { URLComponents(url: self, resolvingAgainstBaseURL: false) }

    /// The path as it travels, `%20` and all.
    var encodedPath: String { parts?.percentEncodedPath ?? path }

    /// What follows the question mark, as it travels; nil without one.
    var encodedQuery: String? { parts?.percentEncodedQuery }

    /// The names and values after the question mark, as they read.
    var queryItems: [(String, String?)] { (parts?.queryItems ?? []).map { ($0.name, $0.value) } }

    /// The value of the first parameter of a name.
    func queryParameter(_ name: String) -> String? { queryItems.first { $0.0 == name }?.1 }

    /// The port it is asked on, said or not.
    var effectivePort: Int { port ?? (scheme == "http" ? 80 : 443) }
}
