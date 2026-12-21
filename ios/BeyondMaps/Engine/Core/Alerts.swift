import Foundation

/// A message of a network about a line or a stop: works, a strike, a stop that is moved.
struct Alert: Hashable {
    var title: String
    var text: String

    /// What it does and why, in the words of GTFS: `NO_SERVICE`, `STRIKE`… Most networks leave them vague.
    var effect: String? = nil
    var cause: String? = nil

    /// When it changes something; empty: for as long as it is said. A missing end is open.
    var periods: [Period] = []
    var url: String? = nil

    struct Period: Hashable {
        let from: Instant?
        let to: Instant?
    }
}

/// How a message bears on a ride.
enum Concern: Int, Comparable, Hashable {
    /// It changes the ride.
    case Here

    /// It will, at another time.
    case Later

    /// It is about another part of the line, or only good to know.
    case Aside

    static func < (a: Concern, b: Concern) -> Bool { a.rawValue < b.rawValue }
}

/// A message, and what it is to the person.
struct Told: Hashable {
    let alert: Alert
    let concern: Concern
}

/// Sorts the messages of the networks. One line has ten of them on an ordinary evening, about markets, lifts and stops at
/// its other end: what changes the ride has to be told from the rest. Their codes do not say it, their words do.
enum Alerts {
    /// A ride, as far as a message can be about it.
    struct Ride {
        let headsign: String?
        let from: Instant
        let to: Instant

        /// Names too short or too common would be found everywhere.
        let names: [String]

        init(_ stops: [String], _ headsign: String?, _ from: Instant, _ to: Instant) {
            self.headsign = headsign
            self.from = from
            self.to = to
            names = stops.map { $0.folded() }.filter { $0.count >= 4 && !COMMON.contains($0) }.distinct()
        }
    }

    /// What `alerts` are to a ride, those that change it first. Said twice, they are kept once; over, they are left out.
    static func sort(_ alerts: [Alert], _ ride: Ride, _ zone: ZoneId = .systemDefault()) -> [Told] {
        func first(_ told: Told) -> Int { -(told.alert.periods.compactMap { $0.from }.min()?.epochSecond ?? 0) }
        return alerts.distinctBy { Pair($0.title, $0.text) }.compactMap { a in concern(a, ride, zone).map { Told(alert: a, concern: $0) } }
            .sortedWith { a, b in a.concern != b.concern ? a.concern < b.concern : first(a) < first(b) }
    }

    /// Nil when it is over.
    static func concern(_ a: Alert, _ ride: Ride, _ zone: ZoneId = .systemDefault()) -> Concern? {
        if !a.periods.isEmpty && !a.periods.contains(where: { ($0.from == nil || $0.from! < ride.to) && ($0.to == nil || $0.to! > ride.from) }) {
            return a.periods.contains { $0.from != nil && $0.from! >= ride.to } ? .Later : nil
        }
        let day = ride.from.atZone(zone).toLocalDate()
        // Networks give a message its period from the day they write it: the day it is about is in its words.
        let title = a.title.folded()
        var begins = starts(a.title, day, inTitle: true)
        if begins.isEmpty { begins = starts(a.text, day, inTitle: false) }
        if !begins.isEmpty && begins.allSatisfy({ $0 > day }) { return .Later }
        let days = weekdays(a, title)
        if !days.isEmpty && !days.contains(day.dayOfWeek) { return .Aside }

        // Vehicles run all the same.
        if LIFTS.containsMatchIn(title) { return .Aside }
        guard let said = said(a.text, ride.headsign) else { return STRIKE.containsMatchIn(title) ? .Here : .Aside }
        let all = " \(title) \(said.folded()) "
        let general = GENERAL.containsMatchIn(all)
        let named = ride.names.contains { all.contains(" \($0) ") }
        // A strike is felt all along the line, unless it is said between which stops.
        if STRIKE.containsMatchIn(all) { return named || !BETWEEN.containsMatchIn(all) ? .Here : .Aside }
        if named && (general || LOCAL.containsMatchIn(all)) { return .Here }
        if PLACED.containsMatchIn(all) { return .Aside }
        if general || a.effect == "NO_SERVICE" || a.effect == "SIGNIFICANT_DELAYS" { return .Here }
        return .Aside
    }

