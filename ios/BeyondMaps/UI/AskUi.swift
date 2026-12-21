import SwiftUI

// Topo, the assistant, in the card: what was asked, what it used of the app and what came of it, its answer, and the
// field to ask in. Its rows are the app's own rows, and open the app's own panels.

private typealias Said = AskPanel.Said

extension AskPanel.Said: Identifiable {}

struct AskHead: View {
    let model: AppModel
    let p: AskPanel
    @Environment(\.tints) private var t

    var body: some View {
        TitleHead(string(.ask_name), string(.ask_under), onClose: { model.back() }) {
            if !p.said.isEmpty { DiscButton(Icons.Edit, string(.ask_new), ink: t.tint) { model.restart(p) } }
        }
    }
}

struct AskBody: View {
    let model: AppModel
    let p: AskPanel
    let padding: EdgeInsets
    let onVoice: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let last = p.said.last
        Cut(card: model.card, bar: padding.bottom) {
            VStack(spacing: 0) {
                ScrollViewReader { list in
                    ScrollView(.vertical) {
                        LazyVStack(alignment: .leading, spacing: 0) {
                            if p.said.isEmpty { Welcome(model: model, p: p) }
                            ForEach(p.said) { s in Saying(model: model, p: p, s: s).id(s.id) }
                            if p.busy && !(last is Said.Answer) && !(last is Said.Leave) { Thinking() }
                            if !p.said.isEmpty { Text(string(.ask_by)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12) }
                        }
                        .padding(.bottom, 8)
                    }
                    .scrollIndicators(.hidden)
                    // What was just said comes to the top of what is in sight, and stays there while it is written.
                    .onChange(of: p.said.count, initial: true) {
                        if let last = p.said.last { withAnimation { list.scrollTo(last.id, anchor: .top) } }
                    }
                    .onChange(of: (last as? Said.Answer)?.text.count) {
                        if let last = p.said.last { list.scrollTo(last.id, anchor: .top) }
                    }
                }
                PromptBar(model: model, p: p, onVoice: onVoice)
            }
        }
    }
}

private struct Cut<Content: View>: View {
    let card: CardState
    let bar: CGFloat
    let content: Content

    init(card: CardState, bar: CGFloat, @ViewBuilder content: () -> Content) {
        self.card = card
        self.bar = bar
        self.content = content()
    }

    var body: some View {
        // The panel ends where the card is cut, so that the field to ask in stays at its edge: read while laid out, as the card moves.
        let hidden = card.wide ? 0 : max(card.full - card.height, 0)
        content.frame(maxHeight: .infinity).padding(.bottom, max(hidden, bar))
    }
}

/// Before anything is asked: what it can do, what leaves the phone, and a few questions to begin with.
private struct Welcome: View {
    let model: AppModel
    let p: AskPanel
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(string(.ask_hello)).style(Type.body)
            Flow(spacing: 8, lines: 8) {
                ForEach([Texts.ask_try_cafe, .ask_try_home, .ask_try_bike, .ask_try_here, .ask_try_year], id: \.self) { id in
                    let q = string(id)
                    Text(q).style(Type.label).foregroundStyle(t.tint)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                        .frame(minHeight: 40)
                        .background(t.fill, in: Capsule())
                        .tap(shape: Capsule()) { model.ask(p, q) }
                }
            }
            .padding(.top, 14)
            Text(model.graph.site.map { string(.ask_privacy_through, $0.host) } ?? string(.ask_privacy)).style(Type.small).foregroundStyle(t.soft).padding(.top, 16)
        }
        .padding(.horizontal, 18)
        .padding(.top, 4)
        .padding(.bottom, 8)
    }
}

private struct Saying: View {
    let model: AppModel
    let p: AskPanel
    let s: Said

    var body: some View {
        switch s {
        case let s as Said.Question: Question(text: s.text)
        case let s as Said.Answer: Answer(text: s.text)
        case let s as Said.Use: UseRow(model: model, u: s)
        case let s as Said.Leave: LeaveRow(model: model, l: s)
        case let s as Said.Problem:
            Notice(string(.ask_failed, string(Words.failureText(s.failure))), icon: Icons.Offline, action: string(.retry)) { model.retry(p) }.padding(.vertical, 6)
        default: EmptyView()
        }
    }
}

/// What the person asked: on the right, on Fill.
private struct Question: View {
    let text: String
    @Environment(\.tints) private var t

    var body: some View {
        Text(text).style(Type.body)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(t.fill, in: .button)
            .frame(maxWidth: .infinity, alignment: .trailing)
            .padding(.leading, 56)
            .padding(.trailing, 14)
            .padding(.top, 10)
            .padding(.bottom, 4)
    }
}

