import SwiftUI
import UIKit

/// How much of the card shows: its head, half the screen, or all of it.
enum Detent: String, CaseIterable { case Peek, Half, Full }

@Observable
final class CardState {
    /// Height shown, in points.
    private(set) var height: CGFloat = 0

    /// Where the card is, or is going.
    private(set) var target: Detent
    var head: CGFloat = 0
    var full: CGFloat = 0
    var wide = false
    @ObservationIgnored private var moving: Spring?

    init(_ initial: Detent) { target = initial }

    /// Height at a detent. Beside the map the card is whole or folded.
    func at(_ detent: Detent) -> CGFloat {
        if detent == .Peek { return min(head, full) }
        if detent == .Full || wide { return full }
        return max(full * 0.53, head)
    }

    func settle(_ detent: Detent, velocity: CGFloat = 0) {
        target = detent
        moving?.stop()
        moving = nil
        let to = at(detent)
        if UIAccessibility.isReduceMotionEnabled || full <= 0 {
            height = to
            return
        }
        moving = Spring(from: height, to: to, velocity: velocity) { [weak self] value, done in
            self?.height = value
            if done { self?.moving = nil }
        }
    }

    /// The sizes changed: stays at its detent.
    func measured() {
        if full <= 0 || moving != nil && height > 0 { return settle(target) }
        if height == 0 { height = at(target) } else if abs(height - at(target)) > 1 { settle(target) }
    }

    @discardableResult
    func drag(_ delta: CGFloat) -> CGFloat {
        moving?.stop()
        moving = nil
        let before = height
        height = min(max(height - delta, at(.Peek)), full)
        return before - height
    }

    func release(_ velocity: CGFloat) {
        // Upwards is negative.
        let stops = Detent.allCases.filter { !wide || $0 != .Half }
        let next: Detent
        if velocity < -CardState.FLING {
            next = stops.first { at($0) > height + 1 } ?? .Full
        } else if velocity > CardState.FLING {
            next = stops.last { at($0) < height - 1 } ?? .Peek
        } else {
            next = stops.min { abs(at($0) - height) < abs(at($1) - height) } ?? target
        }
        settle(next, velocity: -velocity)
    }

    /// The next of its heights, at a touch of its handle.
    func turn() {
        settle(target == .Peek ? .Half : target == .Half && !wide ? .Full : .Peek)
    }

    /// From this speed of the finger, in points a second, the card goes on to its next height.
    static let FLING: CGFloat = 340
}

/// The way of a spring between two heights, read again at each picture the screen draws.
private final class Spring: NSObject {
    private let from: Double
    private let to: Double
    private let velocity: Double
    private let started = CACurrentMediaTime()
    private let step: (CGFloat, Bool) -> Void
    private var link: CADisplayLink?

