import Foundation

/// What the services say about one thing.
struct Verdict<T: Hashable>: Hashable {
    /// The answer kept: the one most services give.
    var value: T
    var agree: Set<Service>

    /// Other answers, by who gives them.
    var differ: [Service: T]

    /// Asked, and without an answer.
    func silent(_ asked: Set<Service>) -> Set<Service> { asked.subtracting(agree).subtracting(differ.keys) }

    /// The answer most services share. Two answers are the same when `key` gives the same for both;
    /// between equal camps, the one holding the first service in the order of `Service` wins.
    static func vote<K: Hashable>(_ answers: [Service: T], _ key: (T) -> K) -> Verdict<T>? {
        if answers.isEmpty { return nil }
        // The camps in the order of the first service in each.
        var camps = [(key: K, members: [(key: Service, value: T)])]()
        for entry in answers.sortedBy({ $0.key.ordinal }) {
            let k = key(entry.value)
            if let i = camps.firstIndex(where: { $0.key == k }) { camps[i].members.append(entry) } else { camps.append((k, [entry])) }
        }
        guard let winner = camps.maxBy({ $0.members.count })?.members else { return nil }
        return Verdict(
            value: winner[0].value,
            agree: Set(winner.map(\.key)),
            differ: answers.filter { s in !winner.contains { $0.key == s.key } }
        )
    }
}

/// Recognising one place in the answers of several services, and weighing what they say about it.
enum Agreement {
    /// Words that say little about which place it is.
    private static let COMMON: Set<String> = ["le", "la", "les", "l", "de", "du", "des", "d", "the", "a", "au", "aux", "et", "and", "of", "en", "sur", "chez"]

    /// Numbers one name writes out and another in figures: « Les deux frères », « Les 2 Frères ».
    private static let NUMBERS = [
        "deux": "2", "trois": "3", "quatre": "4", "cinq": "5", "six": "6", "sept": "7", "huit": "8", "neuf": "9", "dix": "10",
        "two": "2", "three": "3", "four": "4", "five": "5", "seven": "7", "eight": "8", "nine": "9", "ten": "10",
    ]

    private static func words(_ name: String) -> [String] {
        name.folded().components(separatedBy: " ").filter { !$0.isEmpty && !COMMON.contains($0) }.map { NUMBERS[$0] ?? $0 }.distinct()
    }

    /// How much two names share, 0 to 1; 1 when every word of the shorter is in the other. A word may be two or three of the
    /// other's written together: « Tacos comète » and « Tac'Oz Comète Vieux-Port », « Lunepizza » and « Lune Pizza ».
    static func similarity(_ a: String, _ b: String) -> Double {
        let x = words(a)
        let y = words(b)
        if x.isEmpty || y.isEmpty { return a.folded() == b.folded() ? 1.0 : 0.0 }
        let (few, many) = x.count <= y.count ? (x, y) : (y, x)
        let runs = many + joined(many)
        var shared = 0
        var i = 0
        while i < few.count {
            if runs.contains(where: { alike(few[i], $0) }) {
                shared += 1
                i += 1
                continue
            }
            let n = (2...3).first { n in
                guard i + n <= few.count else { return false }
                let w = few[i..<i + n].joined()
                return many.contains { alike(w, $0) }
            }
            if let n { shared += n }
            i += n ?? 1
        }
        return Double(shared) / Double(few.count)
    }

    /// Two and three words in a row, written together.
    private static func joined(_ words: [String]) -> [String] {
        (2...3).flatMap { n in stride(from: 0, through: words.count - n, by: 1).map { i in words[i..<i + n].joined() } }
    }

    private static func alike(_ a: String, _ b: String) -> Bool { a == b || (a.count > 4 && b.count > 4 && close(a, b)) }

    /// One letter apart (a plural, a typing slip).
    private static func close(_ a: String, _ b: String) -> Bool {
        if abs(a.count - b.count) > 1 { return false }
        let (short, long) = a.count <= b.count ? (Array(a), Array(b)) : (Array(b), Array(a))
        var i = 0
        while i < short.count && short[i] == long[i] { i += 1 }
        return short.count == long.count ? short[min(i + 1, short.count)...] == long[min(i + 1, long.count)...] : short[i...] == long[(i + 1)...]
    }

    static func digits(_ phone: String?) -> String? {
        guard let phone else { return nil }
        let last = String(phone.filter(\.isNumber).suffix(9))
        return last.count >= 8 ? last : nil
    }

    static func host(_ url: String?) -> String? {
        guard let url else { return nil }
        let host = url.lowercased().after("://").before("/").before("?").dropping(prefix: "www.")
        return host.contains(".") ? host : nil
    }

    /// Whether two kinds can name the same place.
    private static func compatible(_ a: Kind, _ b: Kind) -> Bool {
        if a == b { return true }
        let loose: Set<Kind> = [.Place, .Services, .Shop]
        if loose.contains(a) || loose.contains(b) { return !(a.isAddress || b.isAddress) && ![a, b].contains(.Parking) }
        let families: [Set<Kind>] = [
            [.Food, .Cafe, .Bar, .Bakery],
            [.Grocery, .Bakery],
            [.Pharmacy, .Health],
            [.Rail, .Tram, .Metro, .Bus],
            [.Culture, .Cinema, .Park, .Worship],
        ]
        return families.contains { $0.contains(a) && $0.contains(b) }
    }

