import Foundation

// What Topo may ask the app, as xAI is told it, and the little it is told of the weather.

/// What the assistant may ask the app. `private`: it reads the history, which the person allows each conversation.
struct Tool {
    let name: String
    let description: String
    let parameters: JSON
    let `private`: Bool

    init(_ name: String, _ description: String, _ parameters: JSON, private: Bool = false) {
        self.name = name
        self.description = description
        self.parameters = parameters
        self.private = `private`
    }
}

protocol Plain {
    var json: JSON { get }
}

extension String: Plain { var json: JSON { JSON(self) } }
extension Int: Plain { var json: JSON { JSON(self) } }
extension Double: Plain { var json: JSON { JSON(self) } }
extension Bool: Plain { var json: JSON { JSON(self) } }
extension JSON: Plain { var json: JSON { self } }
extension Array: Plain where Element: Plain { var json: JSON { JSON(map(\.json)) } }

func o(_ pairs: (String, Plain?)...) -> JSON { JSON(pairs.compactMap { key, value in value.map { (key, $0.json) } }) }

func fields<T: Plain>(_ pairs: [(String, T)]) -> JSON { JSON(pairs.map { ($0.0, $0.1.json) }) }

private func text(_ description: String, _ `enum`: [String]? = nil) -> JSON { o(("type", "string"), ("description", description), ("enum", `enum`)) }
private func number(_ description: String) -> JSON { o(("type", "integer"), ("description", description)) }
private func yes(_ description: String) -> JSON { o(("type", "boolean"), ("description", description)) }
private func schema(_ properties: (String, JSON)..., required: [String] = []) -> JSON { o(("type", "object"), ("properties", JSON(properties)), ("required", required)) }

private let PLACE = "A place: \"here\" (where the person is), \"map\" (the middle of what the map shows), \"home\", \"work\", the name of a saved place, a name or an address, \"lat,lon\", or \"#n\" for the n-th place of the last search."

let TOOLS = [
    Tool("map_context", "What the person is looking at: the middle and scale of the map, its view and provider, and the place, route, stop or vehicle open in the app. Call it when they say \"this\", \"here on the map\", \"ce lieu\", \"cet itinéraire\". It gives coordinates, not what is there: for that, call what_is_here or address with \"map\".", schema()),
    Tool("where_am_i", "Where the person is: position, accuracy, speed, heading, altitude, and the address as each map service (HERE, TomTom, Mapbox, Esri) gives it.", schema()),
    Tool("address", "The address of a point as each map service (HERE, TomTom, Mapbox, Esri) gives it, and whether they agree.", schema(("place", text(PLACE)), required: ["place"])),
    Tool("what_is_here", "What is at and around a point in the map data of Mapbox, HERE, TomTom and Esri: points of interest, roads, buildings, water, nature, with distances; the elevation by each service; coordinates in DMS, UTM, Lambert-93 and Plus Code; sunrise and sunset.", schema(("place", text(PLACE)), required: ["place"])),
    Tool("search_places", "Search places (businesses, landmarks, addresses) in HERE, TomTom, Mapbox and Esri at once. Results are shown on the map and as rows; later tools can name them #1, #2…", schema(("query", text("What to look for: a name, a kind of place or an address.")), ("near", text("\(PLACE) Default: here, or the map.")), ("open_now", yes("Only places open now.")), required: ["query"])),
    Tool("place_details", "Everything the services know of one place: address, opening hours and whether it is open, phone, website, rating, price, and which services know it.", schema(("place", text(PLACE)), required: ["place"])),
    Tool("directions", "Routes between two places from every service (Mapbox, HERE, TomTom, Esri, Valhalla; Transitous and HERE by public transport), the same way once with the time each service gives it: by car with traffic and tolls; by public transport with lines, departures, delays and disruptions; on foot; by bike. Each with duration, distance, arrival and CO2e (ADEME). Finding on the map.", schema(("to", text(PLACE)), ("from", text("\(PLACE) Default: here.")), ("mode", text("How to go.", ["drive", "transit", "walk", "cycle"])), ("leave_at", text("Leave at this local time, as 2026-12-18T08:30.")), ("arrive_by", text("Arrive before this local time, as 2026-12-18T08:30.")), required: ["to", "mode"])),
    Tool("departures", "The next departures of public transport at a stop or around a place, by line, with real-time delays and the network's disruption messages (Transitous).", schema(("at", text("A stop's name, or \(PLACE)")), required: ["at"])),
    Tool("shared_vehicles", "Shared bikes, scooters, mopeds and cars, at stations and in the street, within 500 m of a place (the operators' feeds through Transitous). Finding on the map.", schema(("near", text("\(PLACE) Default: here.")))),
    Tool("traffic", "Traffic incidents (accidents, roadworks, closures, jams) within about 5 km of a place (TomTom).", schema(("near", text("\(PLACE) Default: here.")))),
    Tool("reach", "How far one gets from a place in a number of minutes, by car, on foot, by bike or by public transport; shown on the map.", schema(("from", text("\(PLACE) Default: here.")), ("minutes", number("From 5 to 60.")), ("mode", text("How to go.", ["drive", "transit", "walk", "cycle"])), required: ["minutes", "mode"])),
    Tool("saved_places", "The person's saved places: home, work, favourites, and where the car is parked.", schema()),
    Tool("history_day", "What the person did on a day, from their location history: places with times, trips with mode, distance and line. Needs their permission.", schema(("date", text("The day, as 2026-12-18.")), required: ["date"]), private: true),
    Tool("year_summary", "The person's year from their location history: distances and hours by way of going, places, towns, lines, records, habits. Needs their permission.", schema(("year", number("The year."))), private: true),
    Tool("weather", "Shows the person the weather of a place, from AccuWeather, in the app: what it is like now, with a row that opens the next hours and days. You are not told its figures: AccuWeather's terms keep them from AI models. Call it for any question about the weather, rain, wind, temperature or what to wear.", schema(("place", text("\(PLACE) Default: here.")))),
    Tool("show_on_map", "Move the map to a place.", schema(("place", text(PLACE)), ("zoom", number("From 3 (a country) to 18 (a building). Default 16."))), private: false),
]

/// All the assistant learns of a weather it asked for: that the person sees it. It takes the name the app had for the
/// place and nothing of AccuWeather's, whose terms keep its data, and what is drawn from it, from any AI model.
func skyShown(_ asked: String?) -> JSON {
    o(
        ("shown", true), ("place", asked ?? "the point asked for"),
        ("note", "The weather of this place is on the person's screen, with a row that opens the hours and days to come. Its figures were not given to you: do not state or guess them.")
    )
}

let SCHEMAS = JSON(TOOLS.map { o(("type", "function"), ("name", $0.name), ("description", $0.description), ("parameters", $0.parameters)) })
