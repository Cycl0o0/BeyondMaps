import SwiftUI
import UIKit

extension Color {
    init(_ rgb: RGB, alpha: Double = 1) {
        self.init(.sRGB, red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255, opacity: alpha)
    }
}

/// The dark and the white of every theme: its text and its card, one way round by day and the other by night.
let Ink = Color(INK)
let Paper = Color(WHITE)

/// The red ring of a speed limit and the red of going over it, which are no theme's to change.
let SignRed = Color(0xD8232A)
let OverRed = Color(0xB3261E)

/// The colors of a theme at work, by day or by night. The Android build works them out and records them (`:palette`).
struct Tints: Equatable {
    let shades: Shades

    var dark: Bool { shades.dark }

    /// The card over the map.
    var card: Color { Color(shades.card) }

    /// The ground of fields, quiet buttons and groups inside the card.
    var fill: Color { Color(shades.fill) }
    var line: Color { Color(shades.line) }
    var text: Color { Color(shades.text) }
    var soft: Color { Color(shades.soft) }

    /// The accent as text and icons: what can be tapped.
    var tint: Color { Color(shades.tint) }

    /// The accent as a ground, and what is written on it.
    var action: Color { Color(shades.action) }
    var onAction: Color { Color(shades.onAction) }
    var open: Color { Color(shades.open) }
    var closed: Color { Color(shades.closed) }
    var late: Color { Color(shades.late) }

    /// The accent as a mark: bars, curves, dots.
    var mark: Color { Color(shades.mark) }

    /// The dark as a ground on the card, which is dark itself at night, and what is drawn on it.
    var black: Color { Color(shades.black) }
    var onBlack: Color { Color(shades.onBlack) }

    /// The signal as a ground, and what is written on it. It is a mark on the dark too, never text on white.
    var go: Color { Color(shades.go) }
    var onGo: Color { Color(shades.onGo) }

    /// The other color of the theme: rides and walks beside places, and a line whose network gives it none.
    var other: Color { Color(shades.other) }
    var onOther: Color { Color(shades.onOther) }

    /// What is there but cannot be had now, or was not recorded.
    var absent: Color { Color(shades.absent) }

    /// One for each map service, in their order.
    var stripes: [Color] { shades.stripes.map { Color($0) } }

    /// The theme's colors of the night, whatever the hour: guidance is drawn on the dark by day too.
    var night: Tints { Tints(shades: Palettes.of(shades.palette).night) }
}

private struct TintsKey: EnvironmentKey {
    static let defaultValue = Tints(shades: Palettes.default.day)
}

extension EnvironmentValues {
    var tints: Tints {
        get { self[TintsKey.self] }
        set { self[TintsKey.self] = newValue }
    }
}

/// One size of text: Bricolage Grotesque, with its optical size set for where it is used, open in small text and tight
/// in large numbers.
struct TextStyle {
    let size: CGFloat
    let line: CGFloat
    let weight: CGFloat
    let optical: CGFloat

    /// Between letters, in parts of the size.
    var spacing: CGFloat = 0
    var tabular = false

    func sized(_ size: CGFloat) -> TextStyle { TextStyle(size: size, line: line, weight: weight, optical: optical, spacing: spacing, tabular: tabular) }
    func lined(_ line: CGFloat) -> TextStyle { TextStyle(size: size, line: line, weight: weight, optical: optical, spacing: spacing, tabular: tabular) }
    func weighing(_ weight: CGFloat) -> TextStyle { TextStyle(size: size, line: line, weight: weight, optical: optical, spacing: spacing, tabular: tabular) }
    func spaced(_ spacing: CGFloat) -> TextStyle { TextStyle(size: size, line: line, weight: weight, optical: optical, spacing: spacing, tabular: tabular) }

    /// Figures all as wide, so that a number changing does not move the others.
    func tabulated() -> TextStyle { TextStyle(size: size, line: line, weight: weight, optical: optical, spacing: spacing, tabular: true) }

    /// The font as UIKit makes it, at a size that follows the size of text the person chose for the system.
    func font(scale: CGFloat = 1) -> UIFont {
        let key = "\(size * scale)/\(weight)/\(optical)/\(tabular)"
        if let made = TextStyle.made[key] { return made }
        var attributes: [UIFontDescriptor.AttributeName: Any] = [
            .name: TextStyle.family,
            kCTFontVariationAttribute as UIFontDescriptor.AttributeName: [TextStyle.axis("wght"): weight, TextStyle.axis("opsz"): optical, TextStyle.axis("wdth"): 100],
        ]
        if tabular {
            attributes[.featureSettings] = [[UIFontDescriptor.FeatureKey.type: kNumberSpacingType, UIFontDescriptor.FeatureKey.selector: kMonospacedNumbersSelector]]
        }
        let font = UIFont(descriptor: UIFontDescriptor(fontAttributes: attributes), size: size * scale)
        TextStyle.made[key] = font
        return font
    }

