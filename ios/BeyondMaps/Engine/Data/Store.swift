import Foundation

enum Role: String, CaseIterable, Hashable {
    case Home, Work, Favorite

    /// Where the car or the bike was left.
    case Parked
}

/// What a file of the app keeps a list of, each as one JSON object.
protocol Filed: Equatable {
    /// Reads one back; throws when what it cannot do without is missing.
    init(json: JSON) throws
    var json: JSON { get }
}

private func read(_ json: JSON?) -> LatLon? { LatLon.of(json["lat"].num, json["lon"].num) }

private func written(_ p: LatLon) -> JSON { ["lat": JSON(p.lat), "lon": JSON(p.lon)] }

/// A place the person keeps: the name they gave it, where it is and what it is.
struct SavedPlace: Hashable, Copying, Filed {
    var id = UUID().uuidString.lowercased()
    var name: String
    var position: LatLon
    var kind = Kind.Place
    var role = Role.Favorite
    var `where`: String? = nil

    /// Seconds since 1970, as in the file of favorites (Exchange).
    var created: Int

    /// When it was last changed, in milliseconds: the latest wins when the phone and the web both did.
    var updatedAt: Int

    /// Removed, and remembered as such for a while: the web has to hear of it.
    var deleted = false

    init(id: String = UUID().uuidString.lowercased(), name: String, position: LatLon, kind: Kind = .Place, role: Role = .Favorite, where: String? = nil, created: Int = currentTimeMillis() / 1000, updatedAt: Int? = nil, deleted: Bool = false) {
        self.id = id
        self.name = name
        self.position = position
        self.kind = kind
        self.role = role
        self.where = `where`
        self.created = created
        self.updatedAt = updatedAt ?? created * 1000
        self.deleted = deleted
    }

    init(json: JSON) throws {
        guard let name = json["name"].content, let at = read(json["position"]) else { throw IllegalArgument("a place without its name or its position") }
        self.init(
            id: json["id"].content ?? UUID().uuidString.lowercased(), name: name, position: at, kind: json["kind"].content.flatMap(Kind.init) ?? .Place, role: json["role"].content.flatMap(Role.init) ?? .Favorite,
            where: json["where"].content, created: json["created"].long ?? currentTimeMillis() / 1000, updatedAt: json["updatedAt"].long, deleted: json["deleted"].bool
        )
    }

    var json: JSON {
        var out: JSON = ["id": JSON(id), "name": JSON(name), "position": written(position)]
        if kind != .Place { out = out.with("kind", JSON(kind.rawValue)) }
        if role != .Favorite { out = out.with("role", JSON(role.rawValue)) }
        if let place = `where` { out = out.with("where", JSON(place)) }
        out = out.with("created", JSON(created)).with("updatedAt", JSON(updatedAt))
        return deleted ? out.with("deleted", true) : out
    }
}

/// Something looked for or looked at lately: a text, or a place.
struct Recent: Hashable, Filed {
    var text: String
    var position: LatLon? = nil
    var kind: Kind? = nil
    var `where`: String? = nil
    var at = currentTimeMillis()

    init(text: String, position: LatLon? = nil, kind: Kind? = nil, where: String? = nil, at: Int = currentTimeMillis()) {
        self.text = text
        self.position = position
        self.kind = kind
        self.where = `where`
        self.at = at
    }

    init(json: JSON) throws {
        guard let text = json["text"].content else { throw IllegalArgument("a search without its text") }
        self.init(text: text, position: read(json["position"]), kind: json["kind"].content.flatMap(Kind.init), where: json["where"].content, at: json["at"].long ?? currentTimeMillis())
    }

    var json: JSON {
        var out: JSON = ["text": JSON(text)]
        if let position { out = out.with("position", written(position)) }
        if let kind { out = out.with("kind", JSON(kind.rawValue)) }
        if let place = `where` { out = out.with("where", JSON(place)) }
        return out.with("at", JSON(at))
    }
}

