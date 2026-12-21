#!/usr/bin/env swift
// Takes from the Android app what both have in common, so that it is never drawn or written twice: the colors of every
// theme, the icons, and the texts in both languages. Run it again after a change there:
//
//     swift scripts/generate.swift
import Foundation

let ios = URL(fileURLWithPath: #filePath).standardizedFileURL.deletingLastPathComponent().deletingLastPathComponent()
let root = ios.deletingLastPathComponent()
let android = root.appendingPathComponent("app/src/main")
let note = "Made by scripts/generate.swift from the Android app. Do not change it here."

func read(_ url: URL) -> String {
    guard let text = try? String(contentsOf: url, encoding: .utf8) else { fatalError("cannot read \(url.path)") }
    return text
}

func write(_ path: String, _ text: String) {
    let url = ios.appendingPathComponent(path)
    try! FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    try! text.write(to: url, atomically: true, encoding: .utf8)
    print("\(path)  \(text.utf8.count)")
}

func matches(_ pattern: String, in text: String) -> [[String]] {
    let regex = try! NSRegularExpression(pattern: pattern, options: [.dotMatchesLineSeparators])
    let whole = NSRange(text.startIndex..., in: text)
    return regex.matches(in: text, range: whole).map { m in
        (0..<m.numberOfRanges).map { i in Range(m.range(at: i), in: text).map { String(text[$0]) } ?? "" }
    }
}

// ----- colors: palette/palettes.json, which the Android build writes (./gradlew :palette:record) -----
do {
    let record = try! JSONSerialization.jsonObject(with: Data(contentsOf: root.appendingPathComponent("palette/palettes.json"))) as! [String: Any]
    func hex(_ value: Any?) -> String { "0x" + (value as! String).dropFirst() }
    func list(_ value: Any?) -> String { "[" + (value as! [String]).map { hex($0) }.joined(separator: ", ") + "]" }
    func fields(_ names: [String], of set: [String: Any]) -> String { names.map { "\($0): \(hex(set[$0]))" }.joined(separator: ", ") }

    func night(_ value: Any?) -> String {
        guard let set = value as? [String: String] else { return "nil" }
        let names = ["greenspace", "commercial", "education", "medical", "industrial", "buildings", "flat", "ambient", "sun", "fog", "haze", "space"]
        return "Night(" + names.map { "\($0): \"\(set[$0]!)\"" }.joined(separator: ", ") + ")"
    }

    func map(_ set: [String: Any], _ tabs: String) -> [String] {
        [
            "map: MapShades(",
            "    \(fields(["land", "water", "roads", "motorways", "trunks", "chosen", "chosenBuilding", "puck"], of: set)),",
            "    \(fields(["route", "routeEdge", "otherRoute", "otherEdge"], of: set)), reach: \(list(set["reach"])), \(fields(["reachEdge"], of: set)),",
            "    inside: \(list(set["inside"])), \(fields(["insideText", "label", "quiet", "halo", "gap", "closed", "network"], of: set)),",
            "    night: \(night(set["night"]))",
            ")",
        ].map { tabs + $0 }
    }

    func shades(_ name: String, _ set: [String: Any], id: String, dark: Bool, _ tabs: String) -> [String] {
        [
            "\(name): Shades(",
            "    palette: \"\(id)\", dark: \(dark),",
            "    \(fields(["card", "fill", "line", "text", "soft", "tint", "action", "onAction", "mark", "black"], of: set)),",
            "    \(fields(["go", "onGo", "onBlack", "other", "onOther", "open", "closed", "late", "deep", "absent"], of: set)),",
            "    stripes: \(list(set["stripes"])),",
        ].map { tabs + $0 } + map(set["map"] as! [String: Any], tabs + "    ") + [tabs + ")"]
    }

    let palettes = (record["palettes"] as! [[String: Any]]).flatMap { p -> [String] in
        let id = p["id"] as! String
        let tabs = "        "
        var day = shades("day", p["light"] as! [String: Any], id: id, dark: false, tabs + "    ")
        day[day.count - 1] += ","
        return [tabs + "Palette(", tabs + "    id: \"\(id)\", accent: \(hex(p["accent"])), signal: \(hex(p["signal"])), flag: \(list(p["flag"])), ring: \(p["ring"] is String ? hex(p["ring"]) : "nil"),"]
            + day + shades("night", p["dark"] as! [String: Any], id: id, dark: true, tabs + "    ") + [tabs + "),"]
    }
    write("BeyondMaps/Engine/Palette/Palettes.generated.swift", """
    // \(note)

    extension Palettes {
        /// The theme of an app that was told none.
        static let defaultId = "\(record["default"] as! String)"

        /// Every theme, with its colors worked out: palette/palettes.json.
        static let all: [Palette] = [
    \(palettes.joined(separator: "\n"))
        ]
    }

    """)
}

// ----- icons: ui/Icons.kt -----
do {
    let icons = read(android.appendingPathComponent("java/org/beyondmaps/ui/Icons.kt"))
    let all = matches(#"val (\w+) by icon\("\w+", "([^"]+)"(, true)?\)"#, in: icons)
    write("BeyondMaps/UI/Icons.generated.swift", """
    // \(note)
    // Phosphor icons (MIT, licenses/phosphor.txt), in a square of 256.

    extension Icons {
    \(all.map { "    static let \($0[1]) = Icon(\"\($0[2])\"\($0[3].isEmpty ? "" : ", mirror: true"))" }.joined(separator: "\n"))
    }

    """)
}

// ----- texts: res/values and res/values-fr -----
do {
    func unescape(_ text: String) -> String {
        var out = text.replacingOccurrences(of: "&lt;", with: "<").replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&quot;", with: "\"").replacingOccurrences(of: "&amp;", with: "&")
        for m in matches(#"\\u([0-9a-fA-F]{4})"#, in: out) { out = out.replacingOccurrences(of: m[0], with: String(UnicodeScalar(UInt32(m[1], radix: 16)!)!)) }
        out = out.replacingOccurrences(of: "\\n", with: "\n")
        for c in ["'", "\"", "@", "?", "\\"] { out = out.replacingOccurrences(of: "\\" + c, with: c) }
        return out
    }
    // As a .strings file writes it. What stands for a value (%1$s, %d) stays as Android writes it: the app fills it in itself.
    func quoted(_ text: String) -> String {
        "\"" + text.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"").replacingOccurrences(of: "\n", with: "\\n") + "\""
    }
    // What only the iPhone's own screens call otherwise, written in texts/ as Android writes its texts: each one takes
    // the place of the Android app's of the same name.
    func own(_ folder: String) -> [String: String] {
        guard let xml = try? String(contentsOf: ios.appendingPathComponent("texts/\(folder)/strings.xml"), encoding: .utf8) else { return [:] }
        return Dictionary(matches(#"<string name="(\w+)"[^>]*>(.*?)</string>"#, in: xml).map { ($0[1], unescape($0[2])) }, uniquingKeysWith: { $1 })
    }
    func parse(_ folder: String) -> (texts: [(String, String)], plurals: [(String, [(String, String)])]) {
        let xml = read(android.appendingPathComponent("res/\(folder)/strings.xml"))
        let mine = own(folder)
        let texts = matches(#"<string name="(\w+)"[^>]*>(.*?)</string>"#, in: xml).map { ($0[1], mine[$0[1]] ?? unescape($0[2])) }
        let unknown = Set(mine.keys).subtracting(texts.map(\.0))
        if !unknown.isEmpty { fatalError("texts/\(folder) names texts the Android app does not have: \(unknown.sorted().joined(separator: ", "))") }
        let plurals = matches(#"<plurals name="(\w+)">(.*?)</plurals>"#, in: xml).map { p in
            (p[1], matches(#"<item quantity="(\w+)">(.*?)</item>"#, in: p[2]).map { ($0[1], unescape($0[2])) })
        }
        return (texts, plurals)
    }
    let en = parse("values")
    let fr = parse("values-fr")
    let french = Set(fr.texts.map(\.0))
    let missing = en.texts.filter { !french.contains($0.0) }
    print("texts only in English:", missing.isEmpty ? "none" : missing.map(\.0).joined(separator: ", "))

    func strings(_ set: (texts: [(String, String)], plurals: [(String, [(String, String)])]), also: [(String, String)] = []) -> String {
        let lines = (also + set.texts).map { "\(quoted($0.0)) = \(quoted($0.1));" }
        // A text that changes with a number has one line for each form: its name, a hash, and the form.
        let forms = set.plurals.flatMap { p in p.1.map { "\(quoted("\(p.0)#\($0.0)")) = \(quoted($0.1));" } }
        return "/* \(note) */\n\n" + (lines + [""] + forms).joined(separator: "\n") + "\n"
    }
    write("BeyondMaps/Resources/en.lproj/Localizable.strings", strings(en))
    write("BeyondMaps/Resources/fr.lproj/Localizable.strings", strings(fr, also: missing))

    // The names Swift keeps for itself are written between backticks.
    let kept: Set<String> = ["as", "break", "case", "catch", "class", "continue", "default", "defer", "do", "else", "enum", "extension", "false", "for", "func", "guard", "if", "import", "in", "init", "inout", "internal", "is", "let", "nil", "operator", "private", "protocol", "public", "repeat", "return", "self", "static", "struct", "subscript", "super", "switch", "throw", "throws", "true", "try", "typealias", "var", "where", "while"]
    func cases(_ names: [String]) -> String {
        var lines = [String]()
        var line = "    case"
        for (i, name) in names.enumerated() {
            let word = " " + (kept.contains(name) ? "`\(name)`" : name) + (i == names.count - 1 ? "" : ",")
            if line.count + word.count > 120 {
                lines.append(line)
                line = "       "
            }
            line += word
        }
        return (lines + [line]).joined(separator: "\n")
    }
    write("BeyondMaps/App/Texts.generated.swift", """
    // \(note)

    /// The texts of the app, by the names the Android app gives them (res/values/strings.xml).
    enum Texts: String {
    \(cases(en.texts.map(\.0)))
    }

    /// Those that change with a number.
    enum Plurals: String {
    \(cases(en.plurals.map(\.0)))
    }

    """)
}
