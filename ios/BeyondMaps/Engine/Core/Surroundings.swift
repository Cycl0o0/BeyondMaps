import Foundation

/// What a thing on the map is to someone standing next to it.
enum Trait: String, CaseIterable, Comparable, Hashable {
    case LandUse, LandCover, Building, Road, Water, Waterway, Nature, Stop, Place, Airport, Locality

    static func < (a: Trait, b: Trait) -> Bool { allCases.firstIndex(of: a)! < allCases.firstIndex(of: b)! }
}

/// Something at or near a point, as the map data of the services has it.
struct Nearby: Hashable, Copying {
    var trait: Trait
    var name: String?

    /// What kind of one it is, in the services' word: `living street`.
    var kind: String?

    /// Meters from the point; 0 when the point is in it.
    var distance: Double
    var by: Set<Service>
    var heightM: Double? = nil

    /// Where it is, or where it comes nearest to the point.
    var at: LatLon? = nil

    var here: Bool { distance < 1 }
}

/// Reads what is around a point in the vector tile under it, and puts the services' answers together.
enum Surroundings {
    /// How far around the point things are listed, in meters.
    static let RADIUS_M = 60.0

    /// A locality is a point at its middle: the nearest within this distance is the one the point is likely in.
    private static let LOCALITY_M = 1_000.0
    private static let MAX_NAME = 60

    private static let HERE: Set = ["landuse", "buildings", "water", "roads", "places", "pois"]
    private static let TOMTOM: Set = ["land_cover", "land_use", "buildings", "water", "water_lines", "roads", "places", "carto_labels", "poi"]
    private static let ESRI: Set = [
        "Marine area", "Vegetation small scale", "Admin0 forest or park", "Admin1 forest or park", "Openspace or forest", "Park or farming", "Golf course", "Cemetery", "Zoo", "Beach",
        "Water area large scale", "Water area", "Building", "Water line large scale", "Water line", "Road/label", "City small scale", "City large scale", "Neighborhood",
        "Marine area/label", "Water area large scale/label", "Water area/label", "Water line large scale/label", "Water line/label", "Landform/label", "Airport/label",
    ]

    static func layers(_ service: Service) -> Set<String> {
        switch service {
        case .Here: HERE
        case .TomTom: TOMTOM
        case .Esri: ESRI
        case .Mapbox: []
        }
    }

    private final class Thing {
        let trait: Trait
        let name: String?
        let kind: String?
        let height: Double?

        init(_ trait: Trait, _ name: String?, _ kind: String?, _ height: Double? = nil) {
            self.trait = trait
            self.name = name
            self.kind = kind
            self.height = height
        }
    }

    /// What `tile` holds at and around `point`, nearest first.
    static func read(_ service: Service, _ tile: VectorTile, _ id: Tile, _ point: LatLon, _ language: String) -> [Nearby] {
        let (wx, wy) = Mercator.world(point)
        let n = Double(1 << id.z)
        let fx = wx * n - Double(id.x)
        let fy = wy * n - Double(id.y)
        let wide = Mercator.metersPerPixel(point.lat, Double(id.z)) * Mercator.TILE_PX
        var out = [Nearby]()
        // By name, for the same order each time.
        for (name, layer) in tile.layers.sorted(by: { $0.key < $1.key }) {
            let unit = wide / Double(layer.extent)
            let x = fx * Double(layer.extent)
            let y = fy * Double(layer.extent)
            for f in layer.features {
                let named = { label(service, f, language) }
                let found: Thing? = switch service {
                case .Here: here(name, f, named)
                case .TomTom: tomtom(name, f, named)
                case .Esri: esri(name, f, named)
                case .Mapbox: nil
                }
                guard let thing = found else { continue }
                if let kind = thing.kind, CLUTTER.contains(kind) { continue }
                guard let (cx, cy) = nearest(f, x, y) else { continue }
                let distance = hypot(x - cx, y - cy) * unit
                if distance > (thing.trait == .Locality ? LOCALITY_M : RADIUS_M) { continue }
                out.append(Nearby(trait: thing.trait, name: thing.name, kind: thing.kind, distance: distance, by: [service], heightM: thing.height, at: Mercator.point((Double(id.x) + cx / Double(layer.extent)) / n, (Double(id.y) + cy / Double(layer.extent)) / n)))
            }
        }
        return tidy(out)
    }

