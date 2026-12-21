import LinkPresentation
import SwiftUI
import UIKit

/**
 * The year, told: a page after the other, each for a while. A touch on the right goes on to the next one, a touch on the
 * left back to the one before; a finger kept down holds the page, alone on the screen; and the pages are also passed by
 * hand, upwards, each ground rising over the one before as the next band of four.
 */
struct YearTale: View {
    let model: AppModel
    let story: YearStory
    let onClose: () -> Void
    @Environment(\.tints) private var tints
    @Environment(\.dynamicTypeSize) private var chosen
    @State private var s: Teller
    @GestureState private var touching = false

    init(model: AppModel, story: YearStory, onClose: @escaping () -> Void) {
        self.model = model
        self.story = story
        self.onClose = onClose
        // With the animations of the phone off, each page is there at once, and stays until it is passed.
        let moving = !UIAccessibility.isReduceMotionEnabled
        _s = State(initialValue: Teller(taleHeld ?? (moving ? nil : DONE), moving))
    }

    var body: some View {
        GeometryReader { outer in
            let insets = outer.safeAreaInsets
            GeometryReader { box in
                let wide = box.size.width
                let high = box.size.height
                let unit = tellingUnit(wide, high)
                let top = insets.top + 66
                let bottom = insets.bottom + 76
                let large = UIFontMetrics.default.scaledValue(for: 100, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(chosen))) / 100
                ZStack(alignment: .topLeading) {
                    Ink
                    if !s.slides.isEmpty {
                        Pages(s: s, wide: wide, high: high, unit: unit, top: top, bottom: bottom, large: large.clamped(1, 1.3))
                            .contentShape(Rectangle())
                            .gesture(
                                DragGesture(minimumDistance: 0)
                                    .updating($touching) { _, on, _ in on = true }
                                    .onChanged { s.touch($0, high) }
                                    .onEnded { s.lift($0, wide, high, onClose) }
                            )
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(s.slides[s.current].spoken)
                            .accessibilityAction(.escape) { onClose() }
                        Over(s: s, insets: insets, wide: wide, unit: unit, onClose: onClose)
                    }
                }
                .frame(width: wide, height: high)
            }
            .ignoresSafeArea()
        }
        .preference(key: TaleBright.self, value: s.bright)
        .onAppear {
            // Who explores the screen by touch passes the pages with buttons, when they wish.
            s.load(model, story, tints.shades.palette, talking())
            s.active = UIApplication.shared.applicationState == .active
        }
        .onDisappear { s.stop() }
        .onChange(of: touching) { if !touching { DispatchQueue.main.async { s.drop() } } }
        .onChange(of: tints.shades.palette) { s.load(model, story, tints.shades.palette, s.talk) }
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.voiceOverStatusDidChangeNotification)) { _ in
            if s.talk != talking() { s.load(model, story, tints.shades.palette, talking()) }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in s.active = true }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in s.active = false }
    }
}

/// For the lab build alone: the time every page is held at, in seconds, instead of going by.
var taleHeld: CGFloat?

/// How many pixels a unit is: 1080 of them across a phone, no more of a screen than they are there on a wider one, and 1620 of them at least from top to bottom.
private func tellingUnit(_ wide: CGFloat, _ high: CGFloat) -> CGFloat { min(min(wide / WIDE, 0.42), high / LOW) }

extension DrawScope {
    /// Draws in units on a canvas of pixels.
    fileprivate func units(_ unit: CGFloat, _ draw: () -> Void) {
        scale(unit) { part(CGSize(width: size.width / unit, height: size.height / unit), draw) }
    }
}

/// The screen is explored by touch, and read aloud.
private func talking() -> Bool { UIAccessibility.isVoiceOverRunning }

private struct TaleBright: PreferenceKey {
    static let defaultValue = true
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = nextValue() }
}

private struct Pages: View {
    let s: Teller
    let wide: CGFloat
    let high: CGFloat
    let unit: CGFloat
    let top: CGFloat
    let bottom: CGFloat
    let large: CGFloat

