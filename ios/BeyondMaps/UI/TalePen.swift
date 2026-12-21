import CoreText
import SwiftUI
import UIKit

/*
 * What the pages of the year are drawn with. A page is drawn whole in one canvas, in units: 1080 of them across an
 * upright phone, whatever its screen. So every mark of it can move at each frame with nothing laid out again, and the
 * page that is looked at is also the picture that is sent, 1080 by 1920.
 */

struct Hue: Equatable {
    let rgb: RGB
    var alpha: CGFloat = 1

    init(_ rgb: RGB, alpha: CGFloat = 1) {
        self.rgb = rgb
        self.alpha = alpha
    }

    func copy(alpha: CGFloat) -> Hue { Hue(rgb, alpha: alpha) }

    var red: CGFloat { CGFloat((rgb >> 16) & 0xFF) / 255 }
    var green: CGFloat { CGFloat((rgb >> 8) & 0xFF) / 255 }
    var blue: CGFloat { CGFloat(rgb & 0xFF) / 255 }
}

extension Color {
    init(_ hue: Hue) { self.init(hue.rgb, alpha: Double(hue.alpha)) }
}

/// A ground of the theme and what is drawn on it: the words, those said lower, the marks, and the one mark that stands out.
final class Ground {
    let color: Hue
    let ink: Hue
    let soft: Hue
    let mark: Hue
    let best: Hue

    init(_ color: Hue, _ ink: Hue, _ soft: Hue, _ mark: Hue, _ best: Hue) {
        self.color = color
        self.ink = ink
        self.soft = soft
        self.mark = mark
        self.best = best
    }

    /// Its words are dark: so are the clock and the icons of the system over it.
    var bright: Bool { ink == Hue(INK) }

    /// What is only hinted at: a ring, a track, a day nothing was recorded on.
    var faint: Hue { ink.copy(alpha: bright ? 0.2 : 0.34) }
}

/// The four grounds a year is told on, in their order: the signal of the theme, white, its accent, and the dark.
final class Grounds {
    private let day: Shades
    private let night: Shades
    private(set) var all: [Ground] = []

    init(_ palette: Palette) {
        day = palette.day
        night = palette.night
        all = [
            ground(day.go, day.onGo, day.onGo, day.onGo),
            ground(WHITE, INK, day.soft, day.mark),
            ground(day.action, day.onAction, day.onAction, day.onAction),
            ground(INK, WHITE, night.soft, night.go),
        ]
    }

    /**
     * The mark that stands out on a ground among the others: one that is seen there, and as unlike them as can be.
     * On a ground too pale for any of them, the one that is least lost.
     */
    private func best(_ ground: RGB, _ mark: RGB) -> Hue {
        let apart = [day.mark, night.mark, day.action, day.go, INK, WHITE].filter { contrastBetween($0, mark) >= 1.5 }
        let seen = apart.filter { contrastBetween($0, ground) >= 3 }
        return Hue(seen.maxBy { contrastBetween($0, mark) } ?? apart.maxBy { min(contrastBetween($0, ground), contrastBetween($0, mark)) }!)
    }

    private func ground(_ color: RGB, _ ink: RGB, _ soft: RGB, _ mark: RGB) -> Ground {
        Ground(Hue(color), Hue(ink), Hue(soft), Hue(mark), best(color, mark))
    }

    /// The grounds come round again when there are more pages than them.
    subscript(i: Int) -> Ground { all[i % all.count] }
}

/// The ways text is set on a page, each at the size it is asked for.
enum Face: Hashable {
    /// The figure of a page; a word in its place is set less tightly.
    case Giant, Word
    case Number, Title, Tale, Heading
    case Quiet, Strong, Small

    var style: TextStyle {
        switch self {
        case .Giant: Type.giant
        case .Word: Type.giant.spaced(Type.tale.spacing * 2.5)
        case .Number: Type.number
        case .Title: Type.title
        case .Tale: Type.tale
        case .Heading: Type.heading
        case .Quiet: Type.heading.weighing(600)
        case .Strong: Type.strong.tabulated()
        case .Small: Type.label
        }
    }
}