    /// What is said of the way one goes: `Direction Gare :` holds for the lines after it, `en direction de Gare` for its sentence. Nil when all of it is about the other way.
    private static func said(_ text: String, _ headsign: String?) -> String? {
        guard let headsign else { return DIRECTION.replace(text, " ") }
        var ours = true
        // Whether ways are named at all, and ours among them.
        var told = false
        var found = false
        var out = ""
        for line in text.lines {
            if let head = HEAD.matchEntire(line) {
                told = true
                ours = same(head.groupValues[1], headsign)
                found = found || ours
                continue
            }
            for sentence in SENTENCE.split(line) {
                let ways = DIRECTION.findAll(sentence).map { $0.groupValues[1] }
                let mine = ways.contains { same($0, headsign) }
                told = told || !ways.isEmpty
                found = found || mine
                if ways.isEmpty && ours || mine { out += DIRECTION.replace(sentence, " ") + ". " }
            }
        }
        return told && !found ? nil : out
    }

    private static func same(_ a: String, _ b: String) -> Bool {
        func words(_ t: String) -> Set<String> { Set(t.folded().components(separatedBy: " ").filter { $0.count > 2 && !PLAIN.contains($0) }) }
        let x = words(a)
        let y = words(b)
        return x.isEmpty || y.isEmpty ? a.folded() == b.folded() : !x.isDisjoint(with: y)
    }

