import Foundation

/// A site where visitors write what they think of places.
enum Critic: String, CaseIterable, Hashable {
    case Tripadvisor, Yelp

    var label: String {
        switch self {
        case .Tripadvisor: "Tripadvisor"
        case .Yelp: "Yelp"
        }
    }
}

/// One visitor's review. Yelp gives its beginning only; `url` leads to the rest.
struct Review: Hashable {
    var critic: Critic
    var author: String?
    var rating: Double
    var date: LocalDate?
    var title: String?
    var text: String
    var url: String?
}

/// What the visitors of a site think of a place.
struct Opinion: Hashable {
    var critic: Critic
    var id: String
    var rating: Double?
    var count: Int
    var url: String?
    var price: String? = nil

    /// How many gave each number of stars, 1 to 5.
    var stars: [Int: Int] = [:]

    /// The ratings of its parts: `Service` to 3.6.
    var parts: [Pair<String, Double>] = []
    var photos: [String] = []

    /// The site says that it has closed for good.
    var closed = false
}

/// Ratings and reviews of Yelp and Tripadvisor, for the places that have some. Yelp answers 500 times a day. Tripadvisor
/// (its Terra platform) gives a thousand answers once, then bills each: never asked twice about the same place while the
/// app runs.
final class Reviews {
    private let http: Http
    private let quota: Quota
    private let tripadvisor: String
    private let yelp: String

    /// Tripadvisor's ids of places, the one thing of it that may be kept.
    private let ids: Prefs?
    private let language: () -> String

    init(_ http: Http, _ quota: Quota, _ tripadvisor: String, _ yelp: String, _ ids: Prefs?, _ language: @escaping () -> String) {
        self.http = http
        self.quota = quota
        self.tripadvisor = tripadvisor
        self.yelp = yelp
        self.ids = ids
        self.language = language
    }

    func available(_ critic: Critic) -> Bool { !(critic == .Yelp ? yelp : tripadvisor).isEmpty }

    /// Whether the visitors of a site review this kind of place.
    func covers(_ critic: Critic, _ kind: Kind) -> Bool { available(critic) && !kind.isAddress && !kind.isTransit && ![Kind.Parking, .Charging, .Money].contains(kind) }

    /// Questions about places may come from several tasks at once: what is known of them is read and kept under this lock.
    private let lock = NSLock()
    private var told: [String: Opinion?] = [:]
    private var written: [String: [Review]] = [:]

    private func key(_ place: Place) -> String { "\(place.name.folded())|\(String(format: "%.3f,%.3f", locale: .ROOT, place.position.lat, place.position.lon))" }

    /// What a site thinks of a place; nil when it does not know it.
    func about(_ critic: Critic, _ place: Place) async throws -> Opinion? {
        let key = "\(critic)|\(self.key(place))"
        if let known = lock.withLock({ told[key] }) { return known }
        let opinion = try await (critic == .Yelp ? onYelp(place) : onTripadvisor(place))
        lock.withLock { told[key] = .some(opinion) }
        return opinion
    }

    /// The latest reviews.
    func read(_ o: Opinion) async throws -> [Review] {
        if let kept = lock.withLock({ written["\(o.critic)|\(o.id)"] }) { return kept }
        let all: [Review]
        switch o.critic {
        case .Yelp:
            try quota.spend(.YelpReviews)
            all = Reviews.yelpReviews(try await yelp("businesses/\(Http.segment(o.id))/reviews", ["limit": "7", "sort_by": "newest"]))
        // In the language they were written in: there are few, and all cost the same.
        case .Tripadvisor:
            all = Reviews.tripReviews(try await trip("\(Http.segment(o.id))/reviews", ["language": "primary", "size": "20"]))
        }
        let reviews = all.distinctBy { $0.text }
        lock.withLock { written["\(o.critic)|\(o.id)"] = reviews }
        return reviews
    }

    private func yelp(_ path: String, _ query: Query) async throws -> JSON {
        try await http.json(Critic.Yelp.label, Http.get("https://api.yelp.com/v3/\(path)", query + ["locale": language() == "fr" ? "fr_FR" : "en_GB"], headers: ["Authorization": "Bearer \(yelp)"]), secret: yelp)
    }

    private func onYelp(_ place: Place) async throws -> Opinion? {
        try quota.spend(.YelpReviews)
        let found = try await yelp("businesses/search", ["term": place.name, "latitude": "\(place.position.lat)", "longitude": "\(place.position.lon)", "radius": "250", "limit": "5"])["businesses"].list
        for b in found where Reviews.same(place, Reviews.yelpPlace(b)) {
            if let opinion = Reviews.yelpOpinion(b) { return opinion }
        }
        return nil
    }

    /// `most`: the places the answer may hold. Each counts; what does not come is given back. Nil: one whole answer.
    private func trip(_ path: String, _ query: Query, _ most: Int? = nil) async throws -> JSON {
        do {
            return try await tripOnce(path, query, most)
        } catch let e as ServiceException {
            // Its searches are held to one a second, five in a row at most.
            if e.failure != .RateLimited { throw e }
            try await delay(1_500)
            return try await tripOnce(path, query, most)
        }
    }