final class Laid {
    let lines: [CTLine]
    let size: CGSize
    let firstBaseline: CGFloat
    private let high: CGFloat
    private let baselines: [CGFloat]

    init(_ text: String, _ face: Face, _ size: CGFloat, _ width: CGFloat, _ count: Int) {
        let s = face.style
        let font = s.font(scale: size / s.size)
        let attributes: [NSAttributedString.Key: Any] = [
            .font: font,
            .kern: s.spacing * size,
            NSAttributedString.Key(kCTForegroundColorFromContextAttributeName as String): true,
        ]
        let all = NSAttributedString(string: text, attributes: attributes)
        let one = CTLineCreateWithAttributedString(all)
        let natural = CGFloat(CTLineGetTypographicBounds(one, nil, nil, nil))
        let most = width.isFinite ? CGFloat(max(Double(width).roundToInt(), 1)) : .infinity
        let wide = min(ceil(natural), most)
        let ellipsis = CTLineCreateWithAttributedString(NSAttributedString(string: "\u{2026}", attributes: attributes))
        func cut(_ line: CTLine) -> CTLine { CTLineCreateTruncatedLine(line, Double(wide), .end, ellipsis) ?? line }
        var made = [CTLine]()
        if count <= 1 || natural <= wide {
            made = [natural > wide ? cut(one) : one]
        } else {
            let setter = CTTypesetterCreateWithAttributedString(all)
            let length = all.length
            var start = 0
            while start < length && made.count < count {
                let taken = max(CTTypesetterSuggestLineBreak(setter, start, Double(wide)), 1)
                if made.count == count - 1 && start + taken < length {
                    made.append(cut(CTTypesetterCreateLine(setter, CFRange(location: start, length: length - start))))
                } else {
                    made.append(CTTypesetterCreateLine(setter, CFRange(location: start, length: taken)))
                }
                start += taken
            }
        }
        if made.isEmpty { made = [one] }
        let line = ceil(size * s.line / s.size)
        let ascent = CTFontGetAscent(font), descent = CTFontGetDescent(font)
        let inside = (line - (ascent + descent)) / 2 + ascent
        let bases = made.indices.map { CGFloat($0) * line + inside }
        lines = made
        high = line
        baselines = bases
        firstBaseline = bases[0]
        self.size = CGSize(width: wide, height: line * CGFloat(made.count))
    }

    var lineCount: Int { lines.count }

    func lineTop(_ i: Int) -> CGFloat { CGFloat(i) * high }

    func lineBottom(_ i: Int) -> CGFloat { CGFloat(i + 1) * high }

    func baseline(_ i: Int) -> CGFloat { baselines[i] }

    func boundingBox(_ i: Int) -> Rect {
        let left = CTLineGetOffsetForStringIndex(lines[0], i, nil)
        let right = CTLineGetOffsetForStringIndex(lines[0], i + 1, nil)
        return Rect(left, 0, right, high)
    }
}

struct Rect: Equatable {
    var left: CGFloat
    var top: CGFloat
    var right: CGFloat
    var bottom: CGFloat

    init(_ left: CGFloat, _ top: CGFloat, _ right: CGFloat, _ bottom: CGFloat) {
        self.left = left
        self.top = top
        self.right = right
        self.bottom = bottom
    }

    var width: CGFloat { right - left }
    var height: CGFloat { bottom - top }
    var center: CGPoint { CGPoint(x: (left + right) / 2, y: (top + bottom) / 2) }

    func inflate(_ by: CGFloat) -> Rect { Rect(left - by, top - by, right + by, bottom + by) }

    func contains(_ p: CGPoint) -> Bool { p.x >= left && p.x < right && p.y >= top && p.y < bottom }

    /// The rect within `this` that keeps `by` units from each of its sides.
    func inside(_ by: CGFloat) -> Rect { Rect(left + by, top + by, right - by, bottom - by) }
}

struct Stroke {
    var width: CGFloat
    var cap: CGLineCap = .butt
    var join: CGLineJoin = .miter

