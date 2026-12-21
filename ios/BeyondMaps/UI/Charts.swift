import SwiftUI

// One series each: no legend, the line and the bars in the accent of the theme, everything else in the inks of the text.

/// The hills of a route: meters from its start across, meters above the sea up. A finger on it reads the height there,
/// and `onPoint` shows the place on the map.
struct HillChart: View {
    let profile: Profile
    let format: Format
    let described: String
    var onPoint: (Double?) -> Void = { _ in }

    var body: some View {
        // A flat route stays flat: the scale covers at least 40 m.
        Curve(points: profile.points, described: described, title: { format.elevation($0).description }, across: { format.distance($0).description }, floor: profile.min - 4, least: 40, onPoint: onPoint)
    }
}

/// One measure along a way. `title` writes it, `across` writes what runs under it. The scale starts at `floor` and covers
/// at least `least`.
struct Curve: View {
    let points: [Pair<Double, Double>]
    let described: String
    let title: (Double) -> String
    let across: (Double) -> String
    let floor: Double
    let least: Double
    var onPoint: (Double?) -> Void = { _ in }
    @State private var at: Int?
    @Environment(\.tints) private var t

    var body: some View {
        let first = points.first?.first ?? 0
        let length = max((points.last?.first ?? 0) - first, 1e-9)
        let top = points.map(\.second).max() ?? 0
        let span = max((top - floor) * 1.06, least)
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                let point = at.flatMap { points.indices.contains($0) ? points[$0] : nil }
                Text(title(point?.second ?? top)).style(Type.figures.weighing(Type.strong.weight)).foregroundStyle(t.text)
                Spacer(minLength: 8)
                if let point { Text(across(point.first)).style(Type.figures).foregroundStyle(t.soft) }
            }
            .frame(height: 22)
            Canvas { g, size in
                func place(_ p: Pair<Double, Double>) -> CGPoint {
                    CGPoint(x: CGFloat((p.first - first) / length) * size.width, y: size.height - CGFloat((p.second - floor) / span) * (size.height - 6))
                }
                for k in 0...2 {
                    var rule = Path()
                    rule.move(to: CGPoint(x: 0, y: size.height * CGFloat(k) / 2))
                    rule.addLine(to: CGPoint(x: size.width, y: size.height * CGFloat(k) / 2))
                    g.stroke(rule, with: .color(t.line), lineWidth: 1)
                }
                var line = Path()
                for (i, p) in points.enumerated() {
                    if i == 0 { line.move(to: place(p)) } else { line.addLine(to: place(p)) }
                }
                var area = line
                area.addLine(to: CGPoint(x: size.width, y: size.height))
                area.addLine(to: CGPoint(x: 0, y: size.height))
                area.closeSubpath()
                g.fill(area, with: .color(t.mark.opacity(0.12)))
                g.stroke(line, with: .color(t.mark), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                if let at, points.indices.contains(at) {
                    let o = place(points[at])
                    var cursor = Path()
                    cursor.move(to: CGPoint(x: o.x, y: 0))
                    cursor.addLine(to: CGPoint(x: o.x, y: size.height))
                    g.stroke(cursor, with: .color(t.soft), lineWidth: 1)
                    g.fill(Path(ellipseIn: CGRect(x: o.x - 7, y: o.y - 7, width: 14, height: 14)), with: .color(t.card))
                    g.fill(Path(ellipseIn: CGRect(x: o.x - 5, y: o.y - 5, width: 10, height: 10)), with: .color(t.mark))
                }
            }
            .frame(height: 92)
            .overlay {
                GeometryReader { geometry in
                    Color.clear.contentShape(Rectangle()).gesture(DragGesture(minimumDistance: 0).onChanged { drag in
                        let wanted = first + Double((drag.location.x / geometry.size.width).clamped(0, 1)) * length
                        // The first point at or past it.
                        var low = 0, high = points.count - 1
                        while low < high {
                            let mid = (low + high) / 2
                            if points[mid].first < wanted { low = mid + 1 } else { high = mid }
                        }
                        if low != at {
                            at = low
                            onPoint(points[low].first)
                        }
                    }.onEnded { _ in
                        at = nil
                        onPoint(nil)
                    })
                }
            }
            HStack(spacing: 0) {
                Text(across(first)).style(Type.small).foregroundStyle(t.soft)
                Spacer(minLength: 8)
                Text(across(points.last?.first ?? first)).style(Type.small).foregroundStyle(t.soft)
            }
            .padding(.top, 4)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(described)
        .onChange(of: points.count) { at = nil }
    }
}