    private func tripOnce(_ path: String, _ query: Query, _ most: Int?) async throws -> JSON {
        let counted = most ?? 1
        try quota.spend(.TripadvisorContent, counted)
        var came = 0
        defer { quota.refund(.TripadvisorContent, counted - came) }
        let answer = try await http.json(Critic.Tripadvisor.label, Http.get("https://terra.tripadvisor.com/api/locations/\(path)", ["version": "1"] + query, headers: ["X-API-Key": tripadvisor]), secret: tripadvisor)
        came = most == nil ? 1 : answer["data"].list.count
        return answer
    }

    private func onTripadvisor(_ place: Place) async throws -> Opinion? {
        let locale: Query = ["locale": Reviews.tripLocale(language())]
        let key = "2|\(self.key(place))"
        if let id = ids?.getString(key, nil) {
            if !id.hasPrefix(Reviews.NONE) { return Reviews.tripOpinion(try await trip(Http.segment(id), locale)) }
            // A place it did not know may have come since.
            if LocalDate.now().toEpochDay() - (Int(id.dropFirst()) ?? 0) < 30 { return nil }
        }
        let found = try await find(place, locale)
        ids?.putString(key, found["id"].str ?? "\(Reviews.NONE)\(LocalDate.now().toEpochDay())")
        return found.flatMap(Reviews.tripOpinion)
    }

    /// Looks for a place in three ways, the cheapest and surest first.
    private func find(_ place: Place, _ locale: Query) async throws -> JSON? {
        let a = place.address
        let category = Reviews.category(place.kind)
        let around = locale + ["country_code": a.countryCode, "postal_code": a.postcode, "geo_name": a.postcode == nil ? a.city : nil, "size": "1"]
        func one(_ answer: JSON) -> JSON? {
            guard let location = answer["data"][0]["location"], Reviews.fit(place, location) > 0 else { return nil }
            return location
        }
        // With its street: the right shop of a chain, and not what is inside. A park has no street of its own.
        let street = a.line.flatMap { line in !Reviews.WIDE.contains(place.kind) && (a.street != nil || line.contains { $0.isNumber }) ? line : nil }
        if let street, let found = one(try await trip("search", around + ["query": "\(place.name) \(street)", "search_type": "COMBINED", "category": category], 1)) { return found }
        if let found = one(try await trip("search", around + ["query": place.name, "category": street == nil ? category : nil], 1)) { return found }
        if Reviews.ELSEWHERE.contains(place.kind) { return nil }
        // Known by another name: what stands there.
        let wide = Reviews.WIDE.contains(place.kind)
        return try await trip("nearby", locale + ["lat": "\(place.position.lat)", "lon": "\(place.position.lon)", "radius": wide ? "0.4" : "0.1", "unit": "KM", "sort": "distance,asc", "category": category, "size": "3"], 3)["data"]
            .list.compactMap { $0["location"] }.map { Pair($0, Reviews.fit(place, $0)) }.filter { $0.second > 0 }.maxBy { $0.second }?.first
    }

    private static let NONE = "-"

    /// A language as Tripadvisor calls it. British English is `en-UK` there: it refuses `en-GB`, and the whole request with it.
    static func tripLocale(_ language: String) -> String { language == "fr" ? "fr-FR" : "en-UK" }

    /// Kinds it seldom knows: looked for by their name only.
    private static let ELSEWHERE: Set<Kind> = [.Pharmacy, .Health, .Fuel, .Post, .Services, .School]

    /// Kinds so large that their point may be far from another's.
    private static let WIDE: Set<Kind> = [.Park, .Sport, .School]

    /// The three families Tripadvisor sorts places in.
    private static func category(_ kind: Kind) -> String? {
        switch kind {
        case .Food, .Cafe, .Bar, .Bakery: "RESTAURANT"
        case .Hotel: "HOTEL"
        case .Culture, .Cinema, .Park, .Sport, .Shop, .Grocery, .Worship, .School: "ATTRACTION"
        default: nil
        }
    }

    /// What a place is, rather than what it is called.
    private static let COMMON: Set = ["restaurant", "bar", "cafe", "brasserie", "bistrot", "bistro", "hotel", "cinema", "theatre", "magasin", "boutique", "store", "shop", "le", "la", "les", "l", "de", "du", "des", "d", "the", "a", "au", "aux", "et", "and", "of", "en", "sur", "chez", "by", "at"]

    private static func words(_ name: String, _ city: String?) -> Set<String> {
        let all = name.folded().split(separator: " ").map { $0 == "st" ? "saint" : $0 == "ste" ? "sainte" : String($0) }
        let town = Set(city?.folded().components(separatedBy: " ") ?? [])
        let kept = all.filter { !COMMON.contains($0) && !town.contains($0) }
        return Set(kept.isEmpty ? all : kept)
    }

