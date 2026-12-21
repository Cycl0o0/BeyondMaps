import SwiftUI

/// A line to write in. `hidden`: a password.
struct Field: View {
    let value: String
    let hint: String
    var hidden = false
    var address = false
    var done: (() -> Void)?
    let onChange: (String) -> Void
    @Environment(\.tints) private var t

    init(_ value: String, _ hint: String, hidden: Bool = false, address: Bool = false, done: (() -> Void)? = nil, onChange: @escaping (String) -> Void) {
        self.value = value
        self.hint = hint
        self.hidden = hidden
        self.address = address
        self.done = done
        self.onChange = onChange
    }

    var body: some View {
        let text = Binding(get: { value }, set: onChange)
        ZStack(alignment: .leading) {
            if value.isEmpty { Text(hint).style(Type.row.weighing(Type.body.weight)).foregroundStyle(t.soft).lineLimit(1).truncationMode(.tail) }
            Group {
                if hidden { SecureField("", text: text) } else { TextField("", text: text) }
            }
            .style(Type.row)
            .foregroundStyle(t.text)
            .tint(t.tint)
            .textInputAutocapitalization(hidden || address ? .never : .sentences)
            .autocorrectionDisabled(hidden || address)
            .keyboardType(address ? .URL : .default)
            .submitLabel(done == nil && address ? .next : .done)
            .onSubmit { done?() }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, minHeight: 52)
        .background(t.fill)
        .clipShape(RoundedRectangle(cornerRadius: Corners.button))
        .accessibilityLabel(hint)
    }
}

/// The one thing to do in a block: on the accent, as wide as it.
struct Wide: View {
    let text: String
    var busy = false
    var enabled = true
    let onClick: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        Text(busy ? string(.one_moment) : text).style(Type.strong).foregroundStyle(enabled ? t.onAction : t.soft).lineLimit(1)
            .padding(.horizontal, 18)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 54)
            .background(enabled ? t.action : t.fill)
            .clipShape(RoundedRectangle(cornerRadius: Corners.button))
            .tap(shape: RoundedRectangle(cornerRadius: Corners.button), enabled: enabled && !busy, onClick)
    }
}

struct ShareHead: View {
    let model: AppModel

    var body: some View {
        TitleHead(string(.sharing_on), model.account.value.map { string(.through, $0.host) }) { model.back() }
    }
}

struct ShareBody: View {
    let model: AppModel
    let p: SharePanel
    let s: Settings
    let padding: EdgeInsets
    @Environment(\.scenePhase) private var phase
    @Environment(\.tints) private var t

    var body: some View {
        let a = model.account.value
        let shares = model.shares.value
        let pulses = model.pulses.value
        let running = shares.filter { $0.running && !$0.own }.sortedByDescending(\.since)
        LazyColumn(padding) {
            if let a, model.outdated.value {
                Notice(string(.password_changed, a.host), icon: Icons.Key, action: string(.link_again)) { model.graph.accounts.leave() }.padding(.bottom, 8)
            }
            ForEach(running, id: \.id) { RunningShare(model: model, s: $0, pulse: pulses[$0.id]) }
            if let a {
                NewShare(model: model, p: p, another: !running.isEmpty)
                Told(model: model, s: s, a: a)
                let over = shares.filter { $0.ended != nil && !$0.own }.sortedByDescending { $0.ended ?? 0 }
                if !over.isEmpty {
                    Heading(string(.shares_over)).padding(.top, 18)
                    ForEach(over, id: \.id) { OverShare(model: model, s: $0) }
                }
                HStack(spacing: 0) {
                    Text(string(.linked_to, a.host)).style(Type.small).foregroundStyle(t.soft).frame(maxWidth: .infinity, alignment: .leading)
                    Text(string(.unlink)).style(Type.label).foregroundStyle(t.tint).padding(.horizontal, 12).padding(.vertical, 15).tap(shape: Capsule()) { model.unlink() }
                }
                .padding(.leading, 18)
                .padding(.trailing, 8)
                .padding(.top, 18)
            } else {
                LinkPhone(model: model, p: p)
            }
        }
        .onChange(of: phase, initial: true) { model.graph.shares.looked = phase != .background }
        .onDisappear { model.graph.shares.looked = false }
    }
}