    var body: some View {
        let position = s.position
        let last = s.slides.count - 1
        let from = Int(floor(position)).clamped(0, last)
        let to = Int(ceil(position)).clamped(0, last)
        ZStack(alignment: .topLeading) {
            ForEach(from...to, id: \.self) { index in
                let ground = s.grounds[index]
                Page(
                    s: s, index: index, slide: s.slides[index], ground: ground, all: s.all,
                    t: s.stopped ?? (index == s.clocked ? s.time : 0), unit: unit, top: top, bottom: bottom, large: large, clocked: index == s.clocked
                )
                .equatable()
                // What is on a page moves slower than its ground: the next ground rises over it.
                .offset(y: ground != nil ? -(CGFloat(index) - position) * high * LAG : 0)
                .frame(width: wide, height: high)
                .background(ground.map { Color($0.color) } ?? Ink)
                .clipped()
                .offset(y: (CGFloat(index) - position) * high)
                .accessibilityHidden(true)
            }
        }
        .frame(width: wide, height: high, alignment: .topLeading)
    }
}

private struct Page: View, Equatable {
    let s: Teller
    let index: Int
    let slide: Slide
    let ground: Ground?
    let all: Grounds
    let t: CGFloat
    let unit: CGFloat
    let top: CGFloat
    let bottom: CGFloat
    let large: CGFloat
    let clocked: Bool

    static func == (a: Page, b: Page) -> Bool {
        a.index == b.index && a.slide === b.slide && a.ground === b.ground && a.all === b.all && a.t == b.t && a.unit == b.unit && a.top == b.top
            && a.bottom == b.bottom && a.large == b.large && a.clocked == b.clocked
    }

    var body: some View {
        Canvas { context, size in
            context.withCGContext { cg in
                let d = DrawScope(cg, size)
                let pen = Pen(d, s.sheet, all, ground ?? all[0], t, large: large)
                d.units(unit) { if ground == nil { slide.whole?(d, pen, top / unit, bottom / unit) } else { d.page(pen, slide, top / unit, bottom / unit) } }
                if clocked { s.settled(index, pen.until) }
            }
        }
    }
}

private struct Over: View {
    let s: Teller
    let insets: EdgeInsets
    let wide: CGFloat
    let unit: CGFloat
    let onClose: () -> Void
    @Environment(\.tints) private var tints

    var body: some View {
        let seen = s.seen
        let slide = s.slides[seen]
        let ink = s.bright ? Ink : Paper
        // Kept down for more than a moment, the finger is alone with the page.
        let clear: Double = s.held ? 0 : 1
        let fade: Animation = s.held ? .timingCurve(0.4, 0, 0.2, 1, duration: 0.18).delay(0.24) : .timingCurve(0.4, 0, 0.2, 1, duration: 0.16)
        ZStack(alignment: .topLeading) {
            VStack(spacing: 0) {
                // Where one is among the pages, and how long the one looked at still stays.
                Marks(s: s, ink: ink)
                    .frame(height: 3)
                    .padding(.horizontal, 14)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                HStack(spacing: 0) {
                    Spacer(minLength: 0)
                    DiscButton(Icons.Close, string(.close), ground: .clear, ink: ink, size: 44) { onClose() }
                }
                .padding(.top, 2)
                .padding(.trailing, 6)
            }
            .padding(.top, insets.top + 8)
            .padding(.leading, insets.leading)
            .padding(.trailing, insets.trailing)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .opacity(clear)
            .animation(fade, value: s.held)
            Group {
                // The four bands are what the year comes to, and what is sent first; the other pages are sent more quietly.
                if !slide.name.isEmpty && slide.told == nil {
                    WordButton(string(.share), icon: Icons.Share, ground: tints.go, ink: tints.onGo, wide: true, enabled: !s.busy) { s.send(seen) }
                        .frame(maxWidth: 420)
                        .padding(.horizontal, 24)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                } else if !slide.name.isEmpty {
                    // Under the words of the page, from where they begin.
                    let edge = (wide - min(wide - 2 * EDGE * unit, COLUMN * unit)) / 2
                    WordButton(string(.share), icon: Icons.Share, ground: .clear, ink: ink, enabled: !s.busy) { s.send(seen) }
                        .padding(.leading, max(edge - 18, 0))
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                }
                if s.talk {
                    HStack(spacing: 0) {
                        if seen > 0 { DiscButton(Icons.Up, string(.tale_before), ground: .clear, ink: slide.told == nil ? Paper : ink, size: 48) { s.go(-1) } }
                        if seen < s.slides.count - 1 { DiscButton(Icons.Down, string(.tale_next), ground: .clear, ink: slide.told == nil ? Paper : ink, size: 48) { s.go(1) } }
                    }
                    .padding(.trailing, 10)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                }
            }
            .padding(.bottom, insets.bottom + 14)
            .opacity(clear)
            .animation(fade, value: s.held)
        }
    }
}