    /// The kinds of places the map shows from the tiles of HERE, TomTom and Esri: what one goes to, not what one passes.
    static let SHOWN: Set<Kind> = [
        .Food, .Cafe, .Bar, .Bakery, .Grocery, .Shop, .Pharmacy, .Health, .Fuel, .Charging, .Parking,
        .Money, .Hotel, .Culture, .Cinema, .Park, .Sport, .Post,
    ]

    /// Of health, what one goes to without an appointment: TomTom calls a practice, a person's name more than a place, a clinic.
    private static let HOSPITAL = ["hospital", "emergency"]

    /// A name as short as a map's: what comes before a list of what the place does.
    static func short(_ name: String) -> String {
        if name.count <= 26 { return name }
        let cut = [", ", " - ", " – ", " | ", " ("].compactMap { name.range(of: $0) }.map { name.distance(from: name.startIndex, to: $0.lowerBound) }.filter { $0 >= 8 }.min()
        return cut.map { name.take($0) } ?? name
    }

    /// The named places of `tile`: a business or a sight each, stops left to the map of Mapbox.
    static func places(_ service: Service, _ tile: VectorTile, _ id: Tile, _ language: String) -> [Place] {
        let names: [String]
        switch service {
        case .Here: names = ["pois"]
        case .TomTom: names = ["poi"]
        case .Esri: names = ESRI_PLACES.map(\.key)
        case .Mapbox: return []
        }
        let n = Double(1 << id.z)
        var out = [Place]()
        for layerName in names {
            guard let layer = tile.layers[layerName] else { continue }
            for f in layer.features { if let it = place(service, f, layerName, layer, id, n, language) { out.append(it) } }
        }
        return out
    }

    /// One feature of a layer of places, when it is a place the map shows.
    private static func place(_ service: Service, _ f: VectorTile.Feature, _ layerName: String, _ layer: VectorTile.Layer, _ id: Tile, _ n: Double, _ language: String) -> Place? {
        if f.shape != .Point { return nil }
        let words: [String] = switch service {
        case .Here: [f.text("kind"), f.text("kind_detail")].compactMap { $0 }
        case .TomTom: [f.text("category"), f.text("subcategory")].compactMap { $0 }
        default: [f.text("category_labels")].compactMap { $0 }
        }
        if service == .Here && f.text("kind").map(HERE_STOPS.contains) == true || service == .TomTom && f.text("group") == "transport" { return nil }
        let kind = service == .Esri ? esriKind(words.first, ESRI_PLACES.first { $0.key == layerName }?.value) : Kind.of(words)
        if !SHOWN.contains(kind) || kind == .Health && !words.contains(where: { w in HOSPITAL.contains { w.lowercased().contains($0) } }) { return nil }
        guard let name = label(service, f, language) else { return nil }
        guard let part = f.parts.first, part.count >= 2 else { return nil }
        let (x, y) = (part[0], part[1])
        let category = service == .Esri ? words.first?.afterLast(">") : words.first
        return Place(name: name, position: Mercator.point((Double(id.x) + Double(x) / Double(layer.extent)) / n, (Double(id.y) + Double(y) / Double(layer.extent)) / n), kind: kind, service: service, category: word(category))
    }