/// The phone has nobody to share through yet.
private struct LinkPhone: View {
    let model: AppModel
    let p: SharePanel
    @State private var site: String
    @State private var password = ""
    @Environment(\.tints) private var t

    init(model: AppModel, p: SharePanel) {
        self.model = model
        self.p = p
        _site = State(initialValue: model.graph.accounts.site.after("://"))
    }

    var body: some View {
        let go = { model.linkSite(p, site, password) }
        VStack(alignment: .leading, spacing: 12) {
            Text(string(.share_about)).style(Type.body)
            Text(string(.site_about)).style(Type.small).foregroundStyle(t.soft)
            Field(site, string(.site_address), address: true) { site = $0 }.padding(.top, 4)
            Field(password, string(.site_password), hidden: true, done: go) { password = $0 }
            if let failure = p.failure {
                let said: Texts =
                    switch failure {
                    case .KeyRefused: .wrong_password
                    case .RateLimited: .too_many_tries
                    case .NotFound, .BadAnswer, .BadRequest: .site_unknown
                    default: Words.failureText(failure)
                    }
                Text(string(said)).style(Type.small).foregroundStyle(t.closed)
            }
            Wide(text: string(.link_phone), busy: p.busy, enabled: !site.isBlank && !password.isEmpty, onClick: go)
            Text(string(.password_stays)).style(Type.small).foregroundStyle(t.soft)
            WordButton(string(.paste_invitation), icon: Icons.Link) { model.pasteInvitation(p) }
        }
        .padding(.horizontal, 18)
    }
}

/// How long, for whom, and go: the link is handed over by whatever app the person likes.
private struct NewShare: View {
    let model: AppModel
    let p: SharePanel
    let another: Bool
    @State private var goals: [Goal]
    @State private var span: SharePanel.Span
    @State private var label = ""
    @Environment(\.tints) private var t

    init(model: AppModel, p: SharePanel, another: Bool) {
        self.model = model
        self.p = p
        self.another = another
        let goals = model.goals()
        _goals = State(initialValue: goals)
        _span = State(initialValue: goals.first.map { .Until(goal: $0) } ?? .For(minutes: 60))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Heading(string(another ? .share_again : .share_how_long))
            Flow(spacing: 8, lines: 0) {
                ForEach(goals, id: \.self) { g in Choice(string(.until_place, g.name), on: span == .Until(goal: g)) { span = .Until(goal: g) } }
                ForEach([Pair(15, "15\u{00A0}min"), Pair(60, "1\u{00A0}h"), Pair(480, "8\u{00A0}h")], id: \.first) { time in
                    Choice(time.second, on: span == .For(minutes: time.first)) { span = .For(minutes: time.first) }
                }
                Choice(string(.until_stopped), on: span == .Open) { span = .Open }
            }
            .padding(.horizontal, 18)
            VStack(alignment: .leading, spacing: 10) {
                Field(label, string(.share_whom)) { label = $0.take(40) }
                if let failure = p.failure {
                    Text(string(failure == .KeyRefused ? .link_refused : failure == .RateLimited ? .too_many_shares : Words.failureText(failure))).style(Type.small).foregroundStyle(t.closed).padding(.horizontal, 4)
                }
                Wide(text: string(.share_live), busy: p.busy) {
                    model.share(p, span, label) { s in
                        label = ""
                        send(model.invite(s))
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.top, 10)
        }
        .padding(.top, another ? 10 : 0)
    }
}

/// One that runs: for whom, who looks, how much is left, and the way to end it.
private struct RunningShare: View {
    let model: AppModel
    let s: Share
    let pulse: Pulse?
    @Environment(\.tints) private var t