private struct Marks: View {
    let s: Teller
    let ink: Color

    var body: some View {
        let count = s.slides.count
        let current = s.current
        let clocked = s.clocked
        let told = s.told
        let full = s.still || s.talk
        Canvas { context, size in
            let gap: CGFloat = 3
            let each = (size.width - gap * CGFloat(count - 1)) / CGFloat(count)
            for i in 0..<count {
                let x = CGFloat(i) * (each + gap)
                context.fill(Path(roundedRect: CGRect(x: x, y: 0, width: each, height: size.height), cornerRadius: size.height / 2), with: .color(ink.opacity(0.28)))
                let part: CGFloat = i < current ? 1 : i > current ? 0 : full || i == count - 1 ? 1 : clocked != i ? 0 : told
                if part > 0 { context.fill(Path(roundedRect: CGRect(x: x, y: 0, width: each * part, height: size.height), cornerRadius: size.height / 2), with: .color(ink)) }
            }
        }
    }
}

@MainActor @Observable
private final class Teller {
    let stopped: CGFloat?
    let moving: Bool
    let sheet = Pen.Sheet()
    private(set) var slides: [Slide] = []
    private(set) var grounds: [Ground?] = []
    private(set) var all = Grounds(Palettes.default)
    private(set) var talk = false
    @ObservationIgnored private var title = ""
    @ObservationIgnored private var year = 0

    // The page that is being told, the time it is drawn at, and how much of its stay has gone by. They are written when
    // they change and no more often: a page on which nothing moves any more is not drawn again.
    private(set) var clocked = -1
    private(set) var time: CGFloat = 0
    private(set) var told: CGFloat = 0
    // For each page, the time at which nothing moves on it any more: it says so each time it is drawn.
    @ObservationIgnored private var settle: [CGFloat] = []
    private(set) var held = false
    private(set) var busy = false
    @ObservationIgnored var active = true
    @ObservationIgnored private var sharing = false

    private(set) var position: CGFloat = 0
    private(set) var seen = 0
    private(set) var current = 0
    @ObservationIgnored private var scrolling = false
    @ObservationIgnored private var motion: Motion?
    // While a page turns by itself the pages are not in the hand: a touch then passes another one, and stops none halfway.
    @ObservationIgnored private var turning = 0

    @ObservationIgnored private var clock: CGFloat = 0
    @ObservationIgnored private var since: CFTimeInterval?
    @ObservationIgnored private var running = false
    @ObservationIgnored private var waiting = false
    @ObservationIgnored private var resume = false
    @ObservationIgnored private var ticker: Ticker?

    @ObservationIgnored private var pressed: CFTimeInterval?
    @ObservationIgnored private var dragFrom: CGFloat?
    @ObservationIgnored private var pullable = false

    init(_ stopped: CGFloat?, _ moving: Bool) {
        self.stopped = stopped
        self.moving = moving
    }

    var still: Bool { stopped != nil }
    private var alone: Bool { !talk }
    private var looked: Bool { active && !sharing }

    /// The four bands begin with a bright one: the clock and the icons of the system are read on each ground.
    var bright: Bool { grounds.isEmpty ? true : grounds[seen.clamped(0, grounds.count - 1)]?.bright ?? true }

    func load(_ model: AppModel, _ story: YearStory, _ palette: String, _ talk: Bool) {
        self.talk = talk
        title = string(.year_title, story.year.year)
        year = story.year.year
        let made = tale(model, story, Locale.current, hint: !talk && moving)
        // The grounds of the theme in their order, whatever pages the year has.
        let all = Grounds(Palettes.of(palette))
        var n = 0
        grounds = made.map { slide in
            if slide.told == nil { return nil }
            defer { n += 1 }
            return all[n]
        }
        self.all = all
        slides = made
        settle = Array(repeating: .infinity, count: made.count)
        let last = CGFloat(made.count - 1)
        if position > last { place(last) }
        current = current.clamped(0, made.count - 1)
        restart()
    }

    func stop() {
        ticker?.stop()
        ticker = nil
    }

    func settled(_ index: Int, _ until: CGFloat) {
        if index < settle.count { settle[index] = until }
    }

