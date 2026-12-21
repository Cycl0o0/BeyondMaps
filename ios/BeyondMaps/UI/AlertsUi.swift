import SwiftUI

// What the networks say of their lines.

extension Array where Element == Told {
    /// The messages that change the ride, now.
    var here: [Told] { filter { $0.concern == .Here } }
}

/// In one line: the first message in its network's words, and how many more there are.
struct AlertLine: View {
    let told: [Told]
    var action: (() -> Void)?
    @Environment(\.tints) private var t

    init(told: [Told], action: (() -> Void)? = nil) {
        self.told = told
        self.action = action
    }

    var body: some View {
        if let first = told.first {
            let line = HStack(spacing: 7) {
                SaidIcon(Icons.WarningFill, 17, t.late, said: string(.alerts_mark))
                Text(first.alert.title).style(Type.label).foregroundStyle(t.late).lineLimit(2).truncationMode(.tail)
                if told.count > 1 { Text("+\(told.count - 1)").style(Type.label).foregroundStyle(t.late) }
                if action != nil { IconView(Icons.Forward, 13, t.late) }
            }
            if let action {
                line.padding(.horizontal, 8).frame(minHeight: 48).tap(shape: .badge, action)
            } else {
                line
            }
        }
    }
}

struct AlertsHead: View {
    let model: AppModel
    let p: AlertsPanel
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 12) {
            LineBadge(p.line, p.kind, lineColor(p.color), lineColor(p.textColor))
            Text(string(.alerts)).style(Type.title).lineLimit(1).truncationMode(.tail).frame(maxWidth: .infinity, alignment: .leading)
            DiscButton(Icons.Close, string(.close), ink: t.soft) { model.back() }
        }
        .padding(.leading, 18)
        .padding(.trailing, 8)
        .padding(.bottom, 8)
    }
}

/// Those that change the ride in full, then the others, folded to their titles.
struct AlertsBody: View {
    let model: AppModel
    let p: AlertsPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        LazyColumn(padding) {
            ForEach([(Concern.Here, nil), (.Later, Texts.alerts_later), (.Aside, .alerts_aside)], id: \.0) { concern, head in
                let some = p.told.filter { $0.concern == concern }
                if !some.isEmpty {
                    if let head { Heading(string(head)).padding(.top, some.count == p.told.count ? 0 : 12) }
                    ForEach(Array(some.enumerated()), id: \.offset) { i, told in
                        if i > 0 { Rule() }
                        Message(a: told.alert, open: concern == .Here)
                    }
                }
            }
            Text(string(.alerts_by)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 14)
        }
    }
}

private struct Message: View {
    let a: Alert
    let open: Bool
    @State private var whole: Bool?
    @Environment(\.tints) private var t

    var body: some View {
        let folds = !open && (!a.text.isEmpty || a.url != nil)
        let shown = whole ?? open
        let message = VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) {
                Text(a.title).style(open ? Type.strong : Type.row).frame(maxWidth: .infinity, alignment: .leading)
                if folds { IconView(shown ? Icons.Up : Icons.Down, 14, t.soft) }
            }
            if let period = period(a) { Text(period).style(Type.small).foregroundStyle(open ? t.late : t.soft) }
            if shown {
                if !a.text.isEmpty { Text(a.text).style(Type.body).padding(.top, 6) }
                if let url = a.url { WordButton(string(.alerts_site), icon: Icons.Open) { browse(url) }.padding(.top, 10) }
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
        if folds {
            message.contentShape(Rectangle()).tap(shape: Rectangle()) { whole = !shown }
        } else {
            message
        }
    }
}

/// When it holds: `Jusqu’au 4 juillet`, `Du 19 au 21 décembre`. Nil when the network does not say.
private func period(_ a: Alert) -> String? {
    let french = language() == "fr"
    let locale = Locale(identifier: french ? "fr_FR" : "en_GB")
    let now = Instant.now()
    guard let next = a.periods.filter({ $0.to == nil || $0.to! > now }).min(by: { ($0.from?.epochMilli ?? Int.min) < ($1.from?.epochMilli ?? Int.min) }) else { return nil }
    let from = next.from.flatMap { $0 > now ? $0 : nil }
    // Beyond a few years it has no end.
    let to = next.to.flatMap { $0 < now.plusSeconds(1_000 * 86_400) ? $0 : nil }
    let calendar = Calendar.current
    let today = calendar.startOfDay(for: Date())
    func days(_ at: Instant) -> Int { calendar.dateComponents([.day], from: today, to: calendar.startOfDay(for: at.date)).day ?? 0 }
    func hour(_ at: Instant) -> String {
        let f = DateFormatter()
        f.locale = locale
        f.dateFormat = "HH:mm"
        return f.string(from: at.date)
    }
    func day(_ at: Instant) -> String {
        let between = days(at)
        let order = french ? "d MMMM" : "MMMM d"
        let f = DateFormatter()
        f.locale = locale
        let sameYear = calendar.component(.year, from: at.date) == calendar.component(.year, from: today)
        f.dateFormat = sameYear || between < 200 ? order : french ? "\(order) yyyy" : "\(order), yyyy"
        let words = f.string(from: at.date)
        return (0...1).contains(between) ? "\(words), \(hour(at))" : words
    }
    if let from, let to { return day(from) == day(to) ? day(from) : string(.from_to, day(from), day(to)) }
    if let from { return string(.from_date, day(from)) }
    if let to, days(to) == 0 {
        let words = string(.until, hour(to))
        return words.prefix(1).uppercased() + words.dropFirst()
    }
    if let to { return string(.until_date, day(to)) }
    return nil
}