    var body: some View {
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let now = Instant.now()
            let viewers = pulse?.viewers ?? 0
            let sent = pulse?.sentAt.map { age($0, now) }
            let trouble = pulse?.trouble.map { string(Words.failureText($0)) }
            let under: String =
                if let trouble {
                    string(.not_sent, trouble.prefix(1).lowercased() + trouble.dropFirst())
                } else if let sent {
                    (viewers == 0 ? string(.nobody_watching) : plural(.watching, viewers, viewers)) + " · " + sent
                } else {
                    string(.sending)
                }
            let left: String =
                if let goal = s.goal {
                    string(.until_place, goal.name) + (model.graph.location.distanceTo(goal.at).map { " · \(model.graph.format.distance($0).description)" } ?? "")
                } else if let until = s.until {
                    string(.time_left, Format.duration(Double(max(until - now.toEpochMilli(), 0)) / 1000), model.graph.format.time(Instant.ofEpochMilli(until)))
                } else {
                    string(.until_stopped)
                }
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 13) {
                    IconDisc(Icons.Live, ground: t.go, ink: t.onGo)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(s.label ?? string(.link_of, model.graph.format.time(Instant.ofEpochMilli(s.since)))).style(Type.row).lineLimit(1).truncationMode(.tail)
                        Under(under, color: pulse?.trouble != nil ? t.late : t.soft, lines: 2)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.horizontal, 16)
                // What is left of it, to scale.
                VStack(alignment: .leading, spacing: 0) {
                    if s.goal == nil, let until = s.until {
                        let gone = (Double(now.toEpochMilli() - s.since) / Double(max(until - s.since, 1))).clamped(0, 1)
                        GeometryReader { box in
                            ZStack(alignment: .leading) {
                                Capsule().fill(t.line)
                                Capsule().fill(t.mark).frame(width: box.size.width * max(1 - gone, 0.01))
                            }
                        }
                        .frame(height: 6)
                    }
                    Text(left).style(Type.figures).padding(.top, 6)
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
                WeightedRow(spacing: 8) {
                    button(string(.send_link)) { send(model.invite(s)) }
                    button(string(.copy)) { copy(model, s.link ?? "") }
                    button(string(.stop)) { model.stopShare(s) }
                }
                .padding(.horizontal, 12)
                .padding(.top, 10)
            }
            .padding(.top, 14)
            .padding(.bottom, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(t.fill, in: .group)
            .padding(.horizontal, 14)
            .padding(.vertical, 5)
        }
    }

    private func button(_ text: String, _ run: @escaping () -> Void) -> some View {
        Text(text).style(Type.label).foregroundStyle(t.tint).lineLimit(1)
            .padding(.horizontal, 6)
            .frame(maxWidth: .infinity, minHeight: 48)
            .background(t.card)
            .clipShape(.button)
            .tap(shape: .button, run)
    }
}

extension ShareBody {
    /// What those who look can learn, and where else the position is in sight.
    private struct Told: View {
        let model: AppModel
        let s: Settings
        let a: Account
        @State private var name: String

        init(model: AppModel, s: Settings, a: Account) {
            self.model = model
            self.s = s
            self.a = a
            _name = State(initialValue: s.shareName)
        }

        var body: some View {
            VStack(alignment: .leading, spacing: 0) {
                Heading(string(.share_told))
                Field(name, string(.share_name)) { n in
                    let taken = n.take(40)
                    name = taken
                    model.graph.settings.change { $0.copy { $0.shareName = taken.trimmed } }
                }
                .padding(.horizontal, 14)
                if a.own { Toggle(string(.share_picture), string(.share_picture_about), s.sharePicture) { on in model.graph.settings.change { $0.copy { $0.sharePicture = on } } }.padding(.top, 4) }
                Toggle(string(.address), string(.share_address_about), s.shareAddress) { on in model.graph.settings.change { $0.copy { $0.shareAddress = on } } }
                Toggle(string(.battery), nil, s.shareBattery) { on in model.graph.settings.change { $0.copy { $0.shareBattery = on } } }
                if a.own && !model.outdated.value { Toggle(string(.on_web), string(.on_web_about, a.host), s.onWeb) { on in model.showOnWeb(on) } }
            }
            .padding(.top, 18)
        }
    }
}

