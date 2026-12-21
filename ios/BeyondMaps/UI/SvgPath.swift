import SwiftUI

/// Reads the path of an SVG drawing: its letters and numbers, as the Phosphor icons are written.
enum SvgPath {
    static func parse(_ data: String) -> Path {
        var reader = Reader(Array(data.utf8))
        var path = Path()
        var at = CGPoint.zero
        var start = CGPoint.zero
        /// The last handle of a curve, which a smooth one carries on from.
        var handle: CGPoint?
        var command: UInt8 = 0
        while let next = reader.command(or: command) {
            command = next
            let relative = next >= 97
            func point() -> CGPoint {
                let x = reader.number(), y = reader.number()
                return relative ? CGPoint(x: at.x + x, y: at.y + y) : CGPoint(x: x, y: y)
            }
            var kept: CGPoint?
            switch next | 0x20 {
            case 109: // m
                at = point()
                start = at
                path.move(to: at)
                // What follows a move without a letter is a line.
                command = relative ? 108 : 76
            case 108: // l
                at = point()
                path.addLine(to: at)
            case 104: // h
                let x = reader.number()
                at.x = relative ? at.x + x : x
                path.addLine(to: at)
            case 118: // v
                let y = reader.number()
                at.y = relative ? at.y + y : y
                path.addLine(to: at)
            case 99: // c
                let a = point(), b = point(), end = point()
                path.addCurve(to: end, control1: a, control2: b)
                kept = b
                at = end
            case 115: // s
                let a = handle.map { CGPoint(x: 2 * at.x - $0.x, y: 2 * at.y - $0.y) } ?? at
                let b = point(), end = point()
                path.addCurve(to: end, control1: a, control2: b)
                kept = b
                at = end
            case 113: // q
                let a = point(), end = point()
                path.addQuadCurve(to: end, control: a)
                kept = a
                at = end
            case 116: // t
                let a = handle.map { CGPoint(x: 2 * at.x - $0.x, y: 2 * at.y - $0.y) } ?? at
                let end = point()
                path.addQuadCurve(to: end, control: a)
                kept = a
                at = end
            case 97: // a
                let rx = reader.number(), ry = reader.number(), turn = reader.number()
                let large = reader.flag(), sweep = reader.flag()
                let end = point()
                arc(&path, from: at, to: end, rx: rx, ry: ry, turn: turn, large: large, sweep: sweep)
                at = end
            case 122: // z
                path.closeSubpath()
                at = start
            default:
                return path
            }
            handle = kept
        }
        return path
    }

    /// An arc of an ellipse given by its ends, as SVG gives it, drawn as curves of a quarter turn at most.
    private static func arc(_ path: inout Path, from: CGPoint, to: CGPoint, rx: CGFloat, ry: CGFloat, turn: CGFloat, large: Bool, sweep: Bool) {
        var rx = abs(rx), ry = abs(ry)
        if rx == 0 || ry == 0 || from == to { return path.addLine(to: to) }
        let phi = turn * .pi / 180
        let cosPhi = cos(phi), sinPhi = sin(phi)
        let dx = (from.x - to.x) / 2, dy = (from.y - to.y) / 2
        let x1 = cosPhi * dx + sinPhi * dy, y1 = -sinPhi * dx + cosPhi * dy
        // Radii too short to join the ends are grown until they do.
        let short = x1 * x1 / (rx * rx) + y1 * y1 / (ry * ry)
        if short > 1 {
            rx *= short.squareRoot()
            ry *= short.squareRoot()
        }
        let over = rx * rx * y1 * y1 + ry * ry * x1 * x1
        let factor = (large == sweep ? -1 : 1) * max(0, (rx * rx * ry * ry - over) / over).squareRoot()
        let cx1 = factor * rx * y1 / ry, cy1 = -factor * ry * x1 / rx
        let cx = cosPhi * cx1 - sinPhi * cy1 + (from.x + to.x) / 2, cy = sinPhi * cx1 + cosPhi * cy1 + (from.y + to.y) / 2
        func angle(_ ux: CGFloat, _ uy: CGFloat, _ vx: CGFloat, _ vy: CGFloat) -> CGFloat { atan2(ux * vy - uy * vx, ux * vx + uy * vy) }
        let first = angle(1, 0, (x1 - cx1) / rx, (y1 - cy1) / ry)
        var whole = angle((x1 - cx1) / rx, (y1 - cy1) / ry, (-x1 - cx1) / rx, (-y1 - cy1) / ry)
        if !sweep && whole > 0 { whole -= 2 * .pi } else if sweep && whole < 0 { whole += 2 * .pi }
        let parts = max(1, Int((abs(whole) / (.pi / 2)).rounded(.up)))
        let step = whole / CGFloat(parts)
        let reach = 4 / 3 * tan(step / 4)
        func on(_ a: CGFloat) -> CGPoint { CGPoint(x: cx + rx * cos(a) * cosPhi - ry * sin(a) * sinPhi, y: cy + rx * cos(a) * sinPhi + ry * sin(a) * cosPhi) }
        func along(_ a: CGFloat) -> CGPoint { CGPoint(x: -rx * sin(a) * cosPhi - ry * cos(a) * sinPhi, y: -rx * sin(a) * sinPhi + ry * cos(a) * cosPhi) }
        for i in 0..<parts {
            let a = first + CGFloat(i) * step, b = a + step
            let p = on(a), q = on(b), d = along(a), e = along(b)
            path.addCurve(to: q, control1: CGPoint(x: p.x + reach * d.x, y: p.y + reach * d.y), control2: CGPoint(x: q.x - reach * e.x, y: q.y - reach * e.y))
        }
    }

    private struct Reader {
        let bytes: [UInt8]
        var i = 0

        init(_ bytes: [UInt8]) { self.bytes = bytes }

        private mutating func skip() {
            while i < bytes.count, bytes[i] == 32 || bytes[i] == 44 || bytes[i] == 10 || bytes[i] == 9 || bytes[i] == 13 { i += 1 }
        }

        /// The letter that comes next; without one, numbers go on with the command before.
        mutating func command(or last: UInt8) -> UInt8? {
            skip()
            guard i < bytes.count else { return nil }
            let c = bytes[i]
            if c >= 65 && c <= 90 || c >= 97 && c <= 122 {
                i += 1
                return c
            }
            return last == 0 ? nil : last
        }

        mutating func number() -> CGFloat {
            skip()
            let from = i
            if i < bytes.count, bytes[i] == 45 || bytes[i] == 43 { i += 1 }
            var dot = false
            while i < bytes.count {
                let c = bytes[i]
                if c >= 48 && c <= 57 {
                    i += 1
                } else if c == 46 && !dot {
                    dot = true
                    i += 1
                } else if (c == 101 || c == 69) && i + 1 < bytes.count {
                    i += 1
                    if bytes[i] == 45 || bytes[i] == 43 { i += 1 }
                } else {
                    break
                }
            }
            return CGFloat(Double(String(decoding: bytes[from..<i], as: UTF8.self)) ?? 0)
        }

        /// One of the two choices of an arc: a single 0 or 1, which may be written against what follows.
        mutating func flag() -> Bool {
            skip()
            guard i < bytes.count else { return false }
            i += 1
            return bytes[i - 1] == 49
        }
    }
}
