/// A color as flags specify them, `0xRRGGBB`.
typealias RGB = UInt32

/// The dark and the white of every theme: its text and its card, one way round by day and the other by night.
let INK: RGB = 0x2C2C2C
let WHITE: RGB = 0xFFFFFF

/// A theme, from the little it is given: the color of what can be tapped, the color of what to do now, and a stripe for
/// each of the four map services. All the other colors are worked out from these by the Android build (`:palette`),
/// which records them for the other versions: here they are read as they were recorded.
struct Palette: Hashable {
    let id: String

    /// What can be tapped, and what the app draws on the map: the way, the position.
    let accent: RGB

    /// What to do now: the button that starts a trip, the next turn.
    let signal: RGB

    /// The flag as it is flown, from the top; a plain theme has none.
    let flag: [RGB]

    /// The ring on the field of a flag that has one.
    let ring: RGB?
    let day: Shades
    let night: Shades

    var plain: Bool { flag.isEmpty }

    func shades(_ dark: Bool) -> Shades { dark ? night : day }

    static func == (a: Palette, b: Palette) -> Bool { a.id == b.id }

    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// The colors of a theme at work, by day or by night.
struct Shades: Hashable {
    /// The theme they are of, by its name.
    let palette: String
    let dark: Bool

    /// The card over the map, the ground of what lies in it, its lines, its text and its quiet text.
    let card, fill, line, text, soft: RGB

    /// The accent as text and icons, as a ground with what is written on it, and as a mark.
    let tint, action, onAction, mark: RGB

    /// The dark as a ground on the card, which is dark itself at night.
    let black: RGB

    /// The signal as a ground, what is written on it, and what is drawn on the dark.
    let go, onGo, onBlack: RGB

    /// The other color of the theme, and what is written on it.
    let other, onOther: RGB

    /// Open, closed, running late: the same in every theme, which is how they are known.
    let open, closed, late: RGB

    /// Under what lies on the map at night.
    let deep: RGB

    /// What is there but cannot be had now.
    let absent: RGB

    /// One for each map service, in their order.
    let stripes: [RGB]
    let map: MapShades

    static func == (a: Shades, b: Shades) -> Bool { a.palette == b.palette && a.dark == b.dark }

    func hash(into hasher: inout Hasher) {
        hasher.combine(palette)
        hasher.combine(dark)
    }
}

/// What the map is drawn in: Mapbox Standard is told its grounds, and the app's own layers take the rest.
struct MapShades {
    let land, water, roads, motorways, trunks, chosen, chosenBuilding, puck: RGB
    let route, routeEdge, otherRoute, otherEdge: RGB

    /// How far one gets, from the nearest ring to the farthest.
    let reach: [RGB]
    let reachEdge: RGB

    /// The inside of a building, from its ground to its walls.
    let inside: [RGB]
    let insideText, label, quiet, halo, gap, closed, network: RGB

    /// What Mapbox Standard is told for the night alone.
    let night: Night?
}

/// The night of Mapbox Standard, in the words of its style.
struct Night {
    let greenspace, commercial, education, medical, industrial, buildings, flat, ambient, sun, fog, haze, space: String
}

enum Palettes {
    static let `default`: Palette = of(defaultId)

    static func of(_ id: String?) -> Palette { all.first { $0.id == id } ?? all.first { $0.id == defaultId }! }
}