private struct OverShare: View {
    let model: AppModel
    let s: Share
    @Environment(\.tints) private var t

    var body: some View {
        let said: Texts =
            switch s.why {
            case .Arrived?: .over_arrived
            case .Expired?: .over_expired
            case .Refused?: .over_refused
            default: .over_stopped
            }
        let over = string(said, model.graph.format.time(Instant.ofEpochMilli(s.ended ?? 0)))
        ListRow(
            s.label ?? string(.link_of, model.graph.format.time(Instant.ofEpochMilli(s.since))), under: { Under(over) }, lead: { IconDisc(Icons.Live, ground: t.fill, ink: t.soft) },
            trailing: { DiscButton(Icons.Close, string(.remove), ink: t.soft, size: 28) { model.graph.shares.forget(s.id) } }
        )
    }
}

/// Said at the top of the home card while a position is handed over: it is not to be forgotten.
struct SharingRow: View {
    let model: AppModel
    @Environment(\.tints) private var t

    var body: some View {
        let running = model.shares.value.filter { $0.running && !$0.own }
        if let first = running.minBy({ $0.until ?? Int.max }) {
            let pulses = model.pulses.value
            let viewers = running.sumOf { pulses[$0.id]?.viewers ?? 0 }
            TimelineView(.periodic(from: .now, by: 10)) { _ in
                let now = currentTimeMillis()
                HStack(spacing: 12) {
                    IconDisc(Icons.Live, size: 38, ground: t.go, ink: t.onGo)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(string(.sharing_on)).style(Type.row)
                        Under([
                            viewers == 0 ? string(.nobody_watching) : plural(.watching, viewers, viewers),
                            first.goal.map { string(.until_place, $0.name) } ?? first.until.map { string(.left, Format.duration(Double(max($0 - now, 0)) / 1000)) },
                        ].compactMap { $0 }.joined(separator: " · "))
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    IconView(Icons.Forward, 16, t.soft)
                }
                .padding(.leading, 12)
                .padding(.trailing, 16)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, minHeight: 60)
                .background(t.fill)
                .clipShape(.group)
                .tap(shape: .group) { model.openShares() }
                .padding(.horizontal, 14)
            }
        }
    }
}

/// On the card of one's own position: to hand it over.
struct LiveRows: View {
    let model: AppModel
    let s: Settings
    @Environment(\.tints) private var t

    var body: some View {
        let running = model.shares.value.filter { $0.running && !$0.own }.count
        ListRow(
            string(.share_live), action: { model.openShares() }, under: { Under(running == 0 ? string(.share_live_about) : plural(.shares_running, running, running)) },
            lead: {
                if running > 0 { IconDisc(Icons.Live, ground: t.go, ink: t.onGo) } else { IconDisc(Icons.Live) }
            }, trailing: { IconView(Icons.Forward, 16, t.soft) }
        )
        .padding(.top, 10)
    }
}

/// Among the person's own things: the live position.
struct LiveSettings: View {
    let model: AppModel
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Heading(string(.live_position)).padding(.top, 14)
            ListRow(
                string(.sharing_on), action: { model.openShares() }, under: { Under(model.account.value.map { string(.linked_to, $0.host) } ?? string(.not_linked)) },
                lead: { IconDisc(Icons.Live) }, trailing: { IconView(Icons.Forward, 16, t.soft) }
            )
        }
    }
}