    /// The layers of Esri's places (World_Places_v2, Foursquare's) of what one goes to, with what a place of each is when nothing more is said.
    static let ESRI_PLACES: KeyValuePairs<String, Kind?> = [
        "Food and Drink place": .Food, "Shop or Service place": nil, "Lodging place": .Hotel, "Medical place": nil,
        "Arts and Entertainment place": .Culture, "Landmark place": .Culture, "Outdoors place": .Park, "Sport place": .Sport,
        "Religion place": .Worship, "Transportation place": nil, "POI Other place": nil,
    ]

    /// What Foursquare's first word says when the rest says nothing: « Dining and Drinking > Bistro ».
    private static let ESRI_FAMILIES: [String: Kind] = [
        "dining and drinking": .Food, "retail": .Shop, "arts and entertainment": .Culture, "sports and recreation": .Sport,
        "health and medicine": .Health,
    ]

    /// The kind of one of Esri's places, from Foursquare's category, most precise last: « Retail > Food and Beverage Retail >
    /// Supermarket ». The most precise word that says one wins; what sells in a place to eat stays one: « Dessert Shop ».
    private static func esriKind(_ labels: String?, _ layer: Kind?) -> Kind {
        let levels = labels?.components(separatedBy: ">").map { $0.folded() }.filter { !$0.isEmpty } ?? []
        let usual = levels.first.flatMap { ESRI_FAMILIES[$0] }
        let said = levels.dropFirst().reversed().map { Kind.of($0) }.first { $0 != .Place }
        guard let said else { return usual ?? layer ?? .Place }
        if usual == .Food && ![Kind.Food, .Cafe, .Bar, .Bakery].contains(said) { return .Food }
        return said
    }

    /// The places Mapbox knows (streets-v8-lite, the tiles its Standard map is drawn from), with what decides whether and
    /// where its map draws them: those of the other services that are the same are left to it.
    static func mapboxPlaces(_ tile: VectorTile, _ id: Tile, _ language: String) -> [MapboxPlace] {
        guard let layer = tile.layers["poi_label"] else { return [] }
        let n = Double(1 << id.z)
        var out = [MapboxPlace]()
        for f in layer.features {
            if f.shape != .Point { continue }
            guard let part = f.parts.first, part.count >= 2 else { continue }
            let (x, y) = (part[0], part[1])
            // What the map writes first (Standard: `name_en`, else `name`), then its other names.
            let names = [f.text("name_en"), f.text("name"), f.text("name_\(language)")].compactMap { $0 }.compactMap { name($0) }.distinct()
            if names.isEmpty { continue }
            let at = Mercator.point((Double(id.x) + Double(x) / Double(layer.extent)) / n, (Double(id.y) + Double(y) / Double(layer.extent)) / n)
            out.append(MapboxPlace(names: names, position: at, rank: f.number("filterrank")?.toInt() ?? 5, size: f.number("sizerank")?.toInt() ?? 16, group: f.text("class") ?? ""))
        }
        return out
    }

    /// One list of what the services say: a thing several of them know is there once, with all of them behind it. Of the
    /// localities and of the buildings without a name, only the nearest is kept.
    static func merge(_ all: [[Nearby]]) -> [Nearby] {
        // The groups in the order they were met.
        var keys = [String]()
        var groups = [String: [Nearby]]()
        for thing in all.joined() {
            let key = thing.name.map { "\(family(thing.trait))|\(spelled($0))" } ?? "\(thing.trait.rawValue)|\((thing.trait != .Building ? thing.kind : nil) ?? "null")"
            if groups[key] == nil { keys.append(key) }
            groups[key, default: []].append(thing)
        }
        let merged = keys.map { key in
            let same = groups[key]!
            let nearest = same.minBy { $0.distance }!
            let heights = same.filter { $0.distance <= nearest.distance + 3 }.compactMap(\.heightM).sorted()
            let kinds = same.compactMap(\.kind)
            return nearest.copy {
                // Written out rather than abbreviated.
                $0.name = same.compactMap(\.name).maxBy { n in n.count - (n.contains(".") ? 100 : 0) }
                $0.by = Set(same.flatMap(\.by))
                // The word most services use; a word before none.
                $0.kind = kinds.distinct().maxBy { k in kinds.filter { $0 == k }.count }
                $0.heightM = heights[safe: heights.count / 2]
                $0.at = nearest.at ?? same.compactMap(\.at).first
            }
        }
        return tidy(merged)
    }

