import UIKit

// The live position: who it is handed to, and where it stays in sight. The part of AppModel that deals with it.

extension SharePanel {
    /// How long a share lasts: some time, until a place is reached, or until it is stopped.
    enum Span: Hashable {
        case For(minutes: Int)
        case Until(goal: Goal)
        case Open
    }
}

extension AppModel {
    func openShares() {
        if guidance.value != nil || panel is SharePanel { return }
        push(SharePanel())
    }

    /// The places a share can last until: where the trip goes, home and work when one is not there.
    func goals() -> [Goal] {
        let here = graph.location.fix.value?.position
        let trip = graph.conductor.state.value.flatMap { g in !g.preview && g.phase != .Arrived ? g.route.geometry.last.map { Goal(name: g.to, at: $0) } : nil }
        return [trip].compactMap { $0 } + graph.saved.items.value.filter { $0.role == .Home || $0.role == .Work }.sortedBy { Role.allCases.firstIndex(of: $0.role)! }
            .filter { p in (here.map { Geodesy.quick($0, p.position) > 250 } ?? true) && (trip.map { Geodesy.quick($0.at, p.position) > 120 } ?? true) }.map { Goal(name: $0.name, at: $0.position) }
    }

    /// Links the phone to the person's own site, at the address they typed. What went wrong is said in the panel.
    func linkSite(_ p: SharePanel, _ site: String, _ password: String) {
        if p.busy || password.isEmpty { return }
        guard let server = Accounts.address(site) else {
            p.failure = .NotFound
            return
        }
        // The site that asks the services in the app's place is open to all, and holds no one's account.
        if graph.doors?.at(server) == true {
            p.failure = .NotFound
            return
        }
        p.busy = true
        p.failure = nil
        let accounts = graph.accounts
        Task {
            if case .failure(let e)? = try? await attempt(40_000, { try await accounts.link(server, password) }) { p.failure = e.failure }
            p.busy = false
        }
    }

    /// Takes an invitation from what was copied.
    func pasteInvitation(_ p: SharePanel) { accept(p, UIPasteboard.general.string ?? "") }

    func accept(_ p: SharePanel, _ text: String) {
        guard let invitation = Invitation.parse(text) else {
            message = string(.invitation_unknown)
            return
        }
        if p.busy { return }
        p.busy = true
        p.failure = nil
        let accounts = graph.accounts
        Task {
            if case .failure(let e)? = try? await attempt(20_000, { try await accounts.accept(invitation) }) { p.failure = e.failure }
            p.busy = false
        }
    }

    func unlink() {
        let shares = graph.shares
        let accounts = graph.accounts
        Task {
            await shares.stopAll()
            accounts.leave()
        }
    }

    /// Starts a share and returns it; nil when it could not be, and the panel says why.
    func share(_ p: SharePanel, _ span: SharePanel.Span, _ label: String, _ then: @escaping (Share) -> Void) {
        if p.busy { return }
        p.busy = true
        p.failure = nil
        let shares = graph.shares
        Task {
            let until: Int? = if case .For(let minutes) = span { currentTimeMillis() + minutes * 60_000 } else { nil }
            let goal: Goal? = if case .Until(let goal) = span { goal } else { nil }
            switch try? await attempt(20_000, { try await shares.start(until, goal, label) }) {
            case .success(let s)?:
                PositionService.follow(graph)
                graph.presence.refresh()
                then(s)
            case .failure(let e)?:
                p.failure = e.failure
            case nil:
                break
            }
            p.busy = false
        }
    }

    func stopShare(_ s: Share) {
        let shares = graph.shares
        Task { await shares.stop(s.id) }
    }

    /// The message that goes with a link.
    func invite(_ s: Share) -> String {
        let text =
            if let goal = s.goal {
                string(.share_text_goal, goal.name)
            } else if let until = s.until {
                string(.share_text_until, graph.format.time(Instant.ofEpochMilli(until)))
            } else {
                string(.share_text)
            }
        return "\(text)\n\(s.link ?? "")"
    }

    /// When one arrives, and the trip to follow on the way there when the phone is linked: it ends at the destination.
    func sendTrip(_ g: Guidance) {
        guard graph.accounts.state.value != nil, let to = g.route.geometry.last else { return shareArrival(g) }
        let shares = graph.shares
        Task {
            var s = shares.running.first { $0.goal.map { Geodesy.quick($0.at, to) < 60 } == true }
            if s == nil { s = (try? await attempt(8_000, { try await shares.start(nil, Goal(name: g.to, at: to), trip: true) }))?.value }
            guard let s else { return shareArrival(g) }
            PositionService.follow(graph)
            send(string(.share_arrival_text, graph.format.time(g.arrival), g.to) + "\n" + (s.link ?? ""))
        }
    }

    /// The app is in front: the places of the phone and of the web come together.
    func comeForward() {
        let vault = graph.vault
        Task { _ = try? await vault.sync() }
        watchBrowsers()
    }

    /// The person's page on the web shows this phone, or no longer does.
    func showOnWeb(_ on: Bool) {
        graph.settings.change { $0.copy { $0.onWeb = on } }
        let vault = graph.vault
        Task {
            if case .failure(let e)? = try? await attempt(30_000, { try await vault.showPhone(on) }) {
                graph.settings.change { $0.copy { $0.onWeb = !on } }
                message = graph.words.failure(e.failure)
            }
            PositionService.follow(graph)
        }
    }
}