/// A list kept in a file of the app, written whole at each change.
final class ListFile<T: Filed> {
    private let file: URL
    private let writing = DispatchQueue(label: "org.beyondmaps.file")
    private let _items: MutableStateFlow<[T]>
    var items: StateFlow<[T]> { _items }

    init(_ file: URL) {
        self.file = file
        _items = MutableStateFlow(ListFile.read(file))
    }

    private static func read(_ file: URL) -> [T] {
        guard let data = try? Data(contentsOf: file) else { return [] }
        do {
            guard case .array(let items) = try JSON.parse(data) else { throw IllegalArgument("not a list") }
            return try items.map(T.init(json:))
        } catch {
            // A file that cannot be read is set aside, not overwritten.
            let aside = URL(fileURLWithPath: file.path + ".unreadable")
            try? FileManager.default.removeItem(at: aside)
            try? FileManager.default.moveItem(at: file, to: aside)
            return []
        }
    }

    func change(_ transform: ([T]) -> [T]) {
        _items.update(transform)
        writing.async { [self] in
            try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? Data(JSON.array(_items.value.map(\.json)).toString().utf8).write(to: file, options: .atomic)
        }
    }

    /// Returns once what was changed is in the file.
    func written() { writing.sync {} }
}

final class SavedPlaces {
    private let file: ListFile<SavedPlace>
    private let _items: MutableStateFlow<[SavedPlace]>

    /// Those removed lately included.
    var all: StateFlow<[SavedPlace]> { file.items }
    var items: StateFlow<[SavedPlace]> { _items }

    init(_ dir: URL) {
        file = ListFile(dir.appendingPathComponent("saved.json"))
        _items = MutableStateFlow(SavedPlaces.shown(file.items.value))
    }

    private static func shown(_ list: [SavedPlace]) -> [SavedPlace] { list.filter { !$0.deleted } }

    private func change(_ transform: ([SavedPlace]) -> [SavedPlace]) {
        file.change(transform)
        _items.value = SavedPlaces.shown(file.items.value)
    }

    /// Takes the places as they are after those of the web were merged in.
    func take(_ merged: [SavedPlace]) {
        if merged != file.items.value { change { _ in merged } }
    }

    func at(_ position: LatLon) -> SavedPlace? { items.value.filter { Geodesy.quick($0.position, position) < 25 }.minBy { Geodesy.quick($0.position, position) } }

    func save(_ place: SavedPlace) {
        change { list in
            let now = currentTimeMillis()
            // One home, one work: a new one replaces the old.
            return list.filter { $0.id != place.id }.map { old in
                !old.deleted && place.role != .Favorite && old.role == place.role ? old.copy { $0.deleted = true; $0.updatedAt = now } : old
            } + [place.copy { $0.updatedAt = now }]
        }
    }

    func remove(_ id: String) {
        change { list in list.map { old in old.id == id ? old.copy { $0.deleted = true; $0.updatedAt = currentTimeMillis() } : old } }
    }

    /// Adds the points that are not already there; returns how many.
    func `import`(_ points: [Waypoint]) -> Int {
        var added = 0
        change { list in
            added = 0
            var out = list
            for p in points {
                if out.contains(where: { !$0.deleted && $0.name == p.name && Geodesy.quick($0.position, p.position) < 5 }) { continue }
                out.append(SavedPlace(name: p.name, position: p.position, created: p.created ?? (currentTimeMillis() / 1000)))
                added += 1
            }
            return out
        }
        return added
    }

    func export() -> [Waypoint] { items.value.filter { $0.role != .Parked }.map { Waypoint($0.name, $0.position, $0.created) } }

    /// Returns once what was changed is in the file.
    func written() { file.written() }

    private static let REMEMBERED_MS = 90 * 24 * 3_600_000

