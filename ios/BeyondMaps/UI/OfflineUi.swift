import SwiftUI

// The map without a network: what the person keeps of it, and how.

extension AppModel {
    func openOffline() {
        let p = OfflinePanel()
        push(p)
        look(p)
    }

    /// The map came to rest: what it shows is weighed, as it would be kept.
    func look(_ p: OfflinePanel) {
        guard let seen = map.visible() else { return }
        let area = graph.offline.whole(seen)
        p.seen = seen
        let fits = area.map(graph.offline.fits) ?? .TooLarge
        if area != nil && area == p.area && fits == p.fits { return }
        p.job?.cancel()
        p.bytes = nil
        p.fits = fits
        p.area = area ?? seen
        if fits != .Yes { return }
        p.job = Task { [graph] in
            // Moving on asks nothing for each place passed over.
            try? await Task.sleep(for: .milliseconds(600))
            if Task.isCancelled { return }
            guard let area else { return }
            let bytes = await graph.offline.weigh(area)
            if !Task.isCancelled { p.bytes = bytes }
        }
    }

    func keepArea(_ p: OfflinePanel) {
        guard let area = p.area, p.fits == .Yes else { return }
        graph.offline.keep(string(.offline_unnamed), area)
    }
}

/// `24 × 18 km`
@MainActor
private func sides(_ model: AppModel, _ b: Bounds) -> String {
    let f = model.graph.format
    let across = f.distance(Geodesy.quick(LatLon(b.center.lat, b.west), LatLon(b.center.lat, b.east)))
    let down = f.distance(Geodesy.quick(LatLon(b.south, b.center.lon), LatLon(b.north, b.center.lon)))
    return across.unit == down.unit ? "\(across.value) × \(down)" : "\(across) × \(down)"
}

private func weight(_ bytes: Int) -> String { ByteCountFormatter.string(fromByteCount: Int64(bytes), countStyle: .file) }

struct OfflineBody: View {
    let model: AppModel
    let p: OfflinePanel
    let s: Settings
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let offline = model.graph.offline!
        let areas = model.areas.value
        let coming = model.coming.value
        LazyColumn(padding) {
            VStack(alignment: .leading, spacing: 0) {
                // Read so that the button follows what is kept.
                let held = !areas.isEmpty && p.seen.flatMap(offline.holding) != nil
                let ready = p.fits == .Yes && p.area != nil && !held
                WordButton(string(held ? .offline_held : .offline_keep), icon: held ? Icons.Check : Icons.Import, ground: ready ? t.action : t.fill, ink: ready ? t.onAction : t.soft, wide: true, enabled: ready) { model.keepArea(p) }
                let size = p.area.map { sides(model, $0) }
                let said: String = if size == nil || held { size ?? "" } else if p.fits == .TooLarge { string(.offline_too_big, size!) } else if p.fits == .NoRoom { string(.offline_full) } else if let bytes = p.bytes { string(.offline_size, size!, weight(bytes)) } else { size! }
                Text(said).style(Type.figures).foregroundStyle(p.fits == .Yes || held ? t.soft : t.late).padding(.top, 8)
            }
            .padding(.horizontal, 18)
            .padding(.bottom, 6)
            Heading(string(.offline_areas)).padding(.top, 10)
            if areas.isEmpty { Text(string(.offline_none)).style(Type.body).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 4).frame(maxWidth: .infinity, alignment: .leading) }
            ForEach(areas, id: \.id) { a in AreaRow(model: model, a: a, share: coming[a.id]) }
            Toggle(string(.offline_trips), string(.offline_trips_about), s.keepTrips) { on in model.graph.settings.change { $0.copy { $0.keepTrips = on } } }.padding(.top, 10)
            Text([string(.offline_what), model.graph.styles.shown(s.base) != .Mapbox ? string(.offline_mapbox) : nil].compactMap { $0 }.joined(separator: "\n\n"))
                .style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12).frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// An area: its size and its age, or how far it is. Touched, it shows on the map, and goes on when it stopped halfway.
private struct AreaRow: View {
    let model: AppModel
    let a: KeptArea
    let share: Double?
    @Environment(\.tints) private var t

    var body: some View {
        let done = share == nil && a.bytes > 0
        ListRow(a.name, action: {
            model.map.fit([LatLon(a.bounds.south, a.bounds.west), LatLon(a.bounds.north, a.bounds.east)])
            if a.bytes == 0 { model.graph.offline.load(a) }
        }, under: {
            if let share {
                GeometryReader { box in
                    ZStack(alignment: .leading) {
                        Capsule().fill(t.line)
                        Capsule().fill(t.mark).frame(width: box.size.width * min(max(share, 0.03), 1))
                    }
                }
                .frame(height: 6)
                .padding(.top, 7)
                .padding(.bottom, 5)
            } else if a.bytes == 0 {
                Under(string(.offline_part), color: t.late)
            } else {
                let day = Date(timeIntervalSince1970: Double(a.at) / 1_000).formatted(Date.FormatStyle(date: .abbreviated, time: .omitted).locale(model.graph.locale))
                Under([sides(model, a.bounds), weight(a.bytes), day].joined(separator: " · "))
            }
        }, lead: { IconDisc(Icons.Area, ground: done ? t.action : t.fill, ink: done ? t.onAction : t.tint) }, trailing: {
            DiscButton(Icons.Trash, string(.delete), ground: .clear, ink: t.soft) { model.graph.offline.drop(a) }
        })
    }
}