    init(_ width: CGFloat, cap: CGLineCap = .butt, join: CGLineJoin = .miter) {
        self.width = width
        self.cap = cap
        self.join = join
    }
}

final class DrawScope {
    let cg: CGContext
    var size: CGSize

    init(_ cg: CGContext, _ size: CGSize) {
        self.cg = cg
        self.size = size
    }

    private func fill(_ color: Hue, _ alpha: CGFloat) {
        cg.setFillColor(red: color.red, green: color.green, blue: color.blue, alpha: color.alpha * min(alpha, 1))
    }

    private func stroke(_ color: Hue, _ alpha: CGFloat, _ style: Stroke) {
        cg.setStrokeColor(red: color.red, green: color.green, blue: color.blue, alpha: color.alpha * min(alpha, 1))
        cg.setLineWidth(style.width)
        cg.setLineCap(style.cap)
        cg.setLineJoin(style.join)
        cg.setMiterLimit(4)
    }

    private func paint(_ path: CGPath, _ color: Hue, _ style: Stroke?, _ alpha: CGFloat) {
        if alpha <= 0 { return }
        cg.addPath(path)
        if let style {
            stroke(color, alpha, style)
            cg.strokePath()
        } else {
            fill(color, alpha)
            cg.fillPath()
        }
    }

    func drawRect(_ color: Hue, _ topLeft: CGPoint = .zero, _ size: CGSize? = nil, alpha: CGFloat = 1) {
        if alpha <= 0 { return }
        let s = size ?? self.size
        fill(color, alpha)
        cg.fill(CGRect(x: topLeft.x, y: topLeft.y, width: s.width, height: s.height))
    }

    func drawOval(_ color: Hue, _ topLeft: CGPoint, _ size: CGSize, style: Stroke? = nil, alpha: CGFloat = 1) {
        if size.width <= 0 || size.height <= 0 { return }
        paint(CGPath(ellipseIn: CGRect(origin: topLeft, size: size), transform: nil), color, style, alpha)
    }

    func drawCircle(_ color: Hue, _ radius: CGFloat, _ center: CGPoint, style: Stroke? = nil, alpha: CGFloat = 1) {
        drawOval(color, CGPoint(x: center.x - radius, y: center.y - radius), CGSize(width: 2 * radius, height: 2 * radius), style: style, alpha: alpha)
    }

    func drawLine(_ color: Hue, _ start: CGPoint, _ end: CGPoint, _ width: CGFloat, cap: CGLineCap = .butt, alpha: CGFloat = 1) {
        let path = CGMutablePath()
        path.move(to: start)
        path.addLine(to: end)
        paint(path, color, Stroke(width, cap: cap), alpha)
    }

    func drawArc(_ color: Hue, _ startAngle: CGFloat, _ sweepAngle: CGFloat, _ useCenter: Bool, _ topLeft: CGPoint, _ size: CGSize, style: Stroke? = nil, alpha: CGFloat = 1) {
        let r = size.width / 2
        let c = CGPoint(x: topLeft.x + r, y: topLeft.y + size.height / 2)
        let path = CGMutablePath()
        if useCenter { path.move(to: c) }
        path.addArc(center: c, radius: r, startAngle: startAngle * .pi / 180, endAngle: (startAngle + sweepAngle) * .pi / 180, clockwise: sweepAngle < 0)
        if useCenter { path.closeSubpath() }
        paint(path, color, style, alpha)
    }

    func drawRoundRect(_ color: Hue, _ topLeft: CGPoint, _ size: CGSize, _ corner: CGFloat, style: Stroke? = nil, alpha: CGFloat = 1) {
        if size.width <= 0 || size.height <= 0 { return }
        let r = max(0, min(corner, size.width / 2, size.height / 2))
        paint(CGPath(roundedRect: CGRect(origin: topLeft, size: size), cornerWidth: r, cornerHeight: r, transform: nil), color, style, alpha)
    }

    func drawPath(_ path: CGPath, _ color: Hue, style: Stroke? = nil, alpha: CGFloat = 1) {
        paint(path, color, style, alpha)
    }