    private static func tidy(_ list: [Nearby]) -> [Nearby] {
        let sorted = list.sortedWith { a, b in a.distance != b.distance ? a.distance < b.distance : a.trait < b.trait }
        let locality = sorted.first { $0.trait == .Locality }
        let plain = sorted.filter { $0.trait == .Building && $0.name == nil }
        // A large building is drawn in parts: its height is that of the tallest one at the point.
        let building = plain.filter { $0.distance <= plain[0].distance + 1 }.maxBy { $0.heightM ?? 0.0 }
        var seen = Set<[String?]>()
        // A building known by its name needs no second line for its walls.
        let known = sorted.contains { $0.trait == .Building && $0.name != nil && building != nil && $0.distance <= building!.distance + 1 }
        return sorted.filter { ($0.trait != .Locality || $0 == locality) && ($0.trait != .Building || $0.name != nil || $0 == building && !known) }
            .filter { seen.insert([$0.trait.rawValue, $0.name.map(spelled), $0.name == nil ? $0.kind : nil]).inserted }
    }

    /// One service's water is another's natural feature.
    private static func family(_ t: Trait) -> String {
        switch t {
        case .Water, .Waterway, .Nature: "water"
        case .LandUse, .LandCover: "land"
        case .Place, .Stop, .Airport, .Building: "place"
        default: t.rawValue
        }
    }

    /// A name as it is compared: without accents, and with the abbreviations of street signs written out.
    static func spelled(_ name: String) -> String { name.folded().components(separatedBy: " ").enumerated().map { i, w in (i == 0 ? STREETS[w] : nil) ?? SHORT[w] ?? w }.joined(separator: " ") }

    private static let STREETS = ["pl": "place", "av": "avenue", "ave": "avenue", "bd": "boulevard", "bld": "boulevard", "blvd": "boulevard", "boul": "boulevard", "r": "rue", "rte": "route", "ch": "chemin", "che": "chemin", "all": "allee", "al": "allee", "crs": "cours", "cr": "cours", "imp": "impasse", "sq": "square", "q": "quai", "pass": "passage", "res": "residence", "fbg": "faubourg", "fg": "faubourg", "esp": "esplanade", "prom": "promenade"]
    private static let SHORT = ["st": "saint", "ste": "sainte", "dr": "docteur", "gal": "general", "mal": "marechal", "pdt": "president", "prof": "professeur", "cdt": "commandant", "col": "colonel", "cap": "capitaine"]

    /// Street furniture says nothing of where one is.
    static let CLUTTER: Set = ["information board", "guidepost", "board", "bench", "waste basket", "recycling", "vending machine", "street lamp", "bollard", "post box", "information", "tactile map"]

    // ----- Distances, in the units of the tile -----

    /// The point of a feature nearest to (`x`, `y`): the point itself inside an area.
    private static func nearest(_ f: VectorTile.Feature, _ x: Double, _ y: Double) -> (Double, Double)? {
        if f.shape == .Polygon && inside(f.parts, x, y) { return (x, y) }
        var best: (Double, Double)?
        var least = Double.infinity
        func keep(_ cx: Double, _ cy: Double) {
            let d = hypot(x - cx, y - cy)
            if d < least {
                least = d
                best = (cx, cy)
            }
        }
        for part in f.parts {
            if part.count == 2 { keep(Double(part[0]), Double(part[1])) }
            for i in stride(from: 0, to: part.count - 3, by: 2) {
                let (ax, ay) = (Double(part[i]), Double(part[i + 1]))
                let dx = Double(part[i + 2]) - ax
                let dy = Double(part[i + 3]) - ay
                let squared = dx * dx + dy * dy
                let t = squared == 0.0 ? 0.0 : (((x - ax) * dx + (y - ay) * dy) / squared).clamped(0.0, 1.0)
                keep(ax + t * dx, ay + t * dy)
            }
        }
        return best
    }

