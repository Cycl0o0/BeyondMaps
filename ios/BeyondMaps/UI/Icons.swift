import SwiftUI

/// One icon: a path in a square of 256, read the first time it is drawn.
final class Icon {
    private let data: String

    /// Turned the other way where text runs from the right.
    let mirror: Bool
    private(set) lazy var path: Path = SvgPath.parse(data)

    init(_ data: String, mirror: Bool = false) {
        self.data = data
        self.mirror = mirror
    }
}

/// The app's icons, from the Phosphor set (MIT, see licenses/phosphor.txt): bold outlines for controls, solid shapes
/// for things. Their drawings, the same in every version of the app, are in Icons.generated.swift.
enum Icons {
}

/// An icon at a size, in a color; in the color of the text around it when it is given none.
struct IconView: View {
    let icon: Icon
    let size: CGFloat
    var color: Color?

    init(_ icon: Icon, _ size: CGFloat = 24, _ color: Color? = nil) {
        self.icon = icon
        self.size = size
        self.color = color
    }

    @Environment(\.tints) private var tints

    var body: some View {
        Drawing(icon: icon).fill(color ?? tints.text).frame(width: size, height: size).flipsForRightToLeftLayoutDirection(icon.mirror).accessibilityHidden(true)
    }

    private struct Drawing: Shape {
        let icon: Icon

        func path(in rect: CGRect) -> Path {
            icon.path.applying(CGAffineTransform(translationX: rect.minX, y: rect.minY).scaledBy(x: rect.width / 256, y: rect.height / 256))
        }
    }
}

extension Icons {
    static func of(_ kind: Kind) -> Icon {
        switch kind {
        case .Food: Food
        case .Cafe: Cafe
        case .Bar: Bar
        case .Bakery: Bakery
        case .Grocery: Grocery
        case .Shop: Shop
        case .Pharmacy: Pharmacy
        case .Health: Health
        case .Fuel: Fuel
        case .Charging: Charging
        case .Parking: Parking
        case .Money: Money
        case .Hotel: Hotel
        case .Culture: Culture
        case .Cinema: Cinema
        case .Park: Park
        case .Sport: Sport
        case .School: School
        case .Worship: Worship
        case .Post: Post
        case .Services: Services
        case .Rail: Rail
        case .Tram: Tram
        case .Metro: Metro
        case .Bus: Bus
        case .Ferry: Ferry
        case .Airport: Airport
        case .Place, .Address: Pin
        case .Street: Street
        case .Area: Area
        }
    }
}

extension Icons {
    static func of(_ ride: Ride) -> Icon {
        switch ride {
        case .Scooter: Scooter
        case .Moped: Moped
        case .Car: Car
        default: Bike
        }
    }

    static func of(_ sky: Sky?) -> Icon {
        switch sky {
        case .Sun: Sun
        case .Moon: Moon
        case .SunCloud: SunCloud
        case .MoonCloud: MoonCloud
        case .Cloud: Cloud
        case .Fog: Fog
        case .Rain: Weather
        case .Storm: Storm
        case .Snow: Snow
        case .Ice: Ice
        case .Wind: Wind
        case .Hot: Hot
        case .Cold: Cold
        // A picture AccuWeather never announced: a cloud, and its words beside it say the rest.
        case nil: Cloud
        }
    }

    static func of(_ mode: TravelMode) -> Icon {
        switch mode {
        case .Drive: Car
        case .Transit: Tram
        case .Walk: Walk
        case .Cycle: Bike
        }
    }
}