    func drawText(_ l: Laid, _ color: Hue, _ at: CGPoint, alpha: CGFloat = 1) {
        if alpha <= 0 { return }
        fill(color, alpha)
        cg.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
        for (i, line) in l.lines.enumerated() {
            cg.textPosition = CGPoint(x: at.x, y: at.y + l.baseline(i))
            CTLineDraw(line, cg)
        }
    }

    func clipRect(_ left: CGFloat, _ top: CGFloat, _ right: CGFloat, _ bottom: CGFloat, _ draw: () -> Void) {
        cg.saveGState()
        cg.clip(to: CGRect(x: left, y: top, width: max(0, right - left), height: max(0, bottom - top)))
        draw()
        cg.restoreGState()
    }

    func translate(left: CGFloat = 0, top: CGFloat = 0, _ draw: () -> Void) {
        cg.saveGState()
        cg.translateBy(x: left, y: top)
        draw()
        cg.restoreGState()
    }

    func scale(_ by: CGFloat, _ draw: () -> Void) {
        cg.saveGState()
        cg.scaleBy(x: by, y: by)
        draw()
        cg.restoreGState()
    }

    /// Draws on a page of another size than the one it is drawn on.
    func part(_ page: CGSize, _ draw: () -> Void) {
        let before = size
        size = page
        draw()
        size = before
    }
}

extension Pen {
    /// Text as it was laid out, and icons as outlines: a page is drawn sixty times a second or more, and asks for the same ones.
    final class Sheet {
        private struct Key: Hashable {
            let text: String
            let face: Face
            let size: Int
            let width: Int
            let lines: Int
        }

        private var laid = [Key: Laid]()
        private var outlines = [ObjectIdentifier: CGPath]()

        /// `size` in units; wider than `width`, a line ends in an ellipsis, or goes on to the next one when it may have `lines`.
        func lay(_ text: String, _ face: Face, _ size: CGFloat, _ width: CGFloat = .infinity, _ lines: Int = 1) -> Laid {
            let key = Key(text: text, face: face, size: Double(size * 16).roundToInt(), width: width.isFinite ? Double(width).roundToInt() : -1, lines: lines)
            if let l = laid[key] { return l }
            let l = Laid(text, face, size, width, lines)
            laid[key] = l
            return l
        }

        func outline(_ image: Icon) -> CGPath {
            if let p = outlines[ObjectIdentifier(image)] { return p }
            let p = image.path.cgPath
            outlines[ObjectIdentifier(image)] = p
            return p
        }
    }
}

/// Draws a page at `t` seconds since it came. `picture`: it is the one that is sent, with no place in it. `large`: how much larger the person reads.
final class Pen {
    let d: DrawScope
    let sheet: Sheet
    let grounds: Grounds
    let ground: Ground
    private let t: CGFloat
    let picture: Bool
    let large: CGFloat

    init(_ d: DrawScope, _ sheet: Sheet, _ grounds: Grounds, _ ground: Ground, _ t: CGFloat, picture: Bool = false, large: CGFloat = 1) {
        self.d = d
        self.sheet = sheet
        self.grounds = grounds
        self.ground = ground
        self.t = t
        self.picture = picture
        self.large = large
    }

    /// Nothing moves: the animations of the phone are off, or it is a picture.
    var still: Bool { t >= DONE }

    /**
     * When all that was asked of the pen is there, in seconds: from then on the page is the same at every time, and
     * needs not be drawn again. What moves on a page asks the pen for its pace, and so says until when it does.
     */
    private(set) var until: CGFloat = 0

    /// The time itself, for what never comes to rest: the page is then never still.
    var now: CGFloat {
        until = .infinity
        return t
    }

    /// From 0 to 1 over `during` seconds from `from` on, fast then slow.
    func ease(_ from: CGFloat, _ during: CGFloat) -> CGFloat { Out.transform(line(from, during)) }

    /// The same, at an even pace.
    func line(_ from: CGFloat, _ during: CGFloat) -> CGFloat {
        until = max(until, from + during)
        return ((t - from) / during).clamped(0, 1)
    }

