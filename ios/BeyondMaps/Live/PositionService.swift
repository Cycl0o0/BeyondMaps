import Foundation
import UIKit

/// Keeps the position known with the app closed: for the history, for those it is shared with. One service for all, and
/// it stops with the last that needs it.
@MainActor
final class PositionService {
    private static var running: PositionService?
    private let graph: Graph
    private var loops: [Watch] = []
    private var erasing: Task<Void, Never>?
    private var sharing: Task<Void, Never>?
    private var wanted: Pair<Need, Detail>?
    private var followed = true

    private init(_ graph: Graph) { self.graph = graph }

    private func leave() {
        loops.removeAll()
        erasing?.cancel()
        erasing = nil
        sharing?.cancel()
        sharing = nil
        graph.recorder.stop()
        if PositionService.running === self { PositionService.running = nil }
    }

    private func begin() {
        if !loops.isEmpty { return }
        graph.recorder.start()
        sharing = Task { [graph] in await graph.shares.follow(graph.presence.here, { graph.settings.state.value }, { graph.conductor.state.value }) }
        // Followed as closely as the most demanding needs it, and no more.
        wanted = Pair(graph.need(), graph.settings.state.value.historyDetail)
        loops.append(graph.settings.state.watch { _ in DispatchQueue.main.async { [weak self] in self?.weigh() } })
        loops.append(graph.shares.items.watch { _ in DispatchQueue.main.async { [weak self] in self?.weigh() } })
        loops.append(graph.shares.pulses.watch { _ in DispatchQueue.main.async { [weak self] in self?.weigh() } })
        erasing = Task { [graph] in
            let months = graph.settings.state.value.historyKeep
            if months > 0, let before = Calendar.current.date(byAdding: .month, value: -months, to: Date()) { try? await graph.history.erase(0, Instant.of(before).toEpochMilli()) }
        }
        // Until nothing needs it any more.
        loops.append(graph.settings.state.watch { _ in DispatchQueue.main.async { [weak self] in self?.still() } })
        loops.append(graph.shares.items.watch { _ in DispatchQueue.main.async { [weak self] in self?.still() } })
    }

    private func weigh() {
        let now = Pair(graph.need(), graph.settings.state.value.historyDetail)
        if now == wanted { return }
        wanted = now
        graph.recorder.refresh()
    }

    private func still() {
        let now = graph.followed
        if now == followed { return }
        followed = now
        if !now { leave() }
    }

    /// Starts it, or stops it, as the settings, the shares and the permissions say.
    static func follow(_ graph: Graph) {
        if !graph.followed || graph.location.granted() == .None {
            running?.leave()
            return
        }
        if let running, running.graph !== graph { running.leave() }
        let service = running ?? PositionService(graph)
        running = service
        service.begin()
    }
}

/// After the phone restarts, or the app is updated, what followed the position goes on.
final class Restart: NSObject, UIApplicationDelegate {
    @MainActor static var graph: Graph?

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        if launchOptions?[.location] == nil { return true }
        let graph = Graph(typed: BuildConfig.RELAY.isEmpty ? OwnKeys().all() : [:])
        Restart.graph = graph
        // Without the permission for all the time it can only start with the app in front.
        if graph.followed && graph.location.always { PositionService.follow(graph) }
        return true
    }
}