/// Topo's words, as text: bold where it says so, lists with their marks.
private struct Answer: View {
    let text: String
    @Environment(\.dynamicTypeSize) private var chosen

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(Prose.read(text).enumerated()), id: \.offset) { _, line in
                if let mark = line.mark {
                    HStack(alignment: .firstTextBaseline, spacing: 0) {
                        Text("\(mark) ").style(Type.body).frame(minWidth: 16, alignment: .leading)
                        prose(line.parts).style(Type.body)
                    }
                } else {
                    prose(line.parts).style(Type.body)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 18)
        .padding(.vertical, 6)
    }

    private func prose(_ parts: [Prose.Part]) -> Text {
        parts.reduce(Text("")) { text, part in text + (part.bold ? Text(part.text).font(Type.body.weighing(600).font(chosen)) : Text(part.text)) }
    }
}

/// While Topo writes: the shape of a line, breathing.
private struct Thinking: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Waiting(width: 220, height: 14)
            Waiting(width: 140, height: 14).padding(.top, 8)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 10)
    }
}

/// A tool of the app Topo used: its icon, what it asked, and what came of it; a touch shows the question in full.
private struct UseRow: View {
    let model: AppModel
    let u: Said.Use
    @State private var open = false
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) {
                IconView(iconOf(u.tool), 18, u.failure != nil ? t.closed : t.tint)
                // What it did is read whole; what came of it takes the room left.
                Text(u.label).style(Type.label).lineLimit(2).layoutPriority(1)
                ZStack(alignment: .leading) {
                    if !u.done {
                        Waiting(width: 48, height: 10)
                    } else if let failure = u.failure {
                        Text(string(Words.failureText(failure))).style(Type.small).foregroundStyle(t.closed).lineLimit(1)
                    } else if let told = u.told {
                        Text(told).style(Type.small).foregroundStyle(t.soft).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, minHeight: 40, alignment: .leading)
            .tap(shape: Rectangle()) { open.toggle() }
            if open && !u.asked.isEmpty { Text(u.asked).style(Type.small).foregroundStyle(t.soft).padding(.leading, 46).padding(.trailing, 18).padding(.bottom, 6) }
            if let shown = u.shown { FindingRows(model: model, s: shown) }
        }
        .padding(.top, 4)
    }
}

private func iconOf(_ tool: String) -> Icon {
    switch tool {
    case "map_context", "show_on_map": Icons.Layers
    case "where_am_i": Icons.Locate
    case "address", "what_is_here": Icons.Pin
    case "search_places", "place_details": Icons.Search
    case "directions": Icons.Directions
    case "departures": Icons.Tram
    case "shared_vehicles": Icons.Bike
    case "traffic": Icons.Traffic
    case "reach": Icons.Timer
    case "saved_places": Icons.Star
    case "history_day", "year_summary": Icons.Past
    case "weather": Icons.SunCloud
    default: Icons.Info
    }
}

/// What a tool found, as the app shows it everywhere else: a touch opens it in its own panel.
private struct FindingRows: View {
    let model: AppModel
    let s: Finding
    @Environment(\.tints) private var t

