import SwiftUI

/// How bright a color is, from 0 to 1, as the eye weighs its red, green and blue.
func luminance(_ rgb: RGB) -> Double {
    func linear(_ shift: RGB) -> Double {
        let v = Double((rgb >> shift) & 0xFF) / 255
        return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
}

/// How far apart two colors are for the eye, from 1 (the same) to 21 (black on white).
func contrastBetween(_ a: RGB, _ b: RGB) -> Double {
    let x = luminance(a) + 0.05, y = luminance(b) + 0.05
    return x > y ? x / y : y / x
}

/// Four numbers that move together: how far each stripe has come.
struct Quad: VectorArithmetic {
    var a = 0.0, b = 0.0, c = 0.0, d = 0.0

    init(_ of: (Service) -> Double) {
        (a, b, c, d) = (of(.Mapbox), of(.Here), of(.TomTom), of(.Esri))
    }

    init(a: Double = 0, b: Double = 0, c: Double = 0, d: Double = 0) {
        (self.a, self.b, self.c, self.d) = (a, b, c, d)
    }

    subscript(service: Service) -> Double {
        switch service {
        case .Mapbox: a
        case .Here: b
        case .TomTom: c
        case .Esri: d
        }
    }

    static var zero: Quad { Quad() }
    static func + (l: Quad, r: Quad) -> Quad { Quad(a: l.a + r.a, b: l.b + r.b, c: l.c + r.c, d: l.d + r.d) }
    static func - (l: Quad, r: Quad) -> Quad { Quad(a: l.a - r.a, b: l.b - r.b, c: l.c - r.c, d: l.d - r.d) }
    mutating func scale(by k: Double) { (a, b, c, d) = (a * k, b * k, c * k, d * k) }
    var magnitudeSquared: Double { a * a + b * b + c * c + d * d }
}

/// Four stripes as a meter, in the colors the theme gives the services. Each service has its stripe: full when it stands
/// behind the answer, out of line when it says something else, dashed when it has nothing to say.
struct Stripes: View {
    let agree: Set<Service>
    var differ: Set<Service> = []
    var width: CGFloat = 22
    var height: CGFloat = 18
    var described = true

    init(_ agree: Set<Service>, differ: Set<Service> = [], width: CGFloat = 22, height: CGFloat = 18, described: Bool = true) {
        self.agree = agree
        self.differ = differ
        self.width = width
        self.height = height
        self.described = described
    }

    var body: some View {
        StripesDrawing(full: Quad { agree.contains($0) || differ.contains($0) ? 1 : 0 }, out: Quad { differ.contains($0) ? 1 : 0 }, agree: agree, differ: differ, width: width, height: height, described: described)
    }
}

/// The stripes while the services are being asked: each one runs out as its service answers, then falls in or out of line.
struct LiveStripes: View {
    let heard: Set<Service>
    let agree: Set<Service>
    let differ: Set<Service>
    let checking: Bool

    var body: some View {
        let full = Quad { heard.contains($0) || agree.contains($0) || differ.contains($0) ? 1 : 0 }
        let out = Quad { differ.contains($0) ? 1 : 0 }
        StripesDrawing(full: full, out: out, agree: checking ? heard : agree, differ: differ, width: 22, height: 18, described: !checking)
            .animation(.easeInOut(duration: 0.28), value: full)
            .animation(.easeInOut(duration: 0.22), value: out)
    }
}

private struct StripesDrawing: View, Animatable {
    var full: Quad
    var out: Quad
    let agree: Set<Service>
    let differ: Set<Service>
    let width: CGFloat
    let height: CGFloat
    let described: Bool
    @Environment(\.tints) private var tints

    var animatableData: AnimatablePair<Quad, Quad> {
        get { AnimatablePair(full, out) }
        set { (full, out) = (newValue.first, newValue.second) }
    }

    var body: some View {
        let shades = tints.shades
        let shift: CGFloat = 5
        let ink = tints.text.opacity(tints.dark ? 0.75 : 0.55)
        let names = { (set: Set<Service>) in Service.allCases.filter(set.contains).map(\.label).joined(separator: ", ") }
        let words = !described ? nil : differ.isEmpty ? string(.stripes_agree, names(agree)) : string(.stripes_differ, names(agree), names(differ))
        Canvas { context, size in
            let bar = size.height / 4
            let long = size.width - shift
            let thin: CGFloat = 1
            for (i, service) in Service.allCases.enumerated() {
                let top = CGFloat(i) * bar + thin / 2
                let tall = bar - thin
                let length = full[service]
                if length < 1 {
                    let y = top + tall / 2
                    var line = Path()
                    line.move(to: CGPoint(x: thin, y: y))
                    line.addLine(to: CGPoint(x: long - thin, y: y))
                    context.stroke(line, with: .color(tints.soft), style: StrokeStyle(lineWidth: thin, dash: [2.5, 2]))
                }
                if length > 0.02 {
                    let x = shift * out[service]
                    let box = Path(roundedRect: CGRect(x: x + thin / 2, y: top, width: (long - thin) * length, height: tall), cornerRadius: 1.2)
                    // A stripe close to the card's own color needs its edge: a dark one at night, a white or a pale one by day.
                    let faint = contrastBetween(shades.stripes[i], shades.card) < 2
                    context.fill(box, with: .color(Color(shades.stripes[i])))
                    context.stroke(box, with: .color(faint ? ink : tints.soft), lineWidth: faint ? 1 : 0.5)
                }
            }
        }
        .frame(width: width + shift, height: height)
        .accessibilityElement()
        .accessibilityLabel(words ?? "")
        .accessibilityHidden(words == nil)
    }
}

/// The button to one's own things: the picture the person chose for themselves, or a figure when they chose none.
struct MeDisc: View {
    let picture: UIImage?
    @Environment(\.tints) private var tints

    var body: some View {
        ZStack {
            Circle().fill(tints.fill)
            if let picture {
                Image(uiImage: picture).resizable().scaledToFill()
            } else {
                GeometryReader { box in IconView(Icons.Person, box.size.width / 2, tints.tint).frame(maxWidth: .infinity, maxHeight: .infinity) }
            }
        }
        .clipShape(Circle())
        .overlay(Circle().inset(by: 0.75).stroke(tints.line, lineWidth: 1.5))
    }
}

/// The four stripes in a disc: the services together.
struct StripesDisc: View {
    @Environment(\.tints) private var tints

    var body: some View {
        VStack(spacing: 0) { ForEach(0..<4, id: \.self) { tints.stripes[$0] } }
            .clipShape(Circle())
            .overlay(Circle().inset(by: 0.75).stroke(tints.line, lineWidth: 1.5))
    }
}

extension View {
    /// The shadow of something that stands over the map, `elevation` points above it.
    func raised(_ elevation: CGFloat, strength: Double = 1) -> some View {
        shadow(color: .black.opacity(0.19 * strength), radius: elevation * 0.55, x: 0, y: elevation * 0.45)
            .shadow(color: .black.opacity(0.05 * strength), radius: elevation * 0.35, x: 0, y: 0)
    }
}

/// What is under the finger darkens a little, in the shape of what is touched.
struct Pressed<S: Shape>: ButtonStyle {
    let shape: S
    @Environment(\.tints) private var tints

    func makeBody(configuration: Configuration) -> some View {
        configuration.label.overlay(shape.fill(tints.text.opacity(configuration.isPressed && !CardTouch.shared.dragged ? 0.1 : 0))).clipShape(shape).contentShape(shape)
    }
}

extension View {
    /// Something to tap, in a shape.
    func tap<S: Shape>(shape: S = .button, label: String? = nil, enabled: Bool = true, onLong: (() -> Void)? = nil, _ action: @escaping () -> Void) -> some View {
        // A finger that moved the card lifts from it without touching what is under it.
        Button(action: { if !CardTouch.shared.dragged { action() } }) { self }
            .buttonStyle(Pressed(shape: shape))
            .disabled(!enabled)
            .simultaneousGesture(LongPressGesture().onEnded { _ in onLong?() }, including: onLong == nil ? .subviews : .all)
            .accessibilityHint(label ?? "")
    }
}

/// Puts the keyboard away.
@MainActor
func hideKeyboard() { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }

/// A round button for a panel's own controls: close, share, edit.
struct DiscButton: View {
    let icon: Icon
    let label: String
    var ground: Color?
    var ink: Color?
    var size: CGFloat = 36
    let action: () -> Void
    @Environment(\.tints) private var tints

    init(_ icon: Icon, _ label: String, ground: Color? = nil, ink: Color? = nil, size: CGFloat = 36, action: @escaping () -> Void) {
        self.icon = icon
        self.label = label
        self.ground = ground
        self.ink = ink
        self.size = size
        self.action = action
    }

    var body: some View {
        // The disc is drawn smaller than what can be touched.
        IconView(icon, size * 0.5, ink ?? tints.text)
            .frame(width: size, height: size)
            .background(ground ?? tints.fill, in: Circle())
            .frame(width: 48, height: 48)
            .tap(shape: Circle(), action)
            .accessibilityLabel(label)
    }
}

/// An icon on a disc, as things are shown in lists.
struct IconDisc: View {
    let icon: Icon
    var size: CGFloat = 42
    var ground: Color?
    var ink: Color?
    @Environment(\.tints) private var tints

    init(_ icon: Icon, size: CGFloat = 42, ground: Color? = nil, ink: Color? = nil) {
        self.icon = icon
        self.size = size
        self.ground = ground
        self.ink = ink
    }

    var body: some View {
        IconView(icon, size * 0.52, ink ?? tints.onAction).frame(width: size, height: size).background(ground ?? tints.action, in: Circle())
    }
}

extension Tints {
    /// The look of one's own places, the same wherever they appear, on the map too: the accent for home, the dark for work,
    /// the signal for the others.
    func look(_ role: Role) -> (ground: Color, ink: Color) {
        switch role {
        case .Home: (action, onAction)
        case .Work: (black, onBlack)
        default: (go, onGo)
        }
    }
}

struct RoleDisc: View {
    let role: Role
    let kind: Kind
    var size: CGFloat = 42
    @Environment(\.tints) private var tints

    var body: some View {
        let look = tints.look(role)
        let icon = switch role {
        case .Home: Icons.Home
        case .Work: Icons.Work
        case .Parked: Icons.Parking
        case .Favorite: kind == .Place || kind.isAddress ? Icons.Star : Icons.of(kind)
        }
        IconDisc(icon, size: size, ground: look.ground, ink: look.ink)
    }
}

/// One of the actions under a place's name, in a `WeightedRow`. `described`: what it does, when its label only gives a figure.
struct ActionButton: View {
    let icon: Icon
    let label: String
    var primary = false
    var weight: CGFloat = 1
    var described: String?
    let action: () -> Void
    @Environment(\.tints) private var tints

    init(_ icon: Icon, _ label: String, primary: Bool = false, weight: CGFloat = 1, described: String? = nil, action: @escaping () -> Void) {
        self.icon = icon
        self.label = label
        self.primary = primary
        self.weight = weight
        self.described = described
        self.action = action
    }

    var body: some View {
        let ink = primary ? tints.onAction : tints.tint
        VStack(spacing: 3) {
            IconView(icon, 22, ink)
            // At its own size when it fits its button; otherwise the largest size that does, down to four fifths, then cut.
            Text(label).style(Type.label).foregroundStyle(ink).lineLimit(1).minimumScaleFactor(0.8)
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity, minHeight: 62)
        .background(primary ? tints.action : tints.fill, in: .button)
        .tap(action)
        .accessibilityElement(children: described == nil ? .combine : .ignore)
        .accessibilityLabel(described ?? label)
        .layoutValue(key: Weight.self, value: weight)
    }
}

/// Its children side by side, on as many lines as they need. `spacing` between two of a line, `lines` between lines.
struct Flow: Layout {
    var spacing: CGFloat = 8
    var lines: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(proposal.width ?? .infinity, subviews)
        let width = rows.map { $0.width }.max() ?? 0
        let height = rows.map(\.height).reduce(0, +) + lines * CGFloat(max(rows.count - 1, 0))
        return CGSize(width: proposal.width ?? width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(bounds.width, subviews) {
            var x = bounds.minX
            for i in row.items {
                let size = subviews[i].sizeThatFits(.unspecified)
                subviews[i].place(at: CGPoint(x: x, y: y + (row.height - size.height) / 2), anchor: .topLeading, proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + lines
        }
    }

    private struct Row {
        var items: [Int] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func arrange(_ width: CGFloat, _ subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var row = Row()
        for (i, view) in subviews.enumerated() {
            let size = view.sizeThatFits(.unspecified)
            let wider = row.items.isEmpty ? size.width : row.width + spacing + size.width
            if !row.items.isEmpty && wider > width {
                rows.append(row)
                row = Row()
            }
            row.width = row.items.isEmpty ? size.width : row.width + spacing + size.width
            row.height = max(row.height, size.height)
            row.items.append(i)
        }
        if !row.items.isEmpty { rows.append(row) }
        return rows
    }
}

/// What share of a `WeightedRow` a view takes.
struct Weight: LayoutValueKey {
    static let defaultValue: CGFloat = 1
}

/// A row whose width is shared out between its children in proportion to their `Weight`.
struct WeightedRow: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? subviews.map { $0.sizeThatFits(.unspecified).width }.reduce(0, +) + spacing * CGFloat(max(subviews.count - 1, 0))
        let heights = zip(subviews, shares(width, subviews)).map { $0.sizeThatFits(ProposedViewSize(width: $1, height: nil)).height }
        return CGSize(width: width, height: heights.max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        for (view, width) in zip(subviews, shares(bounds.width, subviews)) {
            view.place(at: CGPoint(x: x, y: bounds.minY), anchor: .topLeading, proposal: ProposedViewSize(width: width, height: nil))
            x += width + spacing
        }
    }

    private func shares(_ width: CGFloat, _ subviews: Subviews) -> [CGFloat] {
        let total = subviews.map { $0[Weight.self] }.reduce(0, +)
        let room = max(0, width - spacing * CGFloat(max(subviews.count - 1, 0)))
        return subviews.map { total > 0 ? room * $0[Weight.self] / total : 0 }
    }
}

/// A full-width or inline button with words.
struct WordButton: View {
    let text: String
    var icon: Icon?
    var ground: Color?
    var ink: Color?
    var wide = false
    var enabled = true
    let action: () -> Void
    @Environment(\.tints) private var tints

    init(_ text: String, icon: Icon? = nil, ground: Color? = nil, ink: Color? = nil, wide: Bool = false, enabled: Bool = true, action: @escaping () -> Void) {
        self.text = text
        self.icon = icon
        self.ground = ground
        self.ink = ink
        self.wide = wide
        self.enabled = enabled
        self.action = action
    }

    var body: some View {
        let ink = ink ?? tints.tint
        HStack(spacing: 8) {
            if let icon { IconView(icon, 19, ink) }
            Text(text).style(Type.strong.sized(Type.body.size)).foregroundStyle(ink).lineLimit(1)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .frame(maxWidth: wide ? .infinity : nil, minHeight: 48)
        .background(ground ?? tints.fill, in: Capsule())
        .tap(shape: Capsule(), enabled: enabled, action)
    }
}

/// A choice that can be on or off.
struct Choice: View {
    let text: String
    let on: Bool
    var icon: Icon?
    /// Without one, what holds it is touched: a menu.
    let action: (() -> Void)?
    @Environment(\.tints) private var tints

    init(_ text: String, on: Bool, icon: Icon? = nil, action: (() -> Void)? = nil) {
        self.text = text
        self.on = on
        self.icon = icon
        self.action = action
    }

    var body: some View {
        let ink = on ? tints.onAction : tints.text
        let chip = HStack(spacing: 6) {
            if let icon { IconView(icon, 17, ink) }
            Text(text).style(Type.label).foregroundStyle(ink).lineLimit(1)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .frame(minHeight: 40)
        .background(on ? tints.action : tints.fill, in: Capsule())
        .animation(.easeInOut(duration: 0.2), value: on)
        // Drawn 40 high, touched on 48.
        .frame(minWidth: 48, minHeight: 48)
        .contentShape(Rectangle())
        Group {
            if let action { chip.onTapGesture(perform: action) } else { chip }
        }
        .accessibilityElement()
        .accessibilityLabel(text)
        .accessibilityAddTraits(on ? [.isButton, .isSelected] : .isButton)
    }
}

/// The head of a block of the card.
struct Heading<Trailing: View>: View {
    let text: String
    var action: (() -> Void)?
    @ViewBuilder let trailing: () -> Trailing
    @Environment(\.tints) private var tints

    init(_ text: String, action: (() -> Void)?, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.text = text
        self.action = action
        self.trailing = trailing
    }

    init(_ text: String, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(text, action: nil, trailing: trailing)
    }

    var body: some View {
        HStack(spacing: 0) {
            HStack(spacing: 0) {
                Text(text).style(Type.heading).lineLimit(1)
                if action != nil { IconView(Icons.Forward, 16, tints.soft).padding(.leading, 4) }
            }
            .frame(minHeight: action == nil ? nil : 48)
            .modifier(Tappable(shape: .badge, action: action))
            .accessibilityAddTraits(.isHeader)
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .padding(.leading, 18)
        .padding(.trailing, 12)
        .frame(minHeight: 40)
    }
}

extension Heading where Trailing == EmptyView {
    init(_ text: String, action: (() -> Void)? = nil) {
        self.init(text, action: action) { EmptyView() }
    }
}

/// Tapped when there is something to do, and left as it is when there is not.
struct Tappable<S: Shape>: ViewModifier {
    let shape: S
    var onLong: (() -> Void)?
    let action: (() -> Void)?

    func body(content: Content) -> some View {
        if let action { content.tap(shape: shape, onLong: onLong, action) } else { content }
    }
}

/// A line of a list: what it is, its name, what goes with it.
struct ListRow<Under: View, Lead: View, Trailing: View>: View {
    let title: String
    var onLong: (() -> Void)?
    var action: (() -> Void)?
    @ViewBuilder let under: () -> Under
    @ViewBuilder let lead: () -> Lead
    @ViewBuilder let trailing: () -> Trailing
    @Environment(\.tints) private var tints

    init(
        _ title: String, onLong: (() -> Void)? = nil, action: (() -> Void)? = nil,
        @ViewBuilder under: @escaping () -> Under = { EmptyView() }, @ViewBuilder lead: @escaping () -> Lead = { EmptyView() }, @ViewBuilder trailing: @escaping () -> Trailing = { EmptyView() }
    ) {
        self.title = title
        self.onLong = onLong
        self.action = action
        self.under = under
        self.lead = lead
        self.trailing = trailing
    }

    var body: some View {
        HStack(spacing: 13) {
            lead()
            VStack(alignment: .leading, spacing: 0) {
                Text(title).style(Type.row).lineLimit(2)
                under().foregroundStyle(tints.soft)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, minHeight: 60)
        .modifier(Tappable(shape: Rectangle(), onLong: onLong, action: action))
    }
}

/// The quiet second line of a list row.
struct Under: View {
    let text: String
    var color: Color?
    var lines = 1
    @Environment(\.tints) private var tints

    init(_ text: String, color: Color? = nil, lines: Int = 1) {
        self.text = text
        self.color = color
        self.lines = lines
    }

    var body: some View {
        Text(text).style(Type.small).foregroundStyle(color ?? tints.soft).lineLimit(lines)
    }
}

/// A hairline between rows, starting where their text does.
struct Rule: View {
    var start: CGFloat = 18
    var end: CGFloat = 18
    @Environment(\.tints) private var tints

    var body: some View {
        tints.line.frame(height: 1).padding(.leading, start).padding(.trailing, end)
    }
}

/// An icon that tells something by itself: read out as `said`.
struct SaidIcon: View {
    let icon: Icon
    let size: CGFloat
    let color: Color
    let said: String

    init(_ icon: Icon, _ size: CGFloat, _ color: Color, said: String) {
        self.icon = icon
        self.size = size
        self.color = color
        self.said = said
    }

    var body: some View {
        ZStack { IconView(icon, size, color) }.accessibilityElement(children: .ignore).accessibilityLabel(said)
    }
}

/// The badge of a line, in the colors of its network; without any, in the other color of the theme, as on the map.
struct LineBadge: View {
    let line: String?
    let kind: Kind?
    let color: RGB?
    let textColor: RGB?
    var small = false
    @Environment(\.tints) private var tints

    init(_ line: String?, _ kind: Kind?, _ color: RGB?, _ textColor: RGB?, small: Bool = false) {
        self.line = line
        self.kind = kind
        self.color = color
        self.textColor = textColor
        self.small = small
    }

    var body: some View {
        let ground = color ?? tints.shades.other
        // Some networks publish no text color, or one that cannot be read on the line's own.
        let ink: RGB = color == nil ? tints.shades.onOther : textColor.flatMap { contrastBetween($0, ground) >= 2.5 ? $0 : nil } ?? (luminance(ground) > 0.45 ? INK : WHITE)
        HStack(spacing: 4) {
            if let kind, line == nil || line!.count > 3 { IconView(Icons.of(kind), small ? 13 : 16, Color(ink)) }
            if let line { Text(line).style(small ? Type.label : Type.strong.sized(Type.body.size)).foregroundStyle(Color(ink)).lineLimit(1) }
        }
        .padding(.horizontal, small ? 5 : 7)
        .frame(minWidth: small ? 24 : 32, minHeight: small ? 22 : 28)
        .background(Color(ground), in: .badge)
        .overlay { if contrastBetween(ground, tints.shades.line) < 1.3 { RoundedRectangle(cornerRadius: Corners.badge).inset(by: 1).stroke(tints.line, lineWidth: 2) } }
    }
}

/// The shape of a line of text that is on its way.
struct Waiting: View {
    let width: CGFloat
    var height: CGFloat = 14
    var round = false
    @State private var lit = false
    @Environment(\.tints) private var tints

    var body: some View {
        RoundedRectangle(cornerRadius: round ? height / 2 : Corners.badge)
            .fill(tints.fill.opacity(lit ? 1 : 0.55))
            .frame(width: width, height: height)
            .onAppear { withAnimation(.linear(duration: 0.75).repeatForever(autoreverses: true)) { lit = true } }
    }
}

struct WaitingRows: View {
    let count: Int

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(0..<count, id: \.self) { i in
                HStack(spacing: 13) {
                    Waiting(width: 42, height: 42, round: true)
                    VStack(alignment: .leading, spacing: 8) {
                        Waiting(width: i % 2 == 0 ? 170 : 210, height: 15)
                        Waiting(width: i % 2 == 0 ? 120 : 90, height: 12)
                    }
                }
                .frame(height: 64)
                .padding(.horizontal, 18)
            }
        }
        .accessibilityHidden(true)
    }
}

/// What went wrong or what is missing, and what to do about it.
struct Notice: View {
    let text: String
    var icon: Icon = Icons.Info
    var action: String?
    var onAction: () -> Void = {}
    @Environment(\.tints) private var tints

    init(_ text: String, icon: Icon = Icons.Info, action: String? = nil, onAction: @escaping () -> Void = {}) {
        self.text = text
        self.icon = icon
        self.action = action
        self.onAction = onAction
    }

    var body: some View {
        HStack(spacing: 12) {
            IconView(icon, 22, tints.soft)
            Text(text).style(Type.small.lined(Type.body.line)).frame(maxWidth: .infinity, alignment: .leading)
            if let action {
                Text(action).style(Type.label).foregroundStyle(tints.tint).multilineTextAlignment(.center).padding(.horizontal, 12).padding(.vertical, 14).tap(shape: Capsule(), onAction)
            } else {
                Spacer().frame(width: 8)
            }
        }
        .padding(.leading, 16)
        .padding(.vertical, 12)
        .padding(.trailing, 8)
        .background(tints.fill, in: .group)
        .padding(.horizontal, 14)
    }
}