/// How busy a place usually is through a day, hour by hour. A finger on it reads the hour it is on; else the hour it is.
struct CrowdChart: View {
    let hours: [Int]
    let now: Int?
    let level: (Int) -> String
    @State private var picked: Int?
    @Environment(\.tints) private var t

    var body: some View {
        let first = max(hours.firstIndex { $0 > 0 } ?? 0, 0)
        let last = max(hours.lastIndex { $0 > 0 } ?? 0, first)
        let shown = first...last
        let told = picked ?? now.flatMap { shown.contains($0) ? $0 : nil }
        VStack(alignment: .leading, spacing: 0) {
            Text(told.map { "\($0) h · \(level(hours[$0]))" } ?? " ").style(Type.figures).foregroundStyle(t.text)
            Canvas { context, size in
                let slot = size.width / CGFloat(shown.count)
                let bar = min(slot - 2, 22)
                var base = Path()
                base.move(to: CGPoint(x: 0, y: size.height))
                base.addLine(to: CGPoint(x: size.width, y: size.height))
                context.stroke(base, with: .color(t.line), lineWidth: 1)
                for h in shown {
                    let tall = size.height * CGFloat(hours[h]) / 100
                    if tall <= 0 { continue }
                    let x = CGFloat(h - first) * slot + (slot - bar) / 2
                    let box = UnevenRoundedRectangle(topLeadingRadius: 4, bottomLeadingRadius: 0, bottomTrailingRadius: 0, topTrailingRadius: 4).path(in: CGRect(x: x, y: size.height - tall, width: bar, height: tall))
                    context.fill(box, with: .color(h == told ? t.mark : t.absent))
                }
            }
            .frame(height: 66)
            .padding(.top, 6)
            .overlay {
                GeometryReader { geometry in
                    Color.clear.contentShape(Rectangle()).gesture(DragGesture(minimumDistance: 0).onChanged { drag in
                        let x = drag.location.x / geometry.size.width
                        picked = first + Int(x * CGFloat(shown.count)).clamped(0, shown.count - 1)
                    })
                }
            }
            HStack(spacing: 0) {
                ForEach(Array([first, (first + last) / 2, last].distinct().enumerated()), id: \.offset) { i, h in
                    if i > 0 { Spacer(minLength: 0) }
                    Text("\(h) h").style(Type.small).foregroundStyle(t.soft)
                }
            }
            .padding(.top, 4)
            .accessibilityHidden(true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(shown.map { "\($0) h: \(level(hours[$0]))" }.joined(separator: ", "))
        .onChange(of: hours) { picked = nil }
    }
}

/// A public transport trip drawn to the scale of its minutes: each ride as long as it lasts, in the color of its line;
/// walks and waits as thin dotted stretches between them.
struct TripBar: View {
    let parts: [TripPart]
    @Environment(\.tints) private var t

    var body: some View {
        Canvas { g, size in
            let total = max(parts.reduce(0) { $0 + $1.seconds }, 1)
            let gap = 2.0
            var x = 0.0
            let room = size.width - gap * Double(parts.count - 1)
            for p in parts {
                let w = p.seconds / total * room
                if let color = p.color {
                    g.fill(Path(roundedRect: CGRect(x: x, y: 0, width: max(w, 4), height: size.height), cornerRadius: 5), with: .color(Color(color)))
                    if contrastBetween(color, t.shades.card) < 1.5 { g.stroke(Path(roundedRect: CGRect(x: x + 0.5, y: 0.5, width: w - 1, height: size.height - 1), cornerRadius: 5), with: .color(t.soft), lineWidth: 1) }
                } else {
                    let y = size.height / 2
                    var dot = x + 2
                    while dot < x + w - 1 {
                        g.fill(Path(ellipseIn: CGRect(x: dot - 1.5, y: y - 1.5, width: 3, height: 3)), with: .color(t.soft))
                        dot += 6
                    }
                }
                x += w + gap
            }
        }
        .frame(height: 10)
        .accessibilityHidden(true)
    }
}

struct TripPart: Hashable {
    let seconds: Double
    let color: RGB?
}