    func wide(_ text: String, _ face: Face, _ size: CGFloat) -> CGFloat { sheet.lay(text, face, size).size.width }

    /// The size at which `text` holds in `width`, `size` at most.
    func fit(_ text: String, _ face: Face, _ size: CGFloat, _ width: CGFloat) -> CGFloat {
        let it = wide(text, face, size)
        return it > width ? size * width / it : size
    }

    /// A line of text from `x`, or ending or centered there, its baseline at `base`. Returns its width.
    @discardableResult
    func text(_ s: String, _ face: Face, _ size: CGFloat, _ color: Hue, _ x: CGFloat, _ base: CGFloat, width: CGFloat = .infinity, at: Int = Pen.START, alpha: CGFloat = 1) -> CGFloat {
        let l = sheet.lay(s, face, size, width)
        let left: CGFloat = switch at {
        case Pen.END: x - l.size.width
        case Pen.MIDDLE: x - l.size.width / 2
        default: x
        }
        if alpha > 0 { d.drawText(l, color, CGPoint(x: left, y: base - l.firstBaseline), alpha: min(alpha, 1)) }
        return l.size.width
    }

    /// Lines that rise one after the other from behind their own foot, from `from` seconds on.
    func rise(_ l: Laid, _ x: CGFloat, _ top: CGFloat, _ color: Hue, _ from: CGFloat, apart: CGFloat = 0.09) {
        let end = from + CGFloat(l.lineCount - 1) * apart + Pen.RISE
        until = max(until, end)
        if t >= end { return d.drawText(l, color, CGPoint(x: x, y: top)) }
        for i in 0..<l.lineCount {
            let e = ease(from + CGFloat(i) * apart, Pen.RISE)
            if e <= 0 { continue }
            let high = l.lineBottom(i) - l.lineTop(i)
            d.clipRect(x - 12, top + l.lineTop(i), x + l.size.width + 12, top + l.lineBottom(i)) {
                d.translate(top: (1 - e) * high) { d.drawText(l, color, CGPoint(x: x, y: top), alpha: min(e * 2.5, 1)) }
            }
        }
    }

    /**
     * The figure of a page, from `from` seconds on: its digits roll into place, the first of them first, and its letters
     * rise. Once there, it is the text as it is set.
     */
    func figure(_ s: String, _ face: Face, _ size: CGFloat, _ color: Hue, _ x: CGFloat, _ base: CGFloat, _ from: CGFloat) {
        let l = sheet.lay(s, face, size)
        let top = base - l.firstBaseline
        let since = t - from
        until = max(until, from + Pen.landed(s))
        if since >= Pen.landed(s) { return d.drawText(l, color, CGPoint(x: x, y: top)) }
        if since <= 0 { return }
        // Farther apart than they are high: the one that comes is not seen before it does.
        let pitch = size * 1.15
        let units = Array(s.utf16)
        for i in units.indices {
            let c = Unicode.Scalar(units[i]).map(Character.init)
            if c?.isWhitespace == true { continue }
            let began = since - CGFloat(i) * Pen.STEP
            if began <= 0 { continue }
            let digit = c.flatMap { $0.isASCII ? $0.wholeNumberValue : nil }
            let e = Out.transform(min(began / (digit != nil ? Pen.ROLL : Pen.RISE), 1))
            let box = l.boundingBox(i)
            d.clipRect(x + box.left - 3, base - size * 0.9, x + box.right + 3, base + size * 0.26) {
                guard let digit else { return d.translate(top: (1 - e) * pitch) { d.drawText(l, color, CGPoint(x: x, y: top)) } }
                // It passes more digits the later it lands.
                let at = CGFloat(digit) - CGFloat(min(6 + 2 * i, 16)) * (1 - e)
                let under = floor(at)
                let part = at - under
                for next in 0...1 {
                    if next == 1 && part < 0.002 { break }
                    let shown = sheet.lay("\(((Int(under) + next) % 10 + 10) % 10)", face, size)
                    d.drawText(shown, color, CGPoint(x: x + box.center.x - shown.size.width / 2, y: top + (CGFloat(next) - part) * pitch), alpha: min(began / 0.12, 1))
                }
            }
        }
    }