    var body: some View {
        switch s {
        case .Places(let list):
            ForEach(Array(list.take(5).enumerated()), id: \.offset) { _, f in FoundRow(model: model, found: f) { model.openFound(f) } }
        case .Routes(let list, let from, let to, let mode):
            let f = model.graph.format
            ForEach(Array(list.take(3).enumerated()), id: \.offset) { i, r in
                ListRow(Format.duration(r.durationS), action: {
                    if let at = to.position, let start = from.position {
                        model.directionsFrom(start, from.name, Place(name: to.name ?? string(.destination), position: at, kind: .Place, service: nil), mode)
                    }
                }, under: {
                    Under([f.distance(r.distanceM).description, r.summary.orNil].compactMap { $0 }.joined(separator: " · "))
                }, lead: {
                    IconDisc(Icons.of(mode), ground: i == 0 ? t.action : t.fill, ink: i == 0 ? t.onAction : t.tint)
                }, trailing: { IconView(Icons.Forward, 16, t.soft) })
            }
        case .Lines(let board):
            TimelineView(.periodic(from: .now, by: 10)) { _ in
                let now = Instant.now()
                VStack(spacing: 0) {
                    ForEach(Array(board.lines.take(4).enumerated()), id: \.offset) { _, l in
                        LineRow(model: model, l: l, now: now) { model.openStop(board.stop, board.position, board.stopId, l.kind ?? .Bus) }
                    }
                }
            }
        case .Rentals(let list):
            ForEach(Array(list.take(4).enumerated()), id: \.offset) { _, r in RentalRow(model: model, r: r) { model.openRental(r, currentTimeMillis()) } }
        case .Day(let date):
            ListRow(string(.ask_open_day), action: { model.openTimeline(date) }, lead: { IconDisc(Icons.Past, ground: t.fill, ink: t.tint) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
        case .Sky(let at, let glance):
            SkyRow(model: model, glance: glance) { model.openWeather(at) }
        case .Year(let year):
            // The row opens the year's story: out of its season there is none to open.
            if yearInSeason() { ListRow(string(.year_title, year), action: { model.openYear(year) }, lead: { IconDisc(Icons.Play, ground: t.fill, ink: t.tint) }, trailing: { IconView(Icons.Forward, 16, t.soft) }) }
        }
    }
}

/// Topo would read the history: the person decides, once for the conversation.
private struct LeaveRow: View {
    let model: AppModel
    let l: Said.Leave
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(string(.ask_leave, l.label)).style(Type.body)
            if let given = l.given {
                Text(string(given ? .ask_allowed : .ask_refused)).style(Type.small).foregroundStyle(t.soft).padding(.top, 8)
            } else {
                HStack(spacing: 8) {
                    WordButton(string(.ask_allow), ground: t.action, ink: t.onAction, wide: true) { model.answer(l, true) }
                    WordButton(string(.ask_refuse), ground: t.card, ink: t.tint, wide: true) { model.answer(l, false) }
                }
                .padding(.top, 12)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(t.fill, in: .group)
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
    }
}

/// Where to ask: a field as the search's, the voice, and the disc that sends; a square while Topo writes.
private struct PromptBar: View {
    let model: AppModel
    let p: AskPanel
    let onVoice: () -> Void
    @Environment(\.tints) private var t

    private func send() {
        hideKeyboard()
        model.ask(p, p.text)
    }

    var body: some View {
        let hint = string(.ask_hint)
        HStack(spacing: 6) {
            HStack(spacing: 6) {
                ZStack(alignment: .leading) {
                    if p.text.isEmpty { Text(hint).style(Type.row.weighing(Type.body.weight)).foregroundStyle(t.soft).lineLimit(1) }
                    // One line: the key of the keyboard sends, as the disc does.
                    TextField("", text: Binding(get: { p.text }, set: { p.text = $0 }))
                        .style(Type.row.weighing(Type.body.weight))
                        .foregroundStyle(t.text)
                        .tint(t.tint)
                        .submitLabel(.send)
                        .textInputAutocapitalization(.sentences)
                        .onSubmit(send)
                        .accessibilityLabel(hint)
                }
                .padding(.vertical, 13)
                .frame(maxWidth: .infinity, alignment: .leading)
                if p.text.isEmpty && !p.busy { DiscButton(Icons.Mic, string(.speak), ground: .clear, ink: t.soft, size: 42, action: onVoice) }
            }
            .padding(.leading, 16)
            .frame(minHeight: 50)
            .background(t.fill, in: Capsule())
            if p.busy {
                DiscButton(Icons.Stop, string(.ask_stop), ground: t.fill, ink: t.text, size: 42) { model.stop(p) }
            } else {
                DiscButton(Icons.Send, string(.ask_send), ground: p.text.isBlank ? t.fill : t.action, ink: p.text.isBlank ? t.soft : t.onAction, size: 42) {
                    if !p.text.isBlank { send() }
                }
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 10)
        .padding(.vertical, 6)
    }
}

/// Topo, where one already is: a quiet row of two or three questions about what the panel shows, after what matters most
/// in it. A touch asks Topo, which reads the panel underneath (map_context). Nothing without a key for xAI.
struct TopoAsk: View {
    let model: AppModel
    let questions: [String]
    @Environment(\.tints) private var t

    var body: some View {
        if model.graph.grok.available && !questions.isEmpty {
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    IconView(Icons.Chat, 20, t.tint).padding(.trailing, 2)
                    ForEach(Array(questions.enumerated()), id: \.offset) { _, q in
                        Text(q).style(Type.label).foregroundStyle(t.tint).lineLimit(1)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .frame(minHeight: 40)
                            .background(t.fill, in: Capsule())
                            .tap(shape: Capsule()) { model.openAsk(q) }
                    }
                }
                .padding(.horizontal, 14)
            }
            .scrollIndicators(.hidden)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 6)
            .accessibilityElement(children: .contain)
            .accessibilityLabel(string(.ask_entry))
        }
    }
}
