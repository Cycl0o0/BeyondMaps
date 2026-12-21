import UIKit

extension UIColor {
    convenience init(_ rgb: RGB, alpha: Double = 1) {
        self.init(red: CGFloat((rgb >> 16) & 0xFF) / 255, green: CGFloat((rgb >> 8) & 0xFF) / 255, blue: CGFloat(rgb & 0xFF) / 255, alpha: CGFloat(alpha))
    }
}

/// The marks drawn on the map, as pictures.
enum Markers {
    /// The red ring of a speed limit and the red of going over it, which are no theme's to change.
    static let SIGN: RGB = 0xD8232A
    static let OVER: RGB = 0xB3261E

    /// How a place is marked. Its colors are those of the theme: the accent, the signal, and the dark for work.
    enum Look: String {
        /// A result.
        case Found

        /// A place the person keeps.
        case Kept
        case Home
        case Work

        /// Where the car was left.
        case Parked

        func ground(_ s: Shades) -> RGB {
            switch self {
            case .Found, .Home: s.action
            case .Work: INK
            case .Kept, .Parked: s.go
            }
        }

        func ink(_ s: Shades) -> RGB {
            switch self {
            case .Found, .Home: s.onAction
            case .Work: s.go
            case .Kept, .Parked: s.onGo
            }
        }
    }

    private static func draw(_ size: CGSize, _ paint: (CGContext) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat.preferred()
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { paint($0.cgContext) }
    }

    private static func glyph(_ c: CGContext, _ icon: Icon, _ cx: CGFloat, _ cy: CGFloat, _ size: CGFloat, _ color: RGB) {
        let scale = size / 256
        let path = icon.path.applying(CGAffineTransform(translationX: cx - size / 2, y: cy - size / 2).scaledBy(x: scale, y: scale))
        c.addPath(path.cgPath)
        c.setFillColor(UIColor(color).cgColor)
        c.fillPath()
    }

    /// An icon alone.
    static func glyph(_ icon: Icon, _ size: CGFloat, _ color: RGB) -> UIImage { draw(CGSize(width: size, height: size)) { glyph($0, icon, size / 2, size / 2, size, color) } }

    /// A balloon standing on its point. `chosen` is larger.
    static func balloon(_ icon: Icon, _ look: Look, _ shades: Shades, _ chosen: Bool) -> UIImage {
        let r: CGFloat = chosen ? 25 : 15
        let edge: CGFloat = 2.2
        let tail: CGFloat = chosen ? 10 : 6
        let blur: CGFloat = 3
        let w = (2 * (r + edge + blur)).rounded(.down)
        let h = (2 * (r + edge) + tail + 2 * blur).rounded(.down)
        let c = w / 2
        let cy = blur + edge + r
        func shape(_ radius: CGFloat, _ tip: CGFloat) -> CGPath {
            let p = CGMutablePath()
            p.addEllipse(in: CGRect(x: c - radius, y: cy - radius, width: 2 * radius, height: 2 * radius))
            let point = CGMutablePath()
            point.move(to: CGPoint(x: c - radius * 0.46, y: cy + radius * 0.82))
            point.addQuadCurve(to: CGPoint(x: c, y: cy + radius + tip), control: CGPoint(x: c - radius * 0.1, y: cy + radius * 1.05))
            point.addQuadCurve(to: CGPoint(x: c + radius * 0.46, y: cy + radius * 0.82), control: CGPoint(x: c + radius * 0.1, y: cy + radius * 1.05))
            point.closeSubpath()
            return p.union(point)
        }
        return draw(CGSize(width: w, height: h)) { g in
            let outer = shape(r + edge, tail)
            g.saveGState()
            g.setShadow(offset: .zero, blur: blur * 2, color: UIColor(red: 0, green: 0, blue: 0, alpha: 0x59 / 255.0).cgColor)
            g.addPath(outer)
            g.setFillColor(UIColor(WHITE).cgColor)
            g.fillPath()
            g.restoreGState()
            g.addPath(outer)
            g.setFillColor(UIColor(WHITE).cgColor)
            g.fillPath()
            g.addPath(shape(r, tail * 0.55))
            g.setFillColor(UIColor(look.ground(shades)).cgColor)
            g.fillPath()
            glyph(g, icon, c, cy, r * 1.12, look.ink(shades))
        }
    }