    static func same(_ a: Place, _ b: Place) -> Bool {
        if a.kind.isAddress || b.kind.isAddress {
            if !a.kind.isAddress || !b.kind.isAddress { return false }
            let apart = Geodesy.quick(a.position, b.position)
            if a.kind == .Address && b.kind == .Address {
                let number = { (p: Place) in p.address.number?.folded() }
                return apart < 400 && number(a) == number(b) && similarity(a.address.street ?? a.name, b.address.street ?? b.name) >= 0.99
            }
            return a.kind == b.kind && apart < 5_000 && a.name.folded() == b.name.folded()
        }
        if !compatible(a.kind, b.kind) { return false }
        let apart = Geodesy.quick(a.position, b.position)
        let large = [Kind.Rail, .Airport, .Park, .Health, .School].contains(a.kind)
        if apart > (large ? 500 : 180) { return false }
        let phone = digits(a.phone)
        if let phone, phone == digits(b.phone) { return true }
        let likeness = similarity(a.name, b.name)
        return likeness >= 0.99 || (likeness >= 0.6 && apart < 70)
    }

    /// The results of several services as one list: the same place once, with everyone who knows it. The order is that of
    /// the first service to give each place, with those known to more services moved up; `lead` goes first between equals.
    static func merge(_ results: [Service: [Place]], _ lead: Service = .Mapbox) -> [Found] {
        final class Group {
            let rank: Double
            var members: [Service: Place]

            init(_ rank: Double, _ members: [Service: Place]) {
                self.rank = rank
                self.members = members
            }
        }

        var groups = [Group]()
        for service in Service.allCases {
            for (index, place) in (results[service] ?? []).enumerated() {
                let home = groups.filter { $0.members[service] == nil }
                    .filter { g in g.members.values.contains { same($0, place) } }
                    .minBy { g in g.members.values.map { Geodesy.quick($0.position, place.position) }.min()! }
                // A service may list one place twice: the second is dropped.
                let twice = groups.contains { g in g.members[service].map { same($0, place) && Geodesy.quick($0.position, place.position) < 60 } == true }
                if let home {
                    home.members[service] = place
                } else if !twice {
                    groups.append(Group(Double(index) + (service == lead ? 0.0 : 0.5), [service: place]))
                }
            }
        }
        return groups.sortedBy { $0.rank - 3.0 * Double($0.members.count - 1) }.map { Found(best: best($0.members), by: $0.members) }
    }

    /// Each detail from the services that give it: the majority where they can be compared, else the first.
    static func best(_ by: [Service: Place]) -> Place {
        let places = Service.allCases.compactMap { by[$0] }
        let lead = places[0]
        func first<T>(_ get: (Place) -> T?) -> T? { places.compactMap(get).first }
        let verdicts = Facts(by)
        return lead.copy {
            $0.kind = places.map(\.kind).first { $0 != .Place } ?? lead.kind
            $0.position = position(places.map(\.position))
            $0.address = lead.address.line != nil ? lead.address : first { p in p.address.line != nil ? p.address : nil } ?? lead.address
            $0.fullAddress = first { $0.fullAddress }
            $0.category = first { $0.category }
            $0.brand = first { $0.brand }
            $0.phone = verdicts.phone?.value
            $0.website = verdicts.website?.value
            $0.email = first { $0.email }
            $0.rating = first { $0.rating }
            $0.reviews = first { $0.reviews }
            $0.price = first { $0.price }
            $0.hours = verdicts.hours?.value
            $0.photos = first { p in p.photos.isEmpty ? nil : p.photos } ?? []
            $0.extras = places.flatMap(\.extras).distinctBy { $0.first }
            $0.entrance = first { $0.entrance }
        }
    }

    /// The position nearest to all the others: one service far off does not pull it.
    static func position(_ points: [LatLon]) -> LatLon { points.minBy { p in points.sumOf { Geodesy.quick(p, $0) } }! }

    /// Meters between the two positions farthest apart.
    static func spread(_ points: some Collection<LatLon>) -> Int { points.map { a in points.map { b in Geodesy.quick(a, b) }.max()! }.max()!.roundToInt() }
}

/// What the services that know a place say about it, detail by detail.
final class Facts {
    private static func answers<T>(_ by: [Service: Place], _ get: (Place) -> T?) -> [Service: T] { by.compactMapValues(get) }

    let phone: Verdict<String>?
    let website: Verdict<String>?

    /// Compared on today's openings: what matters to someone about to go.
    let hours: Verdict<OpeningHours>?
    let address: Verdict<String>?

    /// Positions within 40 m of the kept one agree with it.
    let position: Verdict<LatLon>?

    init(_ by: [Service: Place], now: ZonedDateTime = .now()) {
        phone = Verdict.vote(Facts.answers(by) { $0.phone }) { Agreement.digits($0) ?? $0 }
        website = Verdict.vote(Facts.answers(by) { $0.website }) { Agreement.host($0) ?? $0 }
        hours = Verdict.vote(Facts.answers(by) { $0.hours }) { $0.always ? nil : $0.signature(now.dayOfWeek) }
        address = Verdict.vote(Facts.answers(by) { $0.address.line }) { line in
            Pattern("\\b(rue|r|avenue|av|ave|boulevard|bd|blvd|place|pl|cours|cr|route|rte|chemin|ch|allee|all|quai|du|de|des|la|le|l|d)\\b").replace(line.folded(), "").replacingOccurrences(of: " ", with: "")
        }
        let all = Facts.answers(by) { $0.position }
        if all.isEmpty {
            position = nil
        } else {
            // In the order of `Service`: between two as near to the others, the first is kept.
            let kept = Agreement.position(Service.allCases.compactMap { all[$0] })
            let near = all.filter { Geodesy.quick($0.value, kept) <= 40 }
            position = Verdict(value: kept, agree: Set(near.keys), differ: all.filter { near[$0.key] == nil })
        }
    }
}