    /// Two lists of the same places, changed apart: of each place, its latest state.
    static func merge(_ here: [SavedPlace], _ there: [SavedPlace], now: Int = currentTimeMillis()) -> [SavedPlace] {
        var order = [String]()
        var latest = [String: SavedPlace]()
        for p in here + there {
            guard let known = latest[p.id] else {
                order.append(p.id)
                latest[p.id] = p
                continue
            }
            if p.updatedAt > known.updatedAt { latest[p.id] = p }
        }
        // Home set on both sides: the last one set is home.
        for role in [Role.Home, .Work, .Parked] {
            for old in order.compactMap({ latest[$0] }).filter({ !$0.deleted && $0.role == role }).sortedByDescending(\.updatedAt).dropFirst() { latest[old.id] = old.copy { $0.deleted = true } }
        }
        return order.compactMap { latest[$0] }.filter { !($0.deleted && now - $0.updatedAt > REMEMBERED_MS) }
    }
}

final class Recents {
    private let file: ListFile<Recent>
    var items: StateFlow<[Recent]> { file.items }

    init(_ dir: URL) { file = ListFile(dir.appendingPathComponent("recents.json")) }

    func add(_ recent: Recent) {
        file.change { list in
            ([recent] + list.filter { r in
                if let here = r.position, let there = recent.position { return !(Geodesy.quick(here, there) < 30 && r.text == recent.text) }
                return !(r.position == nil && recent.position == nil && r.text.caseInsensitiveCompare(recent.text) == .orderedSame)
            }).take(40)
        }
    }

    func remove(_ recent: Recent) {
        file.change { list in
            var list = list
            if let i = list.firstIndex(of: recent) { list.remove(at: i) }
            return list
        }
    }

    func clear() { file.change { _ in [] } }

    /// Returns once what was changed is in the file.
    func written() { file.written() }
}

enum ThemeChoice: String, CaseIterable, Hashable {
    case System, Light, Dark
}

enum VoiceChoice: String, CaseIterable, Hashable {
    case Full, Alerts, Off
}

/// How closely trips are recorded: a position every so many milliseconds, handed over at most this late.
enum Detail: String, CaseIterable, Hashable {
    case Light, Normal, Fine

    var everyMs: Int {
        switch self {
        case .Light: 30_000
        case .Normal: 10_000
        case .Fine: 3_000
        }
    }

    var delayMs: Int {
        switch self {
        case .Light: 120_000
        case .Normal: 30_000
        case .Fine: 0
        }
    }
}

/// Whose map is drawn.
enum BaseMap: String, CaseIterable, Hashable {
    case Mapbox, Here, TomTom, Esri
}

/// What the map is for at the moment.
enum MapView: String, CaseIterable, Hashable {
    case Explore, Drive, Transit, Satellite
}

/// What the status bar says of the position.
enum Chip: String, CaseIterable, Hashable {
    /// The speed on the way, the accuracy at rest.
    case Auto
    case Speed, Altitude, Accuracy
}

struct Settings: Hashable, Copying {
    var theme = ThemeChoice.System

    /// The colors of the app, by the name of their theme.
    var palette = Palettes.default.id
    var units = Units.Metric
    var voice = VoiceChoice.Full
    var avoid: Set<Avoid> = []
    var base = BaseMap.Mapbox
    var view = MapView.Explore
    var buildings = true
    var mode = TravelMode.Drive
    var stayFree = true
    var technical = true

    /// Positions are recorded for the history.
    var history = false
    var historyDetail = Detail.Normal

    /// Months kept; 0: all.
    var historyKeep = 0

    /// The addresses of the places of the history are asked for.
    var historyNames = true

    /// The position stays in sight with the app closed.
    var live = false
    var chip = Chip.Auto

    /// What the people it is shared with learn besides the position.
    var shareName = ""
    var shareAddress = true
    var shareBattery = true

    /// Their picture, on the page their friends open: nowhere else does it stand for the position.
    var sharePicture = true

    /// The person's own page on the web shows where this phone is.
    var onWeb = false

    /// The map along a trip is fetched when it begins, for where there is no network.
    var keepTrips = true

    /// The last year that was not to be offered on the home card any more.
    var yearHidden = 0

    /// What their car runs on, for the CO₂ of a drive.
    var car = Emissions.Car.Combustion

    /// Up close, the map shows the places of HERE, TomTom and Esri that Mapbox does not know.
    var places = true

