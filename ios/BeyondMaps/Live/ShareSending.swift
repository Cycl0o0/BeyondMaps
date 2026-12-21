import Foundation
import UIKit

extension Shares {
    /// Sends the position to those it is shared with, as often as it is worth, until cancelled.
    func follow(_ here: StateFlow<Here?>, _ settings: @escaping () -> Settings, _ guidance: @escaping () -> Guidance?) async {
        var last = [String: Here]()
        var reached = [String: Int]()
        while !Task.isCancelled {
            let now = currentTimeMillis()
            for s in running { if let until = s.until, now >= until { end(s, .Expired) } }
            if items.value.contains(where: \.ending) { await settle() }
            let h = here.value
            var next = now + 60_000
            for s in running {
                guard let h else { break }
                let near = s.goal.map { Geodesy.quick(h.fix.position, $0.at) < Shares.ARRIVED_M } == true && (h.fix.accuracyM ?? 1_000.0) <= 60
                // Driving past one's own door is not arriving.
                if near {
                    if reached[s.id] == nil { reached[s.id] = now }
                } else {
                    reached[s.id] = nil
                }
                let there = near && ((h.fix.speed ?? 0.0) < 2.5 || now - (reached[s.id] ?? now) > 25_000)
                let pulse = _pulses.value[s.id] ?? Pulse()
                let sent = last[s.id]
                let moving = h.still == nil && (sent.map { Geodesy.quick($0.fix.position, h.fix.position) > 8 || abs(($0.fix.speed ?? 0.0) - (h.fix.speed ?? 0.0)) > 1.5 } ?? true)
                let wait: Int =
                    if pulse.tries > 0 {
                        min(3_000 << min(pulse.tries, 5), 60_000)
                    } else if sent == nil || there {
                        0
                    } else if sent?.address == nil && h.address != nil {
                        // The street is known a moment after the position.
                        1_500
                    } else if looked && !s.own {
                        min(8_000, pause(watched: pulse.viewers > 0, moving: moving))
                    } else {
                        pause(watched: pulse.viewers > 0, moving: moving, own: s.own)
                    }
                let due = pulse.triedAt + wait
                if now < due {
                    next = min(next, due)
                    continue
                }
                if await send(s, h, settings(), guidance()) { last[s.id] = h }
                if there && _pulses.value[s.id]?.trouble == nil { await stopArrived(s) }
                next = min(next, currentTimeMillis() + 1_000)
            }
            // Until something is due, unless one moves, or a share comes or goes.
            let list = items
            _ = try? await withTimeoutOrNil(max(next - currentTimeMillis(), 500)) {
                await withTaskGroup(of: Void.self) { group in
                    group.addTask { for await _ in here.values.dropFirst() { return } }
                    group.addTask { for await _ in list.values.dropFirst() { return } }
                    await group.next()
                    group.cancelAll()
                }
            }
        }
    }

    private func send(_ s: Share, _ h: Here, _ settings: Settings, _ guidance: Guidance?) async -> Bool {
        guard let keys = ShareKeys.of(s.secret) else {
            end(s, .Refused)
            return false
        }
        let now = currentTimeMillis()
        let before = _pulses.value[s.id] ?? Pulse()
        let said = say(now, s, h, settings, guidance)
        guard let answer = try? await attempt(20_000, { [relay] in try await relay.send(s.server, s.id, s.token, now, keys.seal(said)) }) else { return false }
        let failure: Failure? = if case .failure(let e) = answer { e.failure } else { nil }
        if failure == .NotFound || failure == .KeyRefused {
            end(s, s.until.map { now >= $0 - 5_000 } == true ? .Expired : .Refused)
            return false
        }
        _pulses.update { all in
            var all = all
            if case .success(let heard) = answer {
                all[s.id] = Pulse(viewers: heard.viewers, sentAt: now, triedAt: now)
            } else {
                all[s.id] = before.copy {
                    $0.trouble = failure
                    $0.tries = before.tries + 1
                    $0.triedAt = now
                }
            }
            return all
        }
        return failure == nil
    }

    /// What is said of the position: no more than the person agreed to.
    private func say(_ now: Int, _ s: Share, _ h: Here, _ settings: Settings, _ g: Guidance?) -> LivePosition {
        let f = h.fix
        let a = settings.shareAddress || s.own ? h.address : nil
        let battery = settings.shareBattery || s.own ? UIDevice.current : nil
        battery?.isBatteryMonitoringEnabled = true
        let trip = g.flatMap { !$0.preview && $0.phase != .Arrived ? $0 : nil }
        let level = battery.map { ($0.batteryLevel * 100).rounded() }.flatMap { (0...100).contains($0) ? Int($0) : nil }
        let charging: Bool? =
            switch battery?.batteryState {
            case .charging?, .full?: true
            case .unplugged?: false
            default: nil
            }
        return LivePosition(
            seq: now, t: h.at, sent: now, lat: f.position.lat, lon: f.position.lon, acc: f.accuracyM, alt: f.altitudeM, spd: h.still == nil ? f.speed : nil, crs: h.still == nil ? f.course : nil,
            src: f.provider == "gps" ? "satellite" : f.provider == "network" ? "network" : "system",
            addr: a.map { [$0.address.line ?? $0.name, $0.address.town, $0.address.country].compactMap { $0 }.joined(separator: ", ") }, town: a?.address.city, country: a?.address.country,
            name: settings.shareName.isBlank ? nil : settings.shareName,
            bat: level, chg: charging,
            dest: trip?.to ?? s.goal?.name, eta: trip?.arrival.toEpochMilli(), mode: trip?.route.mode.rawValue.lowercased(), still: h.still
        )
    }
}
