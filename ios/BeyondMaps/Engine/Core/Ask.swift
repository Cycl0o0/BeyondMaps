import Foundation

/// How a place is named in what the assistant asks of the app, before it is found.
enum Reference: Hashable {
    /// Where the person is.
    case Here

    /// What the map shows.
    case Shown
    case Home
    case Work
    case At(LatLon)

    /// The `index`th place of the last search, from 1.
    case Result(Int)
    case Named(String)

    /// The words for each, in English and French, as the assistant writes them: it translates "here" as often as not.
    static func of(_ text: String?) -> Reference {
        let t = text?.trimmed ?? ""
        if t.isEmpty { return .Here }
        let f = t.folded()
        if HERE.contains(f) { return .Here }
        if MAP.contains(f) { return .Shown }
        if HOME.contains(f) { return .Home }
        if WORK.contains(f) { return .Work }
        if let at = LatLon.parse(t) { return .At(at) }
        if let found = Pattern("^(?:#|n°|no\\.?|result|résultat|resultat|lieu|place)\\s*(\\d{1,2})$", ignoreCase: true).find(t), let index = Int(found.groupValues[1]) { return .Result(index) }
        return .Named(t)
    }

    private static let HERE: Set<String> = ["here", "ici", "me", "moi", "my position", "ma position", "current position", "position actuelle", "my location", "current location", "where i am", "ou je suis", "near me", "pres de moi", "autour de moi"]
    private static let MAP: Set<String> = ["map", "carte", "the map", "la carte", "on the map", "sur la carte", "shown", "what the map shows"]
    private static let HOME: Set<String> = ["home", "maison", "chez moi", "my home", "ma maison", "domicile", "at home", "a la maison"]
    private static let WORK: Set<String> = ["work", "travail", "boulot", "bureau", "office", "my work", "mon travail", "mon boulot", "au travail", "au boulot"]
}

/// What is typed in the search reads as a question for the assistant rather than as a name.
enum Questions {
    static func like(_ text: String) -> Bool {
        let t = text.trimmed
        if t.hasSuffix("?") { return true }
        let words = t.folded().components(separatedBy: " ").filter { !$0.isEmpty }
        return words.count >= 5 || words.count >= 2 && START.contains(words[0])
    }

    private static let START: Set<String> = [
        "comment", "ou", "quel", "quelle", "quels", "quelles", "quand", "combien", "pourquoi", "est", "trouve", "trouvemoi", "montre", "montremoi", "emmene", "je", "j", "dis", "raconte",
        "how", "where", "what", "which", "when", "why", "is", "are", "can", "could", "find", "show", "take", "should", "tell",
    ]
}

/// What the assistant writes, read as text with a little markdown: bold, lists and headings; the rest stays as it is.
enum Prose {
    struct Part: Hashable {
        var text: String
        var bold: Bool
    }

    /// A line, with its list mark: `•`, `2.`, or none. A heading is a line in bold.
    struct Line: Hashable {
        var parts: [Part]
        var mark: String?
    }

    static func read(_ text: String) -> [Line] {
        text.trimmed.lines.map { raw in
            let bullet = Pattern("^\\s*[-*•]\\s+(.*)$").find(raw)
            let number = Pattern("^\\s*(\\d{1,2})[.)]\\s+(.*)$").find(raw)
            let heading = Pattern("^\\s*#{1,6}\\s+(.*)$").find(raw)
            if let bullet { return Line(parts: parts(bullet.groupValues[1]), mark: "•") }
            if let number { return Line(parts: parts(number.groupValues[2]), mark: "\(number.groupValues[1]).") }
            if let heading { return Line(parts: [Part(text: plain(heading.groupValues[1]), bold: true)], mark: nil) }
            return Line(parts: parts(raw), mark: nil)
        }
    }

    /// Pieces in bold between `**`, the others as they are, without the marks of italics and code.
    private static func parts(_ s: String) -> [Part] {
        s.components(separatedBy: "**").enumerated().compactMap { i, piece in
            let text = plain(piece)
            return text.isEmpty ? nil : Part(text: text, bold: i % 2 == 1)
        }
    }

    private static func plain(_ s: String) -> String {
        Pattern("(?<![\\w*])[*_]([^*_\\n]+)[*_](?![\\w*])").replace(s.replacingOccurrences(of: "`", with: ""), "$1")
    }
}
