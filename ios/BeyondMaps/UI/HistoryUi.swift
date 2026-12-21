import SwiftUI
import UniformTypeIdentifiers

// ----- How the history is kept -----

struct HistoryBody: View {
    let model: AppModel
    let p: HistoryPanel
    let s: Settings
    let always: Bool
    let padding: EdgeInsets
    let onEnable: () -> Void
    @State private var sure = false
    @State private var opening = false
    @State private var moving = false
    @State private var file: URL?
    @Environment(\.tints) private var t

    var body: some View {
        let recording = model.recording.value
        let locale = model.graph.locale
        LazyColumn(padding) {
            TimelineView(.periodic(from: .now, by: 10)) { _ in
                let now = Instant.now()
                let last = recording.last.map { Format.duration(Double(max(now.toEpochMilli() - $0.time, 0)) / 1000.0) }
                let state: String = if !s.history {
                    string(.history_about)
                } else if !recording.on {
                    string(.history_not_running)
                } else if let last {
                    string(.last_mark, string(recording.moving ? .recording_way : .recording_rest), last)
                } else {
                    string(.waiting_position)
                }
                Toggle(string(.history_record), state, s.history) { on in if on { onEnable() } else { model.setHistory(false) } }
            }
            if s.history && !always { Notice(string(.history_always), icon: Icons.Warning, action: string(.allow), onAction: onEnable).padding(.top, 4) }
            Pick(string(.history_detail), [(Detail.Light, string(.detail_light)), (.Normal, string(.detail_normal)), (.Fine, string(.detail_fine))], s.historyDetail, about: string(.history_detail_about)) { d in
                model.graph.settings.change { $0.copy { $0.historyDetail = d } }
                model.graph.recorder.refresh()
            }
            Pick(string(.history_keep), [(0, string(.keep_all)), (36, string(.keep_years, 3)), (12, string(.keep_year)), (3, string(.keep_months, 3))], s.historyKeep, about: string(.history_keep_about)) { m in
                model.graph.settings.change { $0.copy { $0.historyKeep = m } }
            }
            Toggle(string(.history_names), string(.history_names_about), s.historyNames) { on in model.graph.settings.change { $0.copy { $0.historyNames = on } } }
            Heading(string(.files)).padding(.top, 14)
            if let extent = p.extent {
                let since = DateTimeFormatter.ofLocalizedDate(.LONG, locale).withZone(.systemDefault()).format(Instant.ofEpochMilli(extent.first))
                Text(string(.history_holds, extent.count.formatted(.number.locale(locale)), since)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 2)
            }
            ListRow(
                string(.history_import), action: { if !p.busy { opening = true } }, under: { Under(string(.history_import_about), lines: 3) },
                lead: { IconDisc(Icons.Import, ground: t.fill, ink: t.tint) }, trailing: { if p.busy { Waiting(width: 27, height: 18) } }
            )
            if p.extent != nil {
                ListRow(
                    string(.history_export), action: { if !p.busy { model.exportHistory(p) { file = $0; moving = true } } }, under: { Under(string(.history_export_about), lines: 2) },
                    lead: { IconDisc(Icons.Export, ground: t.fill, ink: t.tint) }
                )
                WordButton(string(.history_erase), icon: Icons.Trash, ink: t.closed) { sure = true }.padding(.horizontal, 18).padding(.vertical, 14)
            }
            Text(string(.history_offer_private)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12)
        }
        .fileImporter(isPresented: $opening, allowedContentTypes: [.item]) { result in if case .success(let url) = result { model.importHistory(p, url) } }
        .fileMover(isPresented: $moving, file: file, onCompletion: { result in if let file { model.placed(file, result) } }, onCancellation: { if let file { model.placed(file, nil) } })
        .sure(string(.history_erase_sure), $sure) { model.eraseHistory(p) }
    }
}