    private func place(_ to: CGFloat) {
        if position != to { position = to }
        let page = Int(to.rounded()).clamped(0, max(slides.count - 1, 0))
        if seen != page { seen = page }
    }

    // The time of the page that is looked at: it begins again each time one comes to it.
    private func restart() {
        clock = 0
        if time != 0 { time = 0 }
        if told != 0 { told = 0 }
        clocked = current
        since = nil
        waiting = false
        resume = false
        running = !still
        tick()
    }

    private func tick() {
        if (running || motion != nil) && ticker == nil {
            ticker = Ticker { [weak self] now in
                guard let self else { return false }
                self.frame(now)
                return true
            }
        }
    }

    private func frame(_ now: CFTimeInterval) {
        if let m = motion { step(m, now) }
        if running && !waiting && !resume {
            let dt = since.map { CGFloat(now - $0) } ?? 0
            since = now
            count(dt)
        } else {
            since = nil
        }
        if !running && motion == nil { stop() }
    }

    private func count(_ dt: CGFloat) {
        let going = !held && !busy && looked && !scrolling
        if going { clock += min(dt, 0.1) }
        let seconds = slides[current].seconds
        let leaves = alone && current < slides.count - 1
        // A page that stays moves no longer than it is told.
        let rest = leaves ? settle[current] : min(settle[current], seconds)
        let now = min(clock, rest)
        if time != now { time = now }
        // The mark of the page goes on by half a pixel at a time, not at every frame.
        if leaves {
            let part = floor(min(clock / seconds, 1) * STEPS) / STEPS
            if told != part { told = part }
        }
        // And it needs no time once nothing moves on it.
        if !leaves && clock > rest + 0.25 {
            running = false
            return
        }
        if going && leaves && clock >= seconds {
            waiting = true
            turn(current + 1) { [weak self] finished in
                guard let self else { return }
                self.waiting = false
                // Another turn took its place: if that one ends here again, the page is told again.
                if !finished { self.resume = true }
            }
        }
    }

    func go(_ by: Int) {
        let from = scrolling ? (motion?.to ?? seen) : seen
        let to = (from + by).clamped(0, slides.count - 1)
        // Before the first page there is none: it begins again.
        if to == from {
            if by < 0 { restart() }
            return
        }
        turn(to)
    }

    private func turn(_ to: Int, _ done: ((Bool) -> Void)? = nil) {
        cancel()
        turning += 1
        scrolling = true
        motion = Motion(from: position, to: to, start: CACurrentMediaTime(), velocity: 0, turn: true, done: done)
        tick()
    }

    private func cancel() {
        guard let m = motion else { return }
        motion = nil
        if m.turn { turning -= 1 }
        m.done?(false)
    }

    private func step(_ m: Motion, _ now: CFTimeInterval) {
        let t = CGFloat(max(0, now - m.start))
        if m.turn {
            let k = min(t * 1000 / TURN, 1)
            place(m.from + (CGFloat(m.to) - m.from) * Out.transform(k))
            if k >= 1 { end(m) }
            return
        }
        let away = m.from - CGFloat(m.to)
        let b = m.velocity + SPRING * away
        let fade = exp(-SPRING * t)
        let x = (away + b * t) * fade
        let speed = (b - SPRING * (away + b * t)) * fade
        if abs(x) < 0.0005 && abs(speed) < 0.01 || t > 2 { end(m) } else { place(CGFloat(m.to) + x) }
    }

    private func end(_ m: Motion) {
        motion = nil
        if m.turn { turning -= 1 }
        place(CGFloat(m.to))
        scrolling = false
        if current != m.to {
            current = m.to
            restart()
            if talk { UIAccessibility.post(notification: .announcement, argument: slides[current].spoken) }
        } else if resume {
            resume = false
            clock = 0
        }
        m.done?(true)
    }

    func touch(_ v: DragGesture.Value, _ high: CGFloat) {
        if pressed == nil {
            pressed = CACurrentMediaTime()
            held = true
            pullable = position <= 0.0001
        }
        if dragFrom == nil && turning == 0 && abs(v.translation.height) > SLOP {
            held = false
            if let m = motion, !m.turn { motion = nil }
            dragFrom = position
            scrolling = true
        }
        if let from = dragFrom { place((from - v.translation.height / high).clamped(0, CGFloat(slides.count - 1))) }
    }