    init(from: CGFloat, to: CGFloat, velocity: CGFloat, step: @escaping (CGFloat, Bool) -> Void) {
        self.from = from
        self.to = to
        self.velocity = velocity
        self.step = step
        super.init()
        let link = CADisplayLink(target: self, selector: #selector(frame))
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    func stop() {
        link?.invalidate()
        link = nil
    }

    @objc private func frame(_ link: CADisplayLink) {
        let t = max(0, link.targetTimestamp - started)
        let damping = 0.88, natural = 420.0.squareRoot()
        let decay = damping * natural, turning = natural * (1 - damping * damping).squareRoot()
        let a = from - to, b = (velocity + decay * a) / turning
        let fade = exp(-decay * t), c = cos(turning * t), s = sin(turning * t)
        let away = fade * (a * c + b * s)
        let speed = fade * ((b * turning - decay * a) * c - (a * turning + decay * b) * s)
        if abs(away) < 0.4 && abs(speed) < 12 || t > 3 {
            stop()
            step(to, true)
        } else {
            step(to + away, false)
        }
    }
}

/// Whether the finger now on the screen moved the card: what it lifts from is then not tapped.
@Observable
final class CardTouch {
    static let shared = CardTouch()
    var dragged = false
}

/// A rounded box as tall as the part of the card that shows.
private struct Shown: Shape {
    let height: CGFloat
    let radius: CGFloat

    func path(in rect: CGRect) -> Path {
        let r = max(0, min(radius, height / 2))
        return Path(roundedRect: CGRect(x: 0, y: 0, width: rect.width, height: min(max(height, 0), rect.height)), cornerRadius: r, style: .circular)
    }
}

/// The height of the head of the panel shown: it is what stays when the card is folded.
struct HeadHeight: PreferenceKey {
    static let defaultValue: CGFloat? = nil
    static func reduce(value: inout CGFloat?, nextValue: () -> CGFloat?) { value = nextValue() ?? value }
}

/// The card over the map. In a narrow window it floats at the bottom and is pulled up and down; in a wide one it stands
/// at the left of the map. `bottom` is what the system's bars take under it.
struct FloatingCard<Content: View>: View {
    let state: CardState
    let wide: Bool
    let available: CGFloat
    let top: CGFloat
    let bottom: CGFloat
    let handleLabel: String
    let content: Content
    @Environment(\.tints) private var t

    init(_ state: CardState, wide: Bool, available: CGFloat, top: CGFloat, bottom: CGFloat, handleLabel: String, @ViewBuilder content: () -> Content) {
        self.state = state
        self.wide = wide
        self.available = available
        self.top = top
        self.bottom = bottom
        self.handleLabel = handleLabel
        self.content = content()
    }

    var body: some View {
        let margin: CGFloat = 8
        let fullHeight = max(0, available - top - margin - (wide ? max(bottom, margin) : margin))
        // The head of each panel tells its height: it is what stays when the card is folded.
        let bar = 18 + (wide ? 8 : max(bottom, 10))
        ZStack(alignment: .top) {
            // Behind the head, so that it is touched on 48 points wherever the head has nothing to touch itself.
            Color.clear.frame(maxWidth: .infinity).frame(height: 48).contentShape(Rectangle())
                .onTapGesture { state.turn() }
                .accessibilityElement()
                .accessibilityLabel(handleLabel)
                .accessibilityValue(state.target.rawValue)
                .accessibilityAddTraits(.isButton)
            VStack(spacing: 0) {
                Capsule().fill(t.line).frame(width: 36, height: 5).padding(.top, 2).frame(maxWidth: .infinity).frame(height: 18)
                content
            }
        }
        .frame(height: fullHeight, alignment: .top)
        .onPreferenceChange(HeadHeight.self) { head in
            guard let head else { return }
            state.head = head + bar
            state.measured()
        }
        .modifier(Showing(state: state, wide: wide, margin: margin))
        .frame(width: wide ? 392 : nil)
        .padding(.leading, wide ? 10 : margin)
        .padding(.trailing, wide ? 0 : margin)
        .padding(.top, wide ? top + margin : 0)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: wide ? .topLeading : .bottom)
        // Over the whole screen: `top` and `bottom` say what the system's bars take of it.
        .ignoresSafeArea()
        .onAppear { size(fullHeight) }
        .onChange(of: fullHeight) { size(fullHeight) }
        .onChange(of: wide) { size(fullHeight) }
    }

    private func size(_ full: CGFloat) {
        state.wide = wide
        state.full = full
        state.measured()
    }
}

/// What of the card shows at this moment: the only part of it drawn again while it moves.
private struct Showing: ViewModifier {
    let state: CardState
    let wide: Bool
    let margin: CGFloat
    @Environment(\.tints) private var t

    func body(content: Content) -> some View {
        let shape = Shown(height: state.height, radius: 32)
        content
            .background(Dragged(state: state))
            .background(t.card)
            .clipShape(shape)
            .contentShape(shape)
            // What of the card has nothing to touch is not the map's to move.
            .onTapGesture { }
            .compositingGroup()
            .raised(14, strength: 0.5)
            .offset(y: wide ? 0 : state.full - state.height - margin)
    }
}

/// The head and the body of a panel. The head stays when the card is folded; the body scrolls under it.
struct PanelFrame<Top: View, Under: View>: View {
    /// Whether it is the panel shown: its head is then the one the card folds to.
    let head: Bool
    let top: Top
    let under: Under

    init(_ head: Bool, @ViewBuilder top: () -> Top, @ViewBuilder body: () -> Under) {
        self.head = head
        self.top = top()
        self.under = body()
    }

    var body: some View {
        VStack(spacing: 0) {
            top.frame(maxWidth: .infinity, alignment: .topLeading)
                .background(GeometryReader { box in Color.clear.preference(key: HeadHeight.self, value: head ? box.size.height : nil) })
            under.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
    }
}

// ----- The finger on the card -----

/// Where the card is on the screen, for the finger that moves it.
private struct Dragged: UIViewRepresentable {
    let state: CardState

