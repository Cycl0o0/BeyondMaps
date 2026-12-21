import SwiftUI
import UIKit

/// The arrows of guidance, all drawn the same way: a stem from below, a bend, and a head pointing where to go. One
/// drawing serves the banner, the lanes, the steps and the notification.
enum Glyphs {
    /// Degrees to turn, clockwise from straight ahead.
    static func angle(_ modifier: String?) -> Double {
        switch modifier {
        case "slight right": 45
        case "right": 90
        case "sharp right": 135
        case "uturn": -180
        case "sharp left": -135
        case "left": -90
        case "slight left": -45
        default: 0
        }
    }

    private static func stroke(_ canvas: CGContext, _ path: CGPath, _ color: UIColor, _ width: CGFloat) {
        canvas.saveGState()
        canvas.addPath(path)
        canvas.setStrokeColor(color.cgColor)
        canvas.setLineWidth(width)
        canvas.setLineCap(.round)
        canvas.setLineJoin(.round)
        canvas.strokePath()
        canvas.restoreGState()
    }

    static func draw(_ canvas: CGContext, _ size: CGFloat, _ maneuver: Maneuver, _ color: UIColor, _ faint: UIColor? = nil) {
        let faint = faint ?? color
        let type = maneuver.type
        if type == "arrive" {
            flag(canvas, size, color)
        } else if type.hasPrefix("roundabout") || type == "rotary" || type == "exit roundabout" || type == "exit rotary" {
            roundabout(canvas, size, angle(maneuver.modifier), maneuver.exit, color, faint)
        } else if type == "fork" || type == "off ramp" || (type == "on ramp" && maneuver.modifier != "straight") {
            fork(canvas, size, angle(maneuver.modifier), color, faint)
        } else if type == "merge" {
            arrow(canvas, size, 0, color, size * 0.13, mergeFrom: angle(maneuver.modifier))
        } else {
            arrow(canvas, size, angle(maneuver.modifier), color, size * 0.13)
        }
    }

    private static func head(_ path: CGMutablePath, _ x: CGFloat, _ y: CGFloat, _ degrees: Double, _ reach: CGFloat) {
        let a = degrees * .pi / 180
        for side in [-1.0, 1.0] {
            let b = a + .pi - side * .pi / 4
            path.move(to: CGPoint(x: x, y: y))
            path.addLine(to: CGPoint(x: x + reach * CGFloat(sin(b)), y: y - reach * CGFloat(cos(b))))
        }
    }

    /// An arc of an oval: from `start` degrees, `sweep` degrees more, clockwise on the screen.
    private static func arc(_ path: CGMutablePath, _ oval: CGRect, _ start: Double, _ sweep: Double) {
        path.addRelativeArc(center: CGPoint(x: oval.midX, y: oval.midY), radius: oval.width / 2, startAngle: start * .pi / 180, delta: sweep * .pi / 180)
    }

    static func arrow(_ canvas: CGContext, _ s: CGFloat, _ degrees: Double, _ color: UIColor, _ width: CGFloat, mergeFrom: Double? = nil) {
        let path = CGMutablePath()
        if degrees == -180 {
            // Back the way one came.
            path.move(to: CGPoint(x: s * 0.70, y: s * 0.88))
            path.addLine(to: CGPoint(x: s * 0.70, y: s * 0.38))
            arc(path, CGRect(x: s * 0.30, y: s * 0.16, width: s * 0.40, height: s * 0.40), 0, -180)
            path.addLine(to: CGPoint(x: s * 0.30, y: s * 0.72))
            head(path, s * 0.30, s * 0.74, 180, s * 0.21)
            stroke(canvas, path, color, width)
            return
        }
        let a = degrees * .pi / 180
        // The stem stands away from the side one turns to, so that every arrow sits in the middle of its square.
        let x = s * (0.5 - 0.22 * CGFloat(sin(a)))
        let pivot = s * (degrees == 0 ? 0.5 : abs(degrees) < 90 ? 0.54 : abs(degrees) == 90 ? 0.40 : 0.30)
        let reach = s * (degrees == 0 ? 0.38 : 0.46)
        let ex = x + reach * CGFloat(sin(a))
        let ey = pivot - reach * CGFloat(cos(a))
        let bend = s * 0.14
        path.move(to: CGPoint(x: x, y: s * 0.88))
        if degrees == 0 {
            path.addLine(to: CGPoint(x: ex, y: ey))
        } else {
            path.addLine(to: CGPoint(x: x, y: pivot + bend))
            path.addQuadCurve(to: CGPoint(x: x + bend * CGFloat(sin(a)), y: pivot - bend * CGFloat(cos(a))), control: CGPoint(x: x, y: pivot))
            path.addLine(to: CGPoint(x: ex, y: ey))
        }
        if let mergeFrom, mergeFrom != 0 {
            let side: CGFloat = mergeFrom > 0 ? -1 : 1
            path.move(to: CGPoint(x: x + side * s * 0.26, y: s * 0.88))
            path.addQuadCurve(to: CGPoint(x: x, y: s * 0.50), control: CGPoint(x: x + side * s * 0.24, y: s * 0.62))
        }
        head(path, ex, ey, degrees, s * 0.23)
        stroke(canvas, path, color, width)
    }

