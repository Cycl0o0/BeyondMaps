import SwiftUI

/// Five stars, filled up to `rating`.
struct Stars: View {
    let rating: Double
    var size: CGFloat = 15
    @Environment(\.tints) private var t

    var body: some View {
        let full = t.dark ? t.go : t.text
        HStack(spacing: 0) { ForEach(0..<5, id: \.self) { _ in IconView(Icons.Star, size, full) } }
            // The ink runs to the exact fraction of the row.
            .overlay {
                GeometryReader { box in
                    HStack(spacing: 0) {
                        full.frame(width: box.size.width * (rating / 5).clamped(0, 1))
                        t.line
                    }
                }
                .mask { HStack(spacing: 0) { ForEach(0..<5, id: \.self) { _ in IconView(Icons.Star, size) } } }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(rating) / 5")
    }
}

/// What visitors think, whatever site they wrote on: one rating, how it is made up, then their words.
struct ReviewsBlock: View {
    let model: AppModel
    let p: PlacePanel
    @State private var all = false
    @Environment(\.tints) private var t

    var body: some View {
        let opinions = Critic.allCases.compactMap { p.opinions[$0]?.value ?? nil }
        let rating = p.rating
        let busy = p.opinions.values.contains { if case .Busy = $0 { true } else { false } }
        let locale = model.graph.locale
        if rating != nil || busy || !p.unread.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                Heading(string(.reviews)).padding(.top, 18)
                VStack(spacing: 0) {
                    if rating == nil && busy {
                        HStack(alignment: .top, spacing: 20) {
                            Waiting(width: 74, height: 62)
                            VStack(alignment: .leading, spacing: 9) { ForEach(0..<3, id: \.self) { _ in Waiting(width: 190, height: 12) } }
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    } else if let rating {
                        let stars = opinions.flatMap { $0.stars }.reduce(into: [Int: Int]()) { $0[$1.key, default: 0] += $1.value }
                        HStack(spacing: 22) {
                            VStack(alignment: .leading, spacing: 0) {
                                Text(String(format: "%.1f", locale: locale, rating.first)).style(Type.number)
                                Stars(rating: rating.first, size: 16)
                                Text(plural(.reviews_count, rating.second, rating.second.formatted(.number.locale(locale))))
                                    .style(Type.small)
                                    .foregroundStyle(t.soft)
                                    .padding(.top, 4)
                            }
                            if !stars.isEmpty { Breakdown(stars: stars, locale: locale).frame(maxWidth: .infinity) }
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        let parts = opinions.flatMap { $0.parts }
                        if !parts.isEmpty {
                            Text(parts.map { "\($0.first)\u{00A0}\(String(format: "%.1f", locale: locale, $0.second))" }.joined(separator: " · "))
                                .style(Type.small)
                                .foregroundStyle(t.soft)
                                .padding(.horizontal, 16)
                                .padding(.bottom, 12)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        Rule(start: 16, end: 0)
                        // Who says so, and the way to their pages.
                        HStack(spacing: 0) {
                            ForEach(opinions.indices, id: \.self) { i in
                                let o = opinions[i]
                                if i > 0 { t.line.frame(width: 1).padding(.vertical, 12) }
                                HStack(spacing: 0) {
                                    Text("\(o.critic.label) \(o.rating.map { String(format: "%.1f", locale: locale, $0) } ?? "")")
                                        .style(Type.label)
                                        .lineLimit(1)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    SaidIcon(Icons.Open, 15, t.soft, said: string(.open_site, o.critic.label))
                                }
                                .padding(.horizontal, 16)
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .tap(shape: Rectangle()) { if let url = o.url { browse(url) } }
                            }
                        }
                        .fixedSize(horizontal: false, vertical: true)
                    }
                    if !busy && !p.unread.isEmpty {
                        if rating != nil { Rule(start: 16, end: 0) }
                        Unread(p: p) { model.askAgain(p) }
                    }
                }
                .frame(maxWidth: .infinity)
                .background(t.fill, in: .group)
                .padding(.horizontal, 14)
                .padding(.top, 2)
                let written = p.reviews.values.flatMap { $0 }.sortedByDescending { $0.date?.toEpochDay() ?? Int.min }
                let shown = all ? written : Array(written.prefix(3))
                ForEach(shown.indices, id: \.self) { i in
                    if i > 0 { Rule() }
                    ReviewRow(model: model, r: shown[i]) { if let url = shown[i].url { browse(url) } }
                }
                if written.count > 3 {
                    Text(all ? string(.less) : string(.see_all, written.count))
                        .style(Type.label)
                        .foregroundStyle(t.tint)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .tap(shape: Rectangle()) { all.toggle() }
                }
            }
        }
    }
}

/// The sites that gave no answer, and why: without it, a fault would look like a place nobody wrote about.
private struct Unread: View {
    let p: PlacePanel
    let onRetry: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let again = p.unread.values.contains { $0 != .OverAllowance && $0 != .OverDay }
        let row = HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Critic.allCases.filter { p.unread[$0] != nil }, id: \.self) { critic in
                    let why = p.unread[critic]!
                    let words = string(Words.failureText(why))
                    let text = why == .OverAllowance ? string(.critic_spent, critic.label) : string(.critic_failed, critic.label, words.prefix(1).lowercased() + words.dropFirst())
                    Text(text).style(Type.small).foregroundStyle(t.soft)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if again { Text(string(.retry)).style(Type.label).foregroundStyle(t.tint) }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(minHeight: 48)
        if again { row.tap(shape: Rectangle(), onRetry) } else { row }
    }
}

/// How many gave each number of stars.
private struct Breakdown: View {
    let stars: [Int: Int]
    let locale: Locale
    @Environment(\.tints) private var t

    var body: some View {
        let most = max(stars.values.max() ?? 1, 1)
        VStack(spacing: 2) {
            ForEach([5, 4, 3, 2, 1], id: \.self) { n in
                let count = stars[n] ?? 0
                HStack(spacing: 8) {
                    Text("\(n)").style(Type.small).foregroundStyle(t.soft).frame(width: 10, alignment: .leading)
                    GeometryReader { box in
                        Capsule().fill(t.mark).frame(width: box.size.width * max(Double(count) / Double(most), 0.012), height: 6)
                            .frame(maxHeight: .infinity, alignment: .center)
                    }
                    .frame(height: 6)
                    Text(count.formatted(.number.locale(locale))).style(Type.small).foregroundStyle(t.soft).frame(width: 42, alignment: .trailing)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(n) / 5 : \(count)")
            }
        }
    }
}

private struct ReviewRow: View {
    let model: AppModel
    let r: Review
    let onClick: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let date = r.date.map { $0.atStartOfDay(.current).instant.date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted).locale(model.graph.locale)) }
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Text(r.author ?? r.critic.label).style(Type.label).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                Stars(rating: r.rating, size: 13)
            }
            Text([date, r.critic.label].compactMap { $0 }.joined(separator: " · ")).style(Type.small).foregroundStyle(t.soft)
            if let title = r.title { Text(title).style(Type.row).padding(.top, 5) }
            Text(r.text).style(Type.body).padding(.top, 4)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .tap(shape: Rectangle(), onClick)
    }
}