    /// Even-odd rule, over all the rings: holes and several polygons included.
    private static func inside(_ rings: [[Int]], _ x: Double, _ y: Double) -> Bool {
        var odd = false
        for r in rings {
            for i in stride(from: 0, to: r.count - 3, by: 2) {
                let (ax, ay) = (Double(r[i]), Double(r[i + 1]))
                let (bx, by) = (Double(r[i + 2]), Double(r[i + 3]))
                if (ay > y) != (by > y) && x < (bx - ax) * (y - ay) / (by - ay) + ax { odd = !odd }
            }
        }
        return odd
    }

    // ----- What each service calls things -----

    private static func label(_ service: Service, _ f: VectorTile.Feature, _ language: String) -> String? {
        let keys = switch service {
        case .Here: ["name:\(language)", "name"]
        case .Esri: ["_name_\(language)", "_name_global", "_name", "_name_local"]
        default: ["name_\(language)", "name"]
        }
        return keys.lazy.compactMap { f.text($0) }.first.flatMap { name($0) }
    }

    /// A name someone would use: identifiers of operators (`saintelune_parking_Arceau_20417`) are none.
    static func name(_ text: String) -> String? {
        let t = Pattern("\\s+").split(IDENTIFIER.replace(text, "")).joined(separator: " ").trimmed
        if t.isEmpty || t.contains("_") || !t.contains(where: { $0.isLetter || $0.isNumber }) { return nil }
        return t.take(MAX_NAME)
    }

    /// What operators add to the name of a stand: `Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q`.
    private static let IDENTIFIER = Pattern("[-_ ]+\\d{3,}[-_ ]+[A-Za-z]*\\d\\w{3,}$")

    /// `living_street` → `living street`.
    static func word(_ kind: String?) -> String? { kind.flatMap { $0.replacingOccurrences(of: "_", with: " ").replacingOccurrences(of: "-", with: " ").trimmed.lowercased().orNil } }

    private static func here(_ layer: String, _ f: VectorTile.Feature, _ name: () -> String?) -> Thing? {
        let kind = f.text("kind")
        let detail = f.text("kind_detail")
        let shape = f.shape
        // A zone of traffic rules is no use of the land.
        if layer == "landuse" && shape == .Polygon && kind != nil && kind != "low_emission_zone" { return Thing(.LandUse, name(), word(kind)) }
        if layer == "water" && shape == .Polygon { return Thing(.Water, name(), nil) }
        if layer == "water" && shape == .Line { return Thing(.Waterway, name(), word(kind)) }
        if layer == "buildings" && shape == .Polygon { return building(name(), detail, f.number("height")) }
        if layer == "roads" && shape == .Line { return name().map { Thing(.Road, $0, word(detail ?? kind)) } }
        if layer == "places" && shape == .Point { return name().map { Thing(.Locality, $0, word(detail ?? kind)) } }
        if layer == "pois" && shape == .Point { return name().map { Thing(kind.map(HERE_STOPS.contains) == true ? .Stop : .Place, $0, word(kind)) } }
        return nil
    }

    private static let HERE_STOPS: Set = ["station", "bus_stop", "tram_stop", "ferry_terminal", "subway_entrance"]