    /// How well a place of Tripadvisor matches, from 0 (another one) to 2. Its name may say less than ours, not much
    /// more: `Escape Game Musée d'Histoire` is a game in the museum, not the museum.
    static func fit(_ place: Place, _ d: JSON?) -> Double {
        guard let other = tripPlace(d) else { return 0.0 }
        let apart = Geodesy.quick(place.position, other.position)
        if apart > (WIDE.contains(place.kind) ? 700.0 : category(place.kind) == "ATTRACTION" ? 250.0 : 170.0) { return 0.0 }
        let ours = words(place.name, place.address.city)
        let theirs = words(other.name, place.address.city)
        let shared = Double(theirs.filter { w in ours.contains { $0 == w || $0.count > 4 && w.count > 4 && ($0.hasPrefix(w) || w.hasPrefix($0)) } }.count)
        let said = shared / Double(theirs.count)
        let covered = shared / Double(ours.count)
        let phone = Agreement.digits(place.phone)
        if phone != nil && phone == Agreement.digits(other.phone) && shared > 0 { return 2.0 }
        return said >= 0.7 && covered >= 0.3 ? (said + covered) / 2 + 0.5 / (1 + apart / 50) : 0.0
    }

    private static func same(_ a: Place, _ b: Place?) -> Bool {
        guard let b else { return false }
        return Agreement.same(a.copy { $0.kind = .Place }, b)
    }

    static func yelpPlace(_ b: JSON) -> Place? {
        guard let at = LatLon.of(b["coordinates"]["latitude"].num, b["coordinates"]["longitude"].num) else { return nil }
        guard let name = b["name"].str else { return nil }
        return Place(name: name, position: at, kind: .Place, service: nil, phone: b["phone"].str)
    }

    static func yelpOpinion(_ b: JSON) -> Opinion? {
        guard let id = b["id"].str else { return nil }
        let opinion = Opinion(
            critic: .Yelp, id: id,
            rating: b["rating"].num.flatMap { $0 > 0 ? $0 : nil }, count: b["review_count"].int ?? 0, url: b["url"].str, price: b["price"].str,
            photos: [b["image_url"].str].compactMap { $0 }.filter { $0.hasPrefix("https://") }, closed: b["is_closed"].bool
        )
        return opinion.count > 0 ? opinion : nil
    }

    static func yelpReviews(_ answer: JSON) -> [Review] {
        answer["reviews"].list.compactMap { r -> Review? in
            guard let rating = r["rating"].num, let text = Reviews.text(r["text"]) else { return nil }
            return Review(critic: .Yelp, author: r["user"]["name"].str, rating: rating, date: date(r["time_created"].str), title: nil, text: text, url: r["url"].str)
        }
    }

    static func tripPlace(_ d: JSON?) -> Place? {
        guard let at = LatLon.of(d["coordinates"]["latitude"].num, d["coordinates"]["longitude"].num) else { return nil }
        guard let name = d["names"][0]["value"].str else { return nil }
        return Place(name: name, position: at, kind: .Place, service: nil, phone: d["phone_numbers"][0]["value"].str)
    }

    static func tripOpinion(_ d: JSON) -> Opinion? {
        guard let id = d["id"].str else { return nil }
        let ratings = d["traveler_ratings"]
        let price: String? =
            switch d["price_level"].str {
            case "Cheap Eats": "€"
            case "Mid Range": "€€ – €€€"
            case "Fine Dining": "€€€€"
            default: nil
            }
        let opinion = Opinion(
            critic: .Tripadvisor, id: id,
            rating: ratings["overall"]["rating"].num.flatMap { $0 > 0 ? $0 : nil }, count: ratings["overall"]["count"].int ?? 0, url: d["urls"]["tripadvisor"]["main"].str,
            price: price,
            stars: Dictionary(ratings["breakdowns"].list.compactMap { b in b["rating"].int.map { ($0, b["count"].int ?? 0) } }, uniquingKeysWith: { $1 }),
            parts: ratings["subratings"].list.compactMap { p in p["type_name"].str.flatMap { name in p["rating"].num.map { Pair(name, $0) } } },
            closed: d["status"]["value"].str == "CLOSED"
        )
        return opinion.count > 0 ? opinion : nil
    }

    static func tripReviews(_ answer: JSON) -> [Review] {
        answer["data"].list.compactMap { r -> Review? in
            guard let rating = r["rating"].num, let text = Reviews.text(r["text"][0]["value"]) else { return nil }
            return Review(critic: .Tripadvisor, author: r["user"]["username"].str, rating: rating, date: date(r["publish_ts"].str), title: r["title"][0]["value"].str, text: text, url: r["url"].str)
        }
    }

    /// The paragraphs of a review are kept; `str` would run them together.
    private static func text(_ e: JSON?) -> String? {
        guard let content = e.content else { return nil }
        let text = content.lines.compactMap { $0.clean() }.joined(separator: "\n")
        return text.isEmpty ? nil : text
    }

    private static func date(_ text: String?) -> LocalDate? { text.flatMap { LocalDate.parse($0.take(10)) } }
}