    /// The days a text says something begins on: `du lundi 21 décembre`, `le 19/12`. Its end alone is not one of them.
    private static func starts(_ text: String, _ near: LocalDate, inTitle: Bool) -> [LocalDate] {
        var found = [LocalDate]()
        for m in DATE.findAll(text.lowercased()) {
            let (before, d1, m1, d2, m2) = (m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4], m.groupValues[5])
            let ends = !before.isBlank && ENDS.containsMatchIn(before)
            let begins = !before.isBlank && BEGINS.containsMatchIn(before)
            if ends || !begins && !inTitle { continue }
            guard let month = Int(m1) ?? MONTHS.firstIndex(where: m2.folded().hasPrefix).map({ $0 % 12 + 1 }), let number = Int(d1.isEmpty ? d2 : d1) else { continue }
            // Without its year, the day is the nearest one of that name.
            if let nearest = (near.year - 1...near.year + 1).compactMap({ LocalDate.ofOrNil($0, month, number) }).minBy({ abs($0.toEpochDay() - near.toEpochDay()) }) { found.append(nearest) }
        }
        return found
    }

    /// `Tous les samedis`, `Samedi matin : marché`: the days of the week it comes back on.
    private static func weekdays(_ a: Alert, _ title: String) -> Set<DayOfWeek> {
        var often = OFTEN.findAll("\(title) \(a.text.folded())").map(\.value)
        if often.isEmpty { often = ONCE.findAll(title).map { $0.groupValues[1] } }
        return Set(often.compactMap { w in DAYS.firstIndex(where: w.hasPrefix).map { DayOfWeek.of($0 % 7 + 1) } })
    }

    // ----- Reading -----

    /// The words of a message written as a web page, as plain lines.
    static func plain(_ html: String) -> String {
        if !html.contains("<") && !html.contains("&") { return lines(html) }
        // Arrows between two towns are not tags.
        var t = BREAK.replace(html, "\n")
        t = ITEM.replace(t, "\n• ")
        t = TAG.replace(t, "")
        return lines(ENTITY.replace(t) { m in entity(m.groupValues[1]) ?? m.value })
    }

    private static func lines(_ text: String) -> String {
        text.replacingOccurrences(of: "<->", with: "↔").replacingOccurrences(of: "<>", with: "↔").lines
            .map { SPACES.replace($0, " ").trimmed }.filter { !$0.isEmpty && $0 != "•" }.joined(separator: "\n")
    }

    private static func entity(_ name: String) -> String? {
        let code: UInt32? =
            if name.hasPrefix("#x") || name.hasPrefix("#X") {
                UInt32(name.dropFirst(2), radix: 16)
            } else if name.hasPrefix("#") {
                UInt32(name.dropFirst())
            } else {
                ENTITIES[name]?.unicodeScalars.first?.value
            }
        guard let code, code >= 32, let scalar = Unicode.Scalar(code) else { return nil }
        return String(Character(scalar))
    }

    /// A title without the pictures some networks put in it, nor the spaces around them.
    static func title(_ raw: String) -> String {
        SPACES.replace(PICTURES.replace(plain(raw).replacingOccurrences(of: "\n", with: " "), ""), " ").trimmed
    }

    private static let BREAK = Pattern("(?i)<(br|/p|/h\\d|/div|/tr|/ul|/table)\\b[^>]*>")
    private static let ITEM = Pattern("(?i)<li\\b[^>]*>")
    private static let TAG = Pattern("</?[A-Za-z!][^>]*>")
    private static let ENTITY = Pattern("&(#?[A-Za-z0-9]+);")
    private static let SPACES = Pattern("[\\s\\u00A0\\u202F]+")
    private static let PICTURES = Pattern("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}]")
    private static let ENTITIES: [String: String] = [
        "nbsp": " ", "amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "rsquo": "’", "lsquo": "‘", "ldquo": "“", "rdquo": "”", "laquo": "«", "raquo": "»",
        "hellip": "…", "ndash": "–", "mdash": "—", "bull": "•", "middot": "·", "rarr": "→", "larr": "←", "euro": "€", "deg": "°",
        "agrave": "à", "acirc": "â", "ccedil": "ç", "egrave": "è", "eacute": "é", "ecirc": "ê", "euml": "ë", "icirc": "î", "iuml": "ï", "ocirc": "ô", "ugrave": "ù", "ucirc": "û", "uuml": "ü", "ouml": "ö", "auml": "ä", "szlig": "ß", "oelig": "œ",
        "Agrave": "À", "Ccedil": "Ç", "Egrave": "È", "Eacute": "É", "Ecirc": "Ê", "Icirc": "Î", "Ocirc": "Ô", "OElig": "Œ",
    ]

    private static let HEAD = Pattern("(?i)^\\W*(?:en )?directions?(?: de| du| des| d[’'])? *(.+?) *:\\s*$")
    private static let DIRECTION = Pattern("(?i)\\b(?:en )?directions? (?:de |du |des |d[’'])?([^.,;:\\n]+)")
    private static let SENTENCE = Pattern("(?<=[.;])\\s+")
    private static let DATE = Pattern("(.{0,24}?)(?:\\b(\\d{1,2})/(\\d{1,2})(?:/\\d{2,4})?\\b|\\b(\\d{1,2})(?:er)? (janvier|février|fevrier|mars|avril|mai|juin|juillet|août|aout|septembre|octobre|novembre|décembre|decembre|january|february|march|april|may|june|july|august|september|october|november|december)\\b)")
    private static let MONTHS = ["janv", "fevr", "mars", "avr", "mai", "juin", "juil", "aout", "sept", "oct", "nov", "dec", "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]
    private static let ENDS = Pattern("(\\bau|\\baux|jusqu[’']au|\\buntil|\\bto|[-–>])\\s*(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)?\\s*$")
    private static let BEGINS = Pattern("(\\bdu|\\ble|\\bles|dès le|à partir du|à compter du|\\bfrom|\\bon)\\s+(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)?\\s*$")
    private static let DAYS = ["lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
    private static let OFTEN = Pattern("\\b(lundis|mardis|mercredis|jeudis|vendredis|samedis|dimanches|mondays|tuesdays|wednesdays|thursdays|fridays|saturdays|sundays)\\b")
    private static let ONCE = Pattern("\\b(lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche) (?:matin|midi|soir|apres)\\b")

    // Looked for in folded text: no capitals, no accents, no signs.
    private static let STRIKE = Pattern("\\b(greve|greves|mouvement social|mouvements sociaux|strike|strikes)\\b")
    private static let LIFTS = Pattern("\\b(ascenseurs?|escalators?|escaliers?|elevators?|lifts?|bornes?|distributeurs?|agences?)\\b")
    private static let GENERAL = Pattern("\\b(perturb\\w*|interr?omp\\w*|interrupt\\w*|ne circul\\w+|circulera uniquement|circulent uniquement|retards?|non assures?|non assurees?|suppr\\w+|suspend\\w*|reduite?s?|alleg\\w+|ralenti\\w*|coupee?s?|disrupt\\w*|delay\\w*|reduced|cancell?ed|not running|no service)\\b")
    private static let LOCAL = Pattern("\\b(desservie?s?|reportee?s?|report|devie\\w*|deviation\\w*|deplacee?s?|deplacement d arret|fermee?s?|fermeture|terminus|travaux|marques?|served|moved|diver\\w+|closed|relocated|works)\\b")
    private static let BETWEEN = Pattern("\\b(entre .{2,60} et|between .{2,60} and)\\b")
    private static let PLACED = Pattern("\\b(entre .{2,60} et|arrets?|stations?|gares?|terminus|rue|avenue|boulevard|quai|place|between .{2,60} and|stops?|street)\\b")
    private static let COMMON: Set<String> = ["gare", "mairie", "centre", "eglise", "ecole", "stade", "poste", "place", "hopital", "marche", "parc", "pont", "port", "station", "terminus", "college", "lycee", "cimetiere"]
    private static let PLAIN: Set<String> = ["gare", "porte", "place", "mairie", "centre", "saint", "rue", "les", "des", "hopital", "pole", "ville", "parc", "pont", "port", "aeroport", "stade", "nord", "sud", "est", "ouest"]
}
