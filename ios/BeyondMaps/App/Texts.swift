import Foundation

/// The language the app speaks: English, or French where the person's phone asks for it.
func language() -> String { Bundle.main.preferredLocalizations.first == "fr" ? "fr" : "en" }

/// A text of the app in the person's language, with what stands for a value in it (`%1$s`, `%d`) filled in.
func string(_ key: Texts, _ values: Any...) -> String { fill(written(key.rawValue), values) }

/// One that changes with a number, in the form the language has for it.
func plural(_ key: Plurals, _ count: Int, _ values: Any...) -> String {
    // French counts none and one alike, and has a form of its own for whole millions.
    let form = language() == "fr" ? (count == 0 || count == 1 ? "one" : count % 1_000_000 == 0 ? "many" : "other") : count == 1 ? "one" : "other"
    let name = "\(key.rawValue)#\(form)"
    let text = written(name)
    return fill(text == name ? written("\(key.rawValue)#other") : text, values)
}

private func written(_ name: String) -> String { Bundle.main.localizedString(forKey: name, value: nil, table: nil) }

/// Android's way of writing where a value goes: `%1$s` and `%2$d` by their place, `%s` and `%d` in turn, `%%` for the sign.
func fill(_ text: String, _ values: [Any]) -> String {
    guard text.contains("%") else { return text }
    var out = ""
    var turn = 0
    var rest = Substring(text)
    while let sign = rest.firstIndex(of: "%") {
        out += rest[..<sign]
        rest = rest[rest.index(after: sign)...]
        guard let next = rest.first else { return out + "%" }
        if next == "%" {
            out += "%"
            rest = rest.dropFirst()
        } else if next == "s" || next == "d" {
            if turn < values.count { out += "\(values[turn])" }
            turn += 1
            rest = rest.dropFirst()
        } else if let place = next.wholeNumberValue, rest.dropFirst().first == "$", let kind = rest.dropFirst(2).first, kind == "s" || kind == "d" {
            if place >= 1 && place <= values.count { out += "\(values[place - 1])" }
            rest = rest.dropFirst(3)
        } else {
            out += "%"
        }
    }
    return out + rest
}