    /// A disc lying on the map: saved places from afar, stops, the ends of a route.
    static func disc(_ icon: Icon?, _ ground: RGB, _ ink: RGB, _ radius: CGFloat, edge: RGB? = WHITE) -> UIImage {
        let r = radius
        let rim: CGFloat = 2
        let s = (2 * (r + rim + 1)).rounded(.down)
        return draw(CGSize(width: s, height: s)) { g in
            let c = s / 2
            if let edge {
                g.setFillColor(UIColor(edge).cgColor)
                g.fillEllipse(in: CGRect(x: c - r - rim, y: c - r - rim, width: 2 * (r + rim), height: 2 * (r + rim)))
            }
            g.setFillColor(UIColor(ground).cgColor)
            g.fillEllipse(in: CGRect(x: c - r, y: c - r, width: 2 * r, height: 2 * r))
            if let icon { glyph(g, icon, c, c, r * 1.2, ink) }
        }
    }

    /// The way one is heading, on a disc; degrees from north.
    static func heading(_ course: Double, _ shades: Shades, _ radius: CGFloat) -> UIImage {
        let base = disc(nil, shades.action, shades.onAction, radius, edge: nil)
        return draw(base.size) { g in
            base.draw(at: .zero)
            let c = base.size.width / 2
            let d = radius / 17
            g.translateBy(x: c, y: c)
            g.rotate(by: course * .pi / 180)
            g.move(to: CGPoint(x: 0, y: -9.5 * d))
            g.addLine(to: CGPoint(x: 7.5 * d, y: 7.5 * d))
            g.addQuadCurve(to: CGPoint(x: -7.5 * d, y: 7.5 * d), control: CGPoint(x: 0, y: 3 * d))
            g.closePath()
            g.setFillColor(UIColor(shades.onAction).cgColor)
            g.fillPath()
        }
    }

    /// The puck asks for a shadow; ours is in its own drawing.
    static let nothing: UIImage = draw(CGSize(width: 1, height: 1)) { _ in }

    /// The phone's own position, and the cone showing where it points, in the `tone` the theme gives them.
    static func puck(_ tone: RGB) -> UIImage {
        draw(CGSize(width: 26, height: 26)) { g in
            let c: CGFloat = 13
            g.saveGState()
            g.setShadow(offset: .zero, blur: 3, color: UIColor(red: 0, green: 0, blue: 0, alpha: 0x40 / 255.0).cgColor)
            g.setFillColor(UIColor(WHITE).cgColor)
            g.fillEllipse(in: CGRect(x: c - 10.5, y: c - 10.5, width: 21, height: 21))
            g.restoreGState()
            g.setFillColor(UIColor(tone).cgColor)
            g.fillEllipse(in: CGRect(x: c - 7.5, y: c - 7.5, width: 15, height: 15))
        }
    }