    private static func tomtom(_ layer: String, _ f: VectorTile.Feature, _ name: () -> String?) -> Thing? {
        let category = f.text("category")
        let sub = f.text("subcategory")
        let shape = f.shape
        if layer == "land_use" && shape == .Polygon { return (f.text("primary_tag").flatMap { $0.after(":", or: "").orNil } ?? category).map { Thing(.LandUse, name(), word($0)) } }
        if layer == "land_cover" && shape == .Polygon && category != nil { return Thing(.LandCover, name(), word(category)) }
        if layer == "water" && shape == .Polygon { return Thing(.Water, name(), nil) }
        if layer == "water_lines" && shape == .Line { return Thing(.Waterway, name(), word(category)) }
        if layer == "buildings" && shape == .Polygon { return building(name(), sub, f.number("height")) }
        if layer == "roads" && shape == .Line { return name().map { Thing(.Road, $0, word(sub ?? category)) } }
        if layer == "places" && shape == .Point { return name().map { Thing(.Locality, $0, word(sub ?? category)) } }
        if layer == "carto_labels" && shape == .Point { return name().map { Thing(.Nature, $0, nil) } }
        if layer == "poi" && shape == .Point {
            return name().map {
                let stop = f.text("group") == "transport" && ["station", "stop", "terminal"].contains { w in (category ?? "").contains(w) }
                return Thing(stop ? .Stop : .Place, $0, word(category))
            }
        }
        return nil
    }

    /// Esri's layers are named after what they hold; numbers tell the kinds apart.
    private static func esri(_ layer: String, _ f: VectorTile.Feature, _ name: () -> String?) -> Thing? {
        let symbol = f.number("_symbol")?.toInt()
        let shape = f.shape
        if shape == .Polygon {
            return switch layer {
            case "Park or farming": Thing(.LandUse, nil, "park or farming")
            case "Openspace or forest": Thing(.LandUse, nil, "open space or forest")
            case "Admin0 forest or park", "Admin1 forest or park": Thing(.LandUse, nil, "forest or park")
            case "Golf course", "Cemetery", "Zoo", "Beach": Thing(.LandUse, nil, layer.lowercased())
            case "Vegetation small scale": Thing(.LandCover, nil, "vegetation")
            case "Water area":
                switch symbol {
                case 1: Thing(.LandCover, nil, "playa")
                case 2: Thing(.LandCover, nil, "ice")
                case 3: Thing(.LandCover, nil, "swamp")
                default: Thing(.Water, nil, nil)
                }
            case "Marine area", "Water area large scale": Thing(.Water, nil, nil)
            case "Building": Thing(.Building, nil, nil)
            default: nil
            }
        }
        return switch layer {
        // The names of roads are lines of their own, by class.
        case "Road/label": f.number("_label_class").flatMap { ESRI_ROADS[$0.toInt()] }.flatMap { kind in name().map { Thing(.Road, $0, kind) } }
        case "Water line/label", "Water line large scale/label": name().map { Thing(.Waterway, $0, nil) }
        case "Water line", "Water line large scale": Thing(.Waterway, nil, nil)
        case "City small scale", "City large scale": name().map { Thing(.Locality, $0, "city") }
        case "Neighborhood": name().map { Thing(.Locality, $0, "neighbourhood") }
        case "Marine area/label", "Water area large scale/label", "Water area/label", "Landform/label": name().map { Thing(.Nature, $0, nil) }
        case "Airport/label": name().map { Thing(.Airport, $0, nil) }
        default: nil
        }
    }

    private static let ESRI_ROADS = [0: "motorway", 1: "motorway", 75: "motorway", 2: "major road", 3: "major road", 4: "minor road", 5: "minor road", 6: "pedestrian"]

    private static func building(_ name: String?, _ kind: String?, _ height: Double?) -> Thing {
        Thing(.Building, name, word(kind).flatMap { !$0.hasPrefix("building") && $0 != "yes" ? $0 : nil }, height.flatMap { $0 > 0 && $0 < 1_000 ? $0 : nil })
    }
}

/// A place on Mapbox's map, as its tiles give it.
struct MapboxPlace: Hashable {
    /// Its names, the one its map writes first.
    var names: [String]
    var position: LatLon

    /// How important it is, the most first (`filterrank`); how large its name is written (`sizerank`); its class.
    var rank: Int
    var size: Int
    var group: String

    var name: String { names.first! }
}