    /// An icon of the app, `size` units across, its corner at `x`, `y`.
    func icon(_ image: Icon, _ x: CGFloat, _ y: CGFloat, _ size: CGFloat, _ color: Hue, alpha: CGFloat = 1) {
        if alpha <= 0 { return }
        d.translate(left: x, top: y) {
            d.scale(size / 256) { d.drawPath(sheet.outline(image), color, alpha: min(alpha, 1)) }
        }
    }

    /// How wide the badge of a line is, `high` units high.
    func badge(_ line: LineSign, _ high: CGFloat) -> CGFloat { max(high * 1.45, wide(line.name, .Title, high * 0.58) + high * 0.6) }

    /// A line's badge in the colors of its network, the text color kept when it can be read; an edge when it is the ground's own.
    func badge(_ line: LineSign, _ x: CGFloat, _ mid: CGFloat, _ high: CGFloat, _ wide: CGFloat, alpha: CGFloat = 1) {
        if alpha <= 0 { return }
        let color = lineColor(line.color).map { Hue($0) } ?? ground.ink
        let ink = lineColor(line.ink).flatMap { contrastBetween($0, color.rgb) >= 2.5 ? Hue($0) : nil } ?? (luminance(color.rgb) > 0.45 ? Hue(INK) : Hue(WHITE))
        let corner = high * 0.24
        d.drawRoundRect(color, CGPoint(x: x, y: mid - high / 2), CGSize(width: wide, height: high), corner, alpha: min(alpha, 1))
        if contrastBetween(color.rgb, ground.color.rgb) < 1.3 { d.drawRoundRect(ground.ink, CGPoint(x: x + 2, y: mid - high / 2 + 2), CGSize(width: wide - 4, height: high - 4), corner, style: Stroke(4), alpha: min(alpha, 1)) }
        text(line.name, .Title, high * 0.58, ink, x + wide / 2, mid + high * 0.2, width: wide - high * 0.3, at: Pen.MIDDLE, alpha: alpha)
    }

    /// When a figure that began at 0 has landed, in seconds.
    static func landed(_ s: String) -> CGFloat {
        CGFloat(s.utf16.count - 1) * STEP + (s.contains { $0.isASCII && $0.isNumber } ? ROLL : RISE)
    }

    static let START = 0
    static let MIDDLE = 1
    static let END = 2

    /// Seconds between two characters of a figure, for a digit to roll into place, and for a line or a letter to rise.
    static let STEP: CGFloat = 0.06
    static let ROLL: CGFloat = 1
    static let RISE: CGFloat = 0.7
}

struct CubicBezierEasing {
    let a: CGFloat
    let b: CGFloat
    let c: CGFloat
    let d: CGFloat

    init(_ a: CGFloat, _ b: CGFloat, _ c: CGFloat, _ d: CGFloat) {
        self.a = a
        self.b = b
        self.c = c
        self.d = d
    }

    private func at(_ t: CGFloat, _ p1: CGFloat, _ p2: CGFloat) -> CGFloat {
        let u = 1 - t
        return 3 * u * u * t * p1 + 3 * u * t * t * p2 + t * t * t
    }

    func transform(_ fraction: CGFloat) -> CGFloat {
        if fraction <= 0 || fraction >= 1 { return fraction }
        var low: CGFloat = 0, high: CGFloat = 1
        for _ in 0..<32 {
            let mid = (low + high) / 2
            if at(mid, a, c) < fraction { low = mid } else { high = mid }
        }
        return at((low + high) / 2, b, d)
    }
}

/// Fast, then slow, and never past its end: the pace of the year.
let Out = CubicBezierEasing(0.16, 1, 0.3, 1)

/// The time of a page on which everything is there.
let DONE: CGFloat = 1e6

/// The edge of a page, in units; and how wide what is on it is at most, on a page wider than a phone's.
let EDGE: CGFloat = 72
let COLUMN: CGFloat = 1240