    static func cone(_ tone: RGB) -> UIImage {
        draw(CGSize(width: 92, height: 92)) { g in
            let c: CGFloat = 46
            let wedge = CGMutablePath()
            wedge.move(to: CGPoint(x: c, y: c))
            wedge.addArc(center: CGPoint(x: c, y: c), radius: c, startAngle: -122 * .pi / 180, endAngle: -58 * .pi / 180, clockwise: false)
            wedge.closeSubpath()
            g.addPath(wedge)
            g.clip()
            let colors = [UIColor(tone, alpha: 0.6).cgColor, UIColor(tone, alpha: 0.4).cgColor, UIColor(tone, alpha: 0).cgColor] as CFArray
            let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0.2, 0.5, 1])!
            g.drawRadialGradient(gradient, startCenter: CGPoint(x: c, y: c), startRadius: 0, endCenter: CGPoint(x: c, y: c), endRadius: c, options: [.drawsBeforeStartLocation])
        }
    }

    /// The arrow of guidance: the color of the position on a white disc, seen from a distance.
    static func arrow(_ tone: RGB) -> UIImage {
        draw(CGSize(width: 62, height: 62)) { g in
            let c: CGFloat = 31
            g.saveGState()
            g.setShadow(offset: CGSize(width: 0, height: 1), blur: 6, color: UIColor(red: 0, green: 0, blue: 0, alpha: 0x66 / 255.0).cgColor)
            g.setFillColor(UIColor(WHITE).cgColor)
            g.fillEllipse(in: CGRect(x: c - 26, y: c - 26, width: 52, height: 52))
            g.restoreGState()
            g.move(to: CGPoint(x: c, y: c - 19))
            g.addLine(to: CGPoint(x: c + 14, y: c + 14))
            g.addQuadCurve(to: CGPoint(x: c - 14, y: c + 14), control: CGPoint(x: c, y: c + 5))
            g.closePath()
            g.setFillColor(UIColor(tone).cgColor)
            g.setStrokeColor(UIColor(tone).cgColor)
            g.setLineWidth(3)
            g.setLineJoin(.round)
            g.drawPath(using: .fillStroke)
        }
    }

    /// The head of the white arrow drawn over a maneuver.
    static func arrowHead() -> UIImage {
        draw(CGSize(width: 26, height: 26)) { g in
            let c: CGFloat = 13
            g.move(to: CGPoint(x: c, y: 2))
            g.addLine(to: CGPoint(x: c + 11, y: 20))
            g.addLine(to: CGPoint(x: c - 11, y: 20))
            g.closePath()
            g.setFillColor(UIColor(WHITE).cgColor)
            g.setStrokeColor(UIColor(WHITE).cgColor)
            g.setLineWidth(3)
            g.setLineJoin(.round)
            g.drawPath(using: .fillStroke)
        }
    }

    /// A line as on the boards of the app: its name on its own color, with a white edge to stand out on the map.
    static func badge(_ name: String, _ ground: RGB, _ ink: RGB, edge: RGB? = nil) -> UIImage {
        let font = UIFont.boldSystemFont(ofSize: 13)
        let text = NSAttributedString(string: name, attributes: [.font: font, .foregroundColor: UIColor(ink)])
        let rim: CGFloat = edge != nil ? 2 : 0
        let h = 22 + 2 * rim
        let w = max(h, text.size().width + 14 + 2 * rim).rounded(.down)
        return draw(CGSize(width: w, height: h)) { g in
            if let edge {
                g.addPath(CGPath(roundedRect: CGRect(x: 0, y: 0, width: w, height: h), cornerWidth: 7, cornerHeight: 7, transform: nil))
                g.setFillColor(UIColor(edge).cgColor)
                g.fillPath()
            }
            g.addPath(CGPath(roundedRect: CGRect(x: rim, y: rim, width: w - 2 * rim, height: h - 2 * rim), cornerWidth: 6, cornerHeight: 6, transform: nil))
            g.setFillColor(UIColor(ground).cgColor)
            g.fillPath()
            let size = text.size()
            text.draw(at: CGPoint(x: (w - size.width) / 2, y: (h - size.height) / 2))
        }
    }

    /// The point of a vehicle, which way it goes: turned with it, in front of its badge.
    static func nose(_ ink: RGB) -> UIImage {
        draw(CGSize(width: 14, height: 10)) { g in
            g.move(to: CGPoint(x: 7, y: 1))
            g.addLine(to: CGPoint(x: 13, y: 9))
            g.addLine(to: CGPoint(x: 1, y: 9))
            g.closePath()
            g.setFillColor(UIColor(ink).cgColor)
            g.setStrokeColor(UIColor(ink).cgColor)
            g.setLineWidth(1.5)
            g.setLineJoin(.round)
            g.drawPath(using: .fillStroke)
        }
    }

    static func name(_ kind: Kind, _ look: Look, _ chosen: Bool) -> String { "pin-\(kind)-\(look)-\(chosen)" }

    static func icon(_ kind: Kind, _ look: Look) -> Icon {
        switch look {
        case .Home: Icons.Home
        case .Work: Icons.Work
        case .Parked: Icons.Parking
        case .Kept: kind == .Place || kind.isAddress ? Icons.Star : Icons.of(kind)
        case .Found: Icons.of(kind)
        }
    }

    static func incident(_ kind: String) -> Icon {
        switch kind {
        case "accident", "brokenDownVehicle", "disabled_vehicle": Icons.Crash
        case "roadWorks", "construction": Icons.Roadworks
        case "roadClosed", "laneClosed", "road_closure", "lane_restriction", "road_hazard": Icons.Closed
        case "jam", "congestion": Icons.Traffic
        case "fog", "rain", "ice", "wind", "flooding", "weather": Icons.Weather
        default: Icons.WarningFill
        }
    }
}