    /// Two ways part: the one to take in full, the other faint.
    private static func fork(_ canvas: CGContext, _ s: CGFloat, _ degrees: Double, _ color: UIColor, _ faint: UIColor) {
        let side: CGFloat = degrees < 0 ? -1 : 1
        let straight = degrees == 0
        let other = CGMutablePath()
        other.move(to: CGPoint(x: s * 0.5, y: s * 0.60))
        other.addQuadCurve(to: CGPoint(x: s * (0.5 - side * 0.24), y: s * 0.20), control: CGPoint(x: s * 0.5, y: s * 0.44))
        stroke(canvas, other, faint, s * 0.10)
        let path = CGMutablePath()
        path.move(to: CGPoint(x: s * 0.5, y: s * 0.88))
        path.addLine(to: CGPoint(x: s * 0.5, y: s * 0.60))
        if straight { path.addLine(to: CGPoint(x: s * 0.5, y: s * 0.14)) } else { path.addQuadCurve(to: CGPoint(x: s * (0.5 + side * 0.26), y: s * 0.18), control: CGPoint(x: s * 0.5, y: s * 0.44)) }
        if straight { head(path, s * 0.5, s * 0.14, 0, s * 0.23) } else { head(path, s * (0.5 + side * 0.26), s * 0.18, Double(side) * 42, s * 0.23) }
        stroke(canvas, path, color, s * 0.13)
    }

    private static func roundabout(_ canvas: CGContext, _ s: CGFloat, _ degrees: Double, _ exit: Int?, _ color: UIColor, _ faint: UIColor) {
        let c = s * 0.5
        let r = s * 0.21
        stroke(canvas, CGPath(ellipseIn: CGRect(x: c - r, y: s * 0.46 - r, width: 2 * r, height: 2 * r), transform: nil), faint, s * 0.10)
        // Driven anticlockwise from the bottom to the exit, as where one drives on the right.
        let out = degrees == -180 ? -165 : degrees
        let turn = 180 - out
        let sweep = -(turn <= 20 ? turn + 360 : turn)
        let path = CGMutablePath()
        path.move(to: CGPoint(x: c, y: s * 0.92))
        path.addLine(to: CGPoint(x: c, y: s * 0.46 + r))
        arc(path, CGRect(x: c - r, y: s * 0.46 - r, width: 2 * r, height: 2 * r), 90, sweep)
        let a = out * .pi / 180
        let x = c + s * 0.42 * CGFloat(sin(a))
        let y = s * 0.46 - s * 0.42 * CGFloat(cos(a))
        path.addLine(to: CGPoint(x: x, y: y))
        head(path, x, y, out, s * 0.18)
        stroke(canvas, path, color, s * 0.11)
        if let exit, (1...9).contains(exit) {
            let text = NSAttributedString(string: "\(exit)", attributes: [.font: UIFont.boldSystemFont(ofSize: s * 0.24), .foregroundColor: color])
            let box = text.size()
            UIGraphicsPushContext(canvas)
            text.draw(at: CGPoint(x: c - box.width / 2, y: s * 0.46 - box.height / 2))
            UIGraphicsPopContext()
        }
    }

    /// The end of the way: a flag on its pole.
    private static func flag(_ canvas: CGContext, _ s: CGFloat, _ color: UIColor) {
        let pole = CGMutablePath()
        pole.move(to: CGPoint(x: s * 0.28, y: s * 0.14))
        pole.addLine(to: CGPoint(x: s * 0.28, y: s * 0.90))
        stroke(canvas, pole, color, s * 0.11)
        let path = CGMutablePath()
        path.move(to: CGPoint(x: s * 0.28, y: s * 0.14))
        path.addLine(to: CGPoint(x: s * 0.84, y: s * 0.14))
        path.addLine(to: CGPoint(x: s * 0.70, y: s * 0.34))
        path.addLine(to: CGPoint(x: s * 0.84, y: s * 0.54))
        path.addLine(to: CGPoint(x: s * 0.28, y: s * 0.54))
        path.closeSubpath()
        canvas.saveGState()
        canvas.addPath(path)
        canvas.setFillColor(color.cgColor)
        canvas.fillPath()
        canvas.restoreGState()
    }

    static func image(_ maneuver: Maneuver, _ size: CGFloat, _ color: UIColor, _ faint: UIColor? = nil) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { draw($0.cgContext, size, maneuver, color, faint) }
    }
}

struct ManeuverGlyph: View {
    let maneuver: Maneuver
    let color: Color
    var faint: Color?

    var body: some View {
        Canvas { context, size in
            let ink = UIColor(color)
            let pale = UIColor(faint ?? color.opacity(0.38))
            context.withCGContext { Glyphs.draw($0, min(size.width, size.height), maneuver, ink, pale) }
        }
    }
}

/// A lane: the ways it leads, the one to follow in full.
struct LaneGlyph: View {
    let lane: Lane
    let on: Color
    let off: Color

    var body: some View {
        Canvas { context, size in
            let s = min(size.width, size.height)
            let ways = lane.indications.isEmpty ? ["straight"] : lane.indications
            context.withCGContext { canvas in
                for way in ways where way != lane.use { Glyphs.arrow(canvas, s, Glyphs.angle(way), UIColor(off), s * 0.11) }
                if let use = lane.use { Glyphs.arrow(canvas, s, Glyphs.angle(use), UIColor(on), s * 0.13) }
            }
        }
    }
}