    private static let family = "Bricolage Grotesque"
    private static var made = [String: UIFont]()

    /// The number a font knows one of its axes by: the four letters of its name.
    private static func axis(_ tag: String) -> NSNumber { NSNumber(value: tag.utf8.reduce(UInt32(0)) { $0 << 8 | UInt32($1) }) }
}

extension TextStyle {
    /// The font at the size of text the person chose: for a part of a text set in another style.
    func font(_ chosen: DynamicTypeSize) -> Font {
        Font(font(scale: UIFontMetrics.default.scaledValue(for: 100, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(chosen))) / 100))
    }
}

private let Normal: CGFloat = 400, Medium: CGFloat = 500, SemiBold: CGFloat = 600, Bold: CGFloat = 700

/// The optical sizes the font is set at.
private let Small: CGFloat = 14, Title: CGFloat = 24, Display: CGFloat = 48, Poster: CGFloat = 96

/// The sizes of text in the app.
enum Type {
    /// The figure of a page of the year, set to its width.
    static let giant = TextStyle(size: 156, line: 156, weight: Bold, optical: Poster, spacing: -0.04, tabular: true)

    /// What such a figure is, in a sentence.
    static let tale = TextStyle(size: 26, line: 32, weight: SemiBold, optical: Title, spacing: -0.01)

    /// The distance to the next maneuver.
    static let huge = TextStyle(size: 50, line: 50, weight: Bold, optical: Display, spacing: -0.03, tabular: true)

    /// The time of a route, the time of arrival.
    static let number = TextStyle(size: 32, line: 36, weight: Bold, optical: Display, spacing: -0.02, tabular: true)

    /// The name of a place, the title of a panel.
    static let title = TextStyle(size: 27, line: 31, weight: Bold, optical: Title, spacing: -0.015)
    static let heading = TextStyle(size: 20, line: 25, weight: Bold, optical: Title, spacing: -0.01)

    /// Minutes in a list.
    static let minutes = TextStyle(size: 23, line: 27, weight: Bold, optical: Title, spacing: -0.01, tabular: true)
    static let row = TextStyle(size: 17, line: 22, weight: Medium, optical: Small)
    static let strong = TextStyle(size: 17, line: 22, weight: Bold, optical: Small)
    static let body = TextStyle(size: 16, line: 23, weight: Normal, optical: Small)
    static let small = TextStyle(size: 14, line: 19, weight: Normal, optical: Small)
    static let label = TextStyle(size: 14, line: 18, weight: SemiBold, optical: Small)
    static let figures = TextStyle(size: 15, line: 20, weight: Medium, optical: Small, tabular: true)
}

private struct Styled: ViewModifier {
    let style: TextStyle
    /// Whether the line is as high as the style says: not for all the screen at once, which it would move off its edges.
    var padded = true
    @Environment(\.dynamicTypeSize) private var chosen

    func body(content: Content) -> some View {
        // As the system's text grows, so does this one, and its line with it.
        let scale = UIFontMetrics.default.scaledValue(for: 100, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(chosen))) / 100
        let font = style.font(scale: scale)
        let extra = max(0, style.line * scale - font.lineHeight)
        // The line is as high as the style says, with its text in the middle of it.
        content.font(Font(font)).kerning(style.spacing * style.size * scale).lineSpacing(extra).padding(.vertical, padded ? extra / 2 : 0)
    }
}

extension View {
    /// Text in one of the app's sizes.
    func style(_ style: TextStyle) -> some View { modifier(Styled(style: style)) }
}

/// How round things are.
enum Corners {
    static let card: CGFloat = 32
    static let group: CGFloat = 22
    static let button: CGFloat = 18
    static let badge: CGFloat = 8
}

extension Shape where Self == RoundedRectangle {
    static var card: RoundedRectangle { RoundedRectangle(cornerRadius: Corners.card) }
    static var group: RoundedRectangle { RoundedRectangle(cornerRadius: Corners.group) }
    static var button: RoundedRectangle { RoundedRectangle(cornerRadius: Corners.button) }
    static var badge: RoundedRectangle { RoundedRectangle(cornerRadius: Corners.badge) }
}

/// A theme over what it holds: its colors, the color and the size of plain text.
struct BeyondTheme<Content: View>: View {
    let tints: Tints
    @ViewBuilder let content: () -> Content

    init(_ palette: Palette, dark: Bool, @ViewBuilder content: @escaping () -> Content) {
        tints = Tints(shades: palette.shades(dark))
        self.content = content
    }

    init(_ tints: Tints, @ViewBuilder content: @escaping () -> Content) {
        self.tints = tints
        self.content = content
    }

    var body: some View {
        content()
            .environment(\.tints, tints)
            .environment(\.colorScheme, tints.dark ? .dark : .light)
            .foregroundStyle(tints.text)
            .modifier(Styled(style: Type.body, padded: false))
            .tint(tints.tint)
    }
}
