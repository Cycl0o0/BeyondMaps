import UIKit

// A browser linked to this phone: reading its code, and taking what it sends. The part of AppModel that deals with it.

/// How often the linked browsers are asked what they sent, while the app is looked at.
private let WATCH_MS = 15_000

/// How often the site is asked whether the browser has heard the digits, while they are on the screen.
private let HEAR_MS = 2_000

extension AppModel {
    func openPairings() {
        if guidance.value != nil || panel is PairPanel { return }
        push(PairPanel())
    }

    func scanCode() { push(PairPanel(.Scan)) }

    /// The digits of a pairing the browser has not finished, again.
    func showDigits(_ with: Paired) { push(PairPanel(.Digits(id: with.id))) }

    /// What the camera read, or what was pasted. A code is asked about before anything is done with it.
    func readCode(_ p: PairPanel, _ text: String) {
        // The camera may tell the same code several times over.
        if panel !== p { return }
        guard let code = PairCode.parse(text) else {
            p.said = .pair_not_a_code
            return
        }
        let next = PairPanel(.Confirm(code: code))
        if case .Scan = p.step { replace(next) } else { push(next) }
    }

    func pasteCode(_ p: PairPanel) { readCode(p, UIPasteboard.general.string ?? "") }

    /// Back to the browsers, with what there is to say.
    private func leave(_ p: PairPanel, _ said: Texts) {
        if panel !== p { return }
        back()
        (panel as? PairPanel)?.said = said
    }

    /// The person has said yes: this phone's half goes to the site, and its digits come on the screen.
    func link(_ p: PairPanel, _ code: PairCode) {
        if p.busy { return }
        p.busy = true
        p.said = nil
        let pairings = graph.pairings
        Task {
            guard let joined = try? await attempt(20_000, { try await pairings.join(code) }) else { return }
            p.busy = false
            switch joined {
            case .success(.Done(let with)): if panel === p { replace(PairPanel(.Digits(id: with.id))) }
            case .success(.Taken): leave(p, .pair_taken)
            case .success(.Gone): leave(p, .pair_gone)
            case .failure(let e): p.said = Words.failureText(e.failure)
            }
        }
    }

    /// The digits are on the screen: the site is asked until the browser has heard them, or has given up.
    func awaitBrowser(_ p: PairPanel, _ id: String) async {
        while !Task.isCancelled {
            guard let with = graph.pairings.items.value.first(where: { $0.id == id }) else { return leave(p, .pair_refused) }
            if let browser = with.browser {
                if panel === p { back() }
                message = string(.linked_to, browser.isEmpty ? string(.pair_browser_unnamed) : browser)
                return
            }
            guard (try? await delay(HEAR_MS)) != nil else { return }
            try? await receive(id)
        }
    }

    /// The person gives up a pairing whose digits were on the screen.
    func cancelPairing(_ p: PairPanel, _ with: Paired?) {
        if panel === p { back() }
        if let with { unpair(with) }
    }

    func unpair(_ with: Paired) {
        let pairings = graph.pairings
        Task { try? await pairings.unpair(with) }
    }

    /// While the app is looked at, the linked browsers are asked now and then what they sent: nothing is pushed to a phone.
    func watchBrowsers() {
        browsers?.cancel()
        browsers = Task {
            while onScreen {
                try? await receive()
                guard (try? await delay(WATCH_MS)) != nil else { return }
            }
        }
    }

    /// Asks the linked browsers, or `only` one, what they sent, and opens it. Never over a trip: it waits at the site until
    /// the trip is over. Of several things, the last one sent is opened, and the others are found with the recent searches.
    func receive(_ only: String? = nil) async throws {
        let got = try await graph.pairings.look(only)
        guard let last = got.indices.maxBy({ got[$0].at }), guidance.value == nil else { return }
        for (i, r) in got.enumerated() where i != last {
            let to: Sending = if case .Way(_, _, let to) = r.sending { to } else { r.sending }
            if case .Place(let name, let at) = to { graph.recents.add(Recent(text: name, position: at)) }
        }
        switch got[last].sending {
        case .Place(let name, let at):
            dropPin(at, name)
        case .Way(let mode, let from, let to):
            var start = RouteStop(name: nil, position: nil)
            if case .Place(let name, let at)? = from { start = RouteStop(name: name, position: at) }
            if case .Place(let name, let at) = to {
                let p = DirectionsPanel([start, RouteStop(name: name, position: at)], mode)
                push(p)
                compute(p)
            }
        }
        try await graph.pairings.took(got)
        message = string(.pair_received, got[last].from.browser.flatMap { $0.isEmpty ? nil : $0 } ?? string(.pair_browser_unnamed))
    }
}