    func lift(_ v: DragGesture.Value, _ wide: CGFloat, _ high: CGFloat, _ onClose: () -> Void) {
        defer {
            pressed = nil
            dragFrom = nil
            held = false
        }
        if let from = dragFrom {
            let pull = pullable ? v.translation.height : 0
            if pull > 100 || pull > 30 && v.velocity.height > 600 { onClose() }
            let start = Int(from.rounded())
            let fling = abs(v.velocity.height) >= FLING
            let target = (fling ? (v.velocity.height < 0 ? Int(floor(position)) + 1 : Int(ceil(position)) - 1) : Int(position.rounded()))
                .clamped(start - 1, start + 1).clamped(0, slides.count - 1)
            motion = Motion(from: position, to: target, start: CACurrentMediaTime(), velocity: -v.velocity.height / high, turn: false, done: nil)
            tick()
            return
        }
        // A finger kept down holds the page: it passes none when it lets go.
        if let at = pressed, CACurrentMediaTime() - at < LONG { go(v.location.x < wide / 3 ? -1 : 1) }
    }

    func drop() {
        if pressed == nil { return }
        pressed = nil
        held = false
        if dragFrom == nil { return }
        dragFrom = nil
        motion = Motion(from: position, to: Int(position.rounded()).clamped(0, slides.count - 1), start: CACurrentMediaTime(), velocity: 0, turn: false, done: nil)
        tick()
    }

    func send(_ index: Int) {
        let slide = slides[index]
        busy = true
        let image = picture(sheet, slide, all, grounds[index], title)
        let name = "Maps-Wrapped-\(year)\(slide.told == nil ? "" : "-\(slide.name)").png"
        let title = title
        Task {
            let file = await write(image, name)
            busy = false
            guard let file else { return }
            sharing = true
            share(file, title) { [weak self] in self?.sharing = false }
        }
    }
}

private final class Motion {
    let from: CGFloat
    let to: Int
    let start: CFTimeInterval
    let velocity: CGFloat
    let turn: Bool
    let done: ((Bool) -> Void)?

    init(from: CGFloat, to: Int, start: CFTimeInterval, velocity: CGFloat, turn: Bool, done: ((Bool) -> Void)?) {
        self.from = from
        self.to = to
        self.start = start
        self.velocity = velocity
        self.turn = turn
        self.done = done
    }
}

@MainActor
private final class Ticker: NSObject {
    private let step: (CFTimeInterval) -> Bool
    private var link: CADisplayLink?