    /// The weather nobody asked for, on the map and where a way ends: AccuWeather is told those places, by squares of some five kilometers.
    var weather = true
}

final class SettingsStore {
    private let prefs: Prefs
    private let _state: MutableStateFlow<Settings>
    var state: StateFlow<Settings> { _state }

    init(_ prefs: Prefs) {
        self.prefs = prefs
        _state = MutableStateFlow(SettingsStore.load(prefs))
    }

    private static func load(_ prefs: Prefs) -> Settings {
        func choice<E: RawRepresentable>(_ key: String, _ otherwise: E) -> E where E.RawValue == String { prefs.getString(key, nil).flatMap(E.init(rawValue:)) ?? otherwise }
        let d = Settings()
        return Settings(
            theme: choice("theme", d.theme),
            palette: prefs.getString("palette", nil) ?? d.palette,
            units: choice("units", d.units),
            voice: choice("voice", d.voice),
            avoid: Set((prefs.getStringSet("avoid", nil) ?? []).compactMap(Avoid.init(rawValue:))),
            base: choice("base", d.base),
            view: choice("view", d.view),
            buildings: prefs.getBoolean("buildings", d.buildings),
            mode: choice("mode", d.mode),
            stayFree: prefs.getBoolean("stayFree", d.stayFree),
            technical: prefs.getBoolean("technical", d.technical),
            history: prefs.getBoolean("history", d.history),
            historyDetail: choice("historyDetail", d.historyDetail),
            historyKeep: prefs.getInt("historyKeep", d.historyKeep),
            historyNames: prefs.getBoolean("historyNames", d.historyNames),
            live: prefs.getBoolean("live", d.live),
            chip: choice("chip", d.chip),
            shareName: prefs.getString("shareName", d.shareName) ?? "",
            shareAddress: prefs.getBoolean("shareAddress", d.shareAddress),
            shareBattery: prefs.getBoolean("shareBattery", d.shareBattery),
            sharePicture: prefs.getBoolean("sharePicture", d.sharePicture),
            onWeb: prefs.getBoolean("onWeb", d.onWeb),
            keepTrips: prefs.getBoolean("keepTrips", d.keepTrips),
            yearHidden: prefs.getInt("yearHidden", d.yearHidden),
            car: choice("car", d.car),
            places: prefs.getBoolean("places", d.places),
            weather: prefs.getBoolean("weather", d.weather)
        )
    }

    func change(_ transform: (Settings) -> Settings) {
        _state.update(transform)
        let s = _state.value
        prefs.putString("theme", s.theme.rawValue)
        prefs.putString("palette", s.palette)
        prefs.putString("units", s.units.rawValue)
        prefs.putString("voice", s.voice.rawValue)
        prefs.putStringSet("avoid", Set(s.avoid.map(\.rawValue)))
        prefs.putString("base", s.base.rawValue)
        prefs.putString("view", s.view.rawValue)
        prefs.putBoolean("buildings", s.buildings)
        prefs.putBoolean("places", s.places)
        prefs.putBoolean("weather", s.weather)
        prefs.putString("mode", s.mode.rawValue)
        prefs.putBoolean("stayFree", s.stayFree)
        prefs.putBoolean("technical", s.technical)
        prefs.putBoolean("history", s.history)
        prefs.putString("historyDetail", s.historyDetail.rawValue)
        prefs.putInt("historyKeep", s.historyKeep)
        prefs.putBoolean("historyNames", s.historyNames)
        prefs.putBoolean("live", s.live)
        prefs.putString("chip", s.chip.rawValue)
        prefs.putBoolean("sharePicture", s.sharePicture)
        prefs.putString("shareName", s.shareName)
        prefs.putBoolean("shareAddress", s.shareAddress)
        prefs.putBoolean("shareBattery", s.shareBattery)
        prefs.putBoolean("onWeb", s.onWeb)
        prefs.putBoolean("keepTrips", s.keepTrips)
        prefs.putInt("yearHidden", s.yearHidden)
        prefs.putString("car", s.car.rawValue)
    }
}