    func makeUIView(context: Context) -> Area { Area(state) }
    func updateUIView(_ view: Area, context: Context) { }

    final class Area: UIView {
        private let pan: CardPan

        init(_ state: CardState) {
            pan = CardPan(state)
            super.init(frame: .zero)
            isUserInteractionEnabled = false
            pan.area = self
        }

        required init?(coder: NSCoder) { nil }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            pan.watch(window)
        }
    }
}

/// The finger moves the card wherever it is put on it. Over a list, pulling up opens the card before the list scrolls, and
/// pulling down at the top of the list folds it.
private final class CardPan: NSObject, UIGestureRecognizerDelegate {
    private let state: CardState
    weak var area: UIView?
    private let pan = UIPanGestureRecognizer()
    private weak var list: UIScrollView?
    private var watching: NSKeyValueObservation?
    /// Where the list is kept while the card moves in its place.
    private var held: CGFloat?
    /// While the list is put back: putting it back is not a move to undo.
    private var putting = false
    private var last: CGFloat = 0

    init(_ state: CardState) {
        self.state = state
        super.init()
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        pan.addTarget(self, action: #selector(moved))
    }

    func watch(_ window: UIWindow?) {
        pan.view?.removeGestureRecognizer(pan)
        window?.addGestureRecognizer(pan)
    }

    func gestureRecognizer(_ recognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard let area else { return false }
        let at = touch.location(in: area)
        guard at.x >= 0, at.x <= area.bounds.width, at.y >= 0, at.y <= state.height else { return false }
        CardTouch.shared.dragged = false
        release()
        var above = touch.view
        var found: UIScrollView?
        while let view = above, found == nil {
            // A row of chips scrolls sideways: the list it is in is the one that counts.
            if let scroll = view as? UIScrollView, scroll.contentSize.width <= scroll.bounds.width + 1 || scroll.alwaysBounceVertical { found = scroll }
            above = view.superview
        }
        list = found
        return true
    }

    func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
        let speed = pan.velocity(in: pan.view)
        return abs(speed.y) > abs(speed.x)
    }

    func gestureRecognizer(_ recognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

    private func hold(_ list: UIScrollView, at offset: CGFloat) {
        // On a whole pixel: a list put between two moves to one of them, and would be put back without end.
        let scale = list.traitCollection.displayScale > 0 ? list.traitCollection.displayScale : 3
        let offset = (offset * scale).rounded() / scale
        held = offset
        put(list, offset)
        if watching == nil {
            watching = list.observe(\.contentOffset) { [weak self] list, _ in
                guard let self, let held = self.held else { return }
                self.put(list, held)
            }
        }
    }

    private func put(_ list: UIScrollView, _ offset: CGFloat) {
        guard !putting, abs(list.contentOffset.y - offset) > 0.01 else { return }
        putting = true
        list.contentOffset.y = offset
        putting = false
    }

    private func release() {
        held = nil
        watching = nil
    }

    @objc private func moved() {
        switch pan.state {
        case .began:
            CardTouch.shared.dragged = true
            // The finger had to move a little before it was known to be moving: that much is not the card's.
            pan.setTranslation(.zero, in: pan.view)
            last = 0
        case .changed:
            let now = pan.translation(in: pan.view).y
            let delta = now - last
            last = now
            guard let list, !state.wide else {
                if list == nil { state.drag(delta) }
                return
            }
            let top = -list.adjustedContentInset.top
            let offset = held ?? list.contentOffset.y
            if delta < 0, state.height < state.full {
                // Pulling up opens the card before its content scrolls.
                let taken = state.drag(delta)
                hold(list, at: offset - (delta - taken))
                if state.height >= state.full { release() }
            } else if delta > 0, offset <= top + 0.5 {
                state.drag(delta)
                hold(list, at: top)
            } else {
                release()
            }
        case .ended, .cancelled, .failed:
            let speed = pan.state == .ended ? pan.velocity(in: pan.view).y : 0
            guard let list, !state.wide else {
                if list == nil { state.release(speed) }
                return
            }
            if state.height < state.full - 1 {
                state.release(speed)
                // The list does not go on by itself under a card that moves.
                let offset = held ?? list.contentOffset.y
                hold(list, at: offset)
                DispatchQueue.main.async { [weak self, weak list] in
                    list?.setContentOffset(CGPoint(x: list?.contentOffset.x ?? 0, y: offset), animated: false)
                    self?.release()
                }
            } else {
                release()
            }
        default:
            break
        }
    }
}