    init(_ step: @escaping (CFTimeInterval) -> Bool) {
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

    @objc private func frame(_ link: CADisplayLink) { if !step(link.targetTimestamp) { stop() } }
}

/// A page as a picture to send, upright, 1080 by 1920: all of it there, no place named, and signed.
@MainActor
private func picture(_ sheet: Pen.Sheet, _ slide: Slide, _ all: Grounds, _ ground: Ground?, _ title: String) -> UIImage {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    format.opaque = true
    return UIGraphicsImageRenderer(size: CGSize(width: WIDE, height: HIGH), format: format).image { context in
        let d = DrawScope(context.cgContext, CGSize(width: WIDE, height: HIGH))
        let pen = Pen(d, sheet, all, ground ?? all[0], DONE, picture: true)
        if let whole = slide.whole { return whole(d, pen, 24, 30) }
        d.drawRect(pen.ground.color)
        d.page(pen, slide, 96, 190)
        pen.text(title, .Title, 44, pen.ground.ink, EDGE, HIGH - 76)
        pen.text(string(.app_name), .Title, 44, pen.ground.ink, WIDE - EDGE, HIGH - 76, at: Pen.END)
    }
}

/// Nothing of where one lives is in it: distances, counts, hours, a line and a day.
private func write(_ image: UIImage, _ name: String) async -> URL? {
    await Task.detached {
        guard let data = image.pngData(), let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        let folder = caches.appendingPathComponent("share", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent(name)
        return (try? data.write(to: file)) != nil ? file : nil
    }.value
}

@MainActor
private func share(_ file: URL, _ title: String, _ done: @escaping () -> Void) {
    guard let top = topController() else { return done() }
    let sheet = UIActivityViewController(activityItems: [Sent(file, title)], applicationActivities: nil)
    sheet.completionWithItemsHandler = { _, _, _, _ in done() }
    if let pop = sheet.popoverPresentationController {
        pop.sourceView = top.view
        pop.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
        pop.permittedArrowDirections = []
    }
    top.present(sheet, animated: true)
}

private final class Sent: NSObject, UIActivityItemSource {
    let file: URL
    let title: String

    init(_ file: URL, _ title: String) {
        self.file = file
        self.title = title
    }

    func activityViewControllerPlaceholderItem(_ activityViewController: UIActivityViewController) -> Any { file }

    func activityViewController(_ activityViewController: UIActivityViewController, itemForActivityType activityType: UIActivity.ActivityType?) -> Any? { file }

    func activityViewController(_ activityViewController: UIActivityViewController, subjectForActivityType activityType: UIActivity.ActivityType?) -> String { title }

    func activityViewControllerLinkMetadata(_ activityViewController: UIActivityViewController) -> LPLinkMetadata? {
        let metadata = LPLinkMetadata()
        // The system shows it above the list of apps.
        metadata.title = title
        metadata.originalURL = file
        metadata.imageProvider = NSItemProvider(contentsOf: file)
        return metadata
    }
}

@MainActor
private func topController() -> UIViewController? {
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    guard let scene = scenes.first(where: { $0.activationState == .foregroundActive }) ?? scenes.first, var top = scene.keyWindow?.rootViewController else { return nil }
    while let next = top.presentedViewController { top = next }
    return top
}

final class TaleController: UIHostingController<AnyView> {
    var bright = true {
        didSet { if bright != oldValue { setNeedsStatusBarAppearanceUpdate() } }
    }

    var onEscape: (() -> Void)?

    override var preferredStatusBarStyle: UIStatusBarStyle { bright ? .darkContent : .lightContent }

    override func accessibilityPerformEscape() -> Bool {
        onEscape?()
        return true
    }
}

@MainActor @Observable
private final class Curtain {
    var come = false
    var on = false
}

@MainActor
private var shownTale: (controller: TaleController, curtain: Curtain)?

@MainActor
func tell(_ model: AppModel, _ story: YearStory?) {
    if let story {
        if shownTale != nil { return }
        guard let top = topController() else { return }
        let curtain = Curtain()
        let controller = TaleController(rootView: AnyView(EmptyView()))
        controller.rootView = AnyView(TaleFrame(model: model, story: story, curtain: curtain) { [weak controller] in controller?.bright = $0 })
        controller.modalPresentationStyle = .overFullScreen
        controller.modalPresentationCapturesStatusBarAppearance = true
        controller.view.backgroundColor = .clear
        controller.view.accessibilityViewIsModal = true
        controller.onEscape = { model.telling = nil }
        shownTale = (controller, curtain)
        top.present(controller, animated: false)
    } else if let (controller, curtain) = shownTale {
        shownTale = nil
        // It stays while it goes away.
        curtain.on = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.18) { controller.dismiss(animated: false) }
    }
}

private struct TaleFrame: View {
    let model: AppModel
    let story: YearStory
    let curtain: Curtain
    let onBright: (Bool) -> Void
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let s = model.settings.value
        let dark = s.theme == .System ? scheme == .dark : s.theme == .Dark
        BeyondTheme(Palettes.of(s.palette), dark: dark) {
            GeometryReader { box in
                YearTale(model: model, story: story) { model.telling = nil }
                    .offset(y: curtain.come ? 0 : box.size.height / 6)
                    .animation(.timingCurve(0.16, 1, 0.3, 1, duration: 0.42), value: curtain.come)
                    .opacity(curtain.on ? 1 : 0)
                    .animation(curtain.on ? .timingCurve(0.4, 0, 0.2, 1, duration: 0.26) : .timingCurve(0.4, 0, 0.2, 1, duration: 0.18), value: curtain.on)
            }
            .ignoresSafeArea()
        }
        .onPreferenceChange(TaleBright.self) { onBright($0) }
        .onAppear {
            curtain.come = true
            curtain.on = true
        }
    }
}

private let WIDE: CGFloat = 1080
private let HIGH: CGFloat = 1920

/// The least height a page can be read at, in units.
private let LOW: CGFloat = 1620

/// How long a page takes to rise over the one before, in milliseconds; and how much of the way what is on it is spared.
private let TURN: CGFloat = 560
private let LAG: CGFloat = 0.3

/// In how many steps the mark of a page fills as it is told.
private let STEPS: CGFloat = 120

private let SPRING: CGFloat = 20
private let FLING: CGFloat = 400
private let SLOP: CGFloat = 8
private let LONG: CFTimeInterval = 0.4
