import CoreLocation
import Foundation

/// What the positions are for, from the least to the most demanding.
enum Need {
    /// The history alone.
    case History

    /// Someone reads it now and then: a page that nobody has open.
    case Sight

    /// Someone follows it as it goes.
    case Watched
}

/// What the recorder is doing.
struct Recording: Hashable, Copying {
    var on: Bool
    var moving: Bool
    var last: Mark?

    init(_ on: Bool, moving: Bool = false, last: Mark? = nil) {
        self.on = on
        self.moving = moving
        self.last = last
    }
}

/// Follows the phone with the app closed, for the history and for whoever else needs the position. On the way it listens
/// closely; at rest it asks for a rough position now and then, and leaving the spot, which costs next to nothing, says
/// when one sets off again.
final class Recorder: NSObject, CLLocationManagerDelegate {
    private enum Pace {
        case Rest

        /// Something moved: is one leaving?
        case Check
        case Way
    }

    private let history: History

    /// How closely the history is kept; nil when it is not.
    private let detail: () -> Detail?
    private let need: () -> Need
    private let heard: (CLLocation) -> Void
    private let manager = CLLocationManager()
    private let _state = MutableStateFlow(Recording(false))
    var state: StateFlow<Recording> { _state }

    private var pace = Pace.Check
    private var paceSince = 0

    /// Where one is at rest.
    private var anchor: LatLon?
    private var kept: Mark?
    private var waiting = [Mark]()
    private var recent = [Mark]()
    private let queue: AsyncStream<[Mark]>.Continuation

    private var updating = false
    private var every = 0
    private var asleep = false
    private var lastHeard = 0
    private var glancing: Int?
    private var sharpest: CLLocation?
    private var wake: DispatchWorkItem?
    private var giveUp: DispatchWorkItem?

    init(_ history: History, _ detail: @escaping () -> Detail?, _ need: @escaping () -> Need, _ heard: @escaping (CLLocation) -> Void) {
        self.history = history
        self.detail = detail
        self.need = need
        self.heard = heard
        let (marks, queue) = AsyncStream.makeStream(of: [Mark].self)
        self.queue = queue
        super.init()
        manager.delegate = self
        manager.pausesLocationUpdatesAutomatically = false
        Task {
            for await m in marks {
                do {
                    try await history.add(m)
                } catch {
                    Log.w("Recorder", "\(error)")
                }
            }
        }
    }

    func start() {
        if _state.value.on { return }
        _state.value = Recording(true)
        anchor = nil
        kept = nil
        turn(.Check)
    }

    func stop() {
        if !_state.value.on { return }
        quiet()
        manager.stopUpdatingLocation()
        manager.stopMonitoringSignificantLocationChanges()
        manager.allowsBackgroundLocationUpdates = false
        updating = false
        waiting.removeAll()
        recent.removeAll()
        _state.value = Recording(false)
    }

    /// The detail wanted has changed, or who needs the position.
    func refresh() {
        if _state.value.on { turn(pace) }
    }

    private func turn(_ next: Pace) {
        pace = next
        // By the clock of the positions.
        paceSince = waiting.last?.time ?? recent.last?.time ?? kept?.time ?? currentTimeMillis()
        if next != .Way { recent.removeAll() }
        if next != .Check { waiting.removeAll() }
        quiet()
        let need = need()
        let kept = detail() ?? .Normal
        let (every, sharp): (Int, Bool) = switch next {
        case .Rest:
            switch need {
            case .History: (10 * 60_000, false)
            // A minute: the phone wakes for it, and tells those it shares with that it is still there.
            case .Sight: (60_000, false)
            case .Watched: (10_000, true)
            }
        case .Check: (5_000, true)
        case .Way: need == .History ? (kept.everyMs, true) : (min(kept.everyMs, need == .Watched ? 2_000 : 3_000), true)
        }
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse: break
        default:
            // The permission was taken back: nothing more is recorded.
            return stop()
        }
        listen(every, sharp)
        if next == .Rest { arm() }
        _state.value = _state.value.copy { $0.moving = next == .Way }
    }

    private func listen(_ every: Int, _ sharp: Bool) {
        self.every = every
        asleep = !sharp
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = false
        if sharp {
            manager.desiredAccuracy = kCLLocationAccuracyBest
            manager.distanceFilter = kCLDistanceFilterNone
        } else {
            sleep()
            wakeIn(every)
        }
        if !updating {
            manager.startUpdatingLocation()
            manager.startMonitoringSignificantLocationChanges()
            updating = true
        }
    }

    private func sleep() {
        manager.desiredAccuracy = kCLLocationAccuracyThreeKilometers
        manager.distanceFilter = CLLocationDistanceMax
    }

    private func wakeIn(_ ms: Int) {
        let item = DispatchWorkItem { [weak self] in self?.glance() }
        wake = item
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(ms), execute: item)
    }

    private func glance() {
        guard _state.value.on, asleep else { return }
        glancing = currentTimeMillis()
        sharpest = nil
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.distanceFilter = kCLDistanceFilterNone
        let item = DispatchWorkItem { [weak self] in self?.endGlance() }
        giveUp = item
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(25), execute: item)
    }

    private func endGlance() {
        guard glancing != nil else { return }
        let found = sharpest
        glancing = nil
        sharpest = nil
        giveUp?.cancel()
        giveUp = nil
        sleep()
        wakeIn(every)
        if let found { take(found) }
    }

    private func quiet() {
        wake?.cancel()
        wake = nil
        giveUp?.cancel()
        giveUp = nil
        glancing = nil
        sharpest = nil
        disarm()
    }

    private static let SPOT = "org.beyondmaps.rest"

    private func arm() {
        guard let anchor, manager.authorizationStatus == .authorizedAlways, CLLocationManager.isMonitoringAvailable(for: CLCircularRegion.self) else { return }
        manager.startMonitoring(for: CLCircularRegion(center: CLLocationCoordinate2D(latitude: anchor.lat, longitude: anchor.lon), radius: 100, identifier: Recorder.SPOT))
    }

    private func disarm() {
        for region in manager.monitoredRegions where region.identifier == Recorder.SPOT { manager.stopMonitoring(for: region) }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        for l in locations {
            if !_state.value.on { return }
            let time = Instant.of(l.timestamp).toEpochMilli()
            if let since = glancing {
                if time < since { continue }
                if let s = sharpest, l.horizontalAccuracy < 0 || s.horizontalAccuracy >= 0 && s.horizontalAccuracy <= l.horizontalAccuracy { continue }
                sharpest = l
                if l.horizontalAccuracy >= 0 && l.horizontalAccuracy <= 100 { endGlance() }
                continue
            }
            if !asleep && time - lastHeard < every { continue }
            take(l)
        }
    }

    func locationManager(_ manager: CLLocationManager, didExitRegion region: CLRegion) {
        if region.identifier == Recorder.SPOT && _state.value.on && pace == .Rest { turn(.Check) }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) { refresh() }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    private func take(_ location: CLLocation) {
        lastHeard = Instant.of(location.timestamp).toEpochMilli()
        heard(location)
        accept(location)
    }

    private func accept(_ l: CLLocation) {
        // A made-up position (of an app that plays with them) is no history.
        if l.sourceInformation?.isSimulatedBySoftware == true && !BuildConfig.DEBUG { return }
        guard let at = LatLon.of(l.coordinate.latitude, l.coordinate.longitude) else { return }
        accept(
            Mark(
                Instant.of(l.timestamp).toEpochMilli(), at, accuracyM: l.horizontalAccuracy >= 0 ? l.horizontalAccuracy : nil,
                altitudeM: l.verticalAccuracy > 0 ? l.altitude : nil, speed: l.speed >= 0 ? l.speed : nil
            )
        )
    }

    func accept(_ m: Mark) {
        if !_state.value.on || m.time <= (kept?.time ?? 0) { return }
        let vague = m.accuracyM ?? 50
        let here = anchor
        switch pace {
        case .Rest:
            if here == nil || Geodesy.quick(here!, m.at) > max(100.0, vague + 50) {
                turn(.Check)
                waiting.append(m)
            } else if m.time - (kept?.time ?? 0) >= 9 * 60_000 { keep(m) }
        case .Check:
            waiting.append(m)
            let since = m.time - paceSince
            if here == nil {
                if vague <= 35 || since > 30_000 {
                    // The first position: what comes next tells whether one is moving.
                    anchor = m.at
                    keep(m)
                    waiting.removeAll()
                    if (m.speed ?? 0) > 1.5 { turn(.Way) }
                }
            } else if vague <= 80 && Geodesy.quick(here!, m.at) > max(60.0, vague + 25) {
                let way = waiting
                turn(.Way)
                way.forEach(keep)
                recent.append(contentsOf: way)
            } else if since > Recorder.CHECK_MS {
                if m.time - (kept?.time ?? 0) >= 9 * 60_000 { keep(m) }
                turn(.Rest)
            }
        case .Way:
            let last = kept
            // Followed more closely than the history asks for, it keeps no more.
            let every = need() != .History ? detail().map { $0.everyMs * 3 / 4 } ?? 0 : 0
            if last == nil || Geodesy.quick(last!.at, m.at) > 4 && m.time - last!.time >= every || m.time - last!.time > 45_000 { keep(m) }
            recent.append(m)
            while m.time - recent[0].time > Recorder.REST_MS + 60_000 { recent.removeFirst() }
            let clear = recent.filter { ($0.accuracyM ?? 50) <= 60 }
            let sharp = clear.isEmpty ? recent : clear
            let middle = LatLon(sharp.sumOf { $0.at.lat } / Double(sharp.count), sharp.sumOf { $0.at.lon } / Double(sharp.count))
            if m.time - recent[0].time >= Recorder.REST_MS && sharp.allSatisfy({ Geodesy.quick($0.at, middle) < 55 }) {
                anchor = middle
                turn(.Rest)
            }
        }
    }

    private func keep(_ m: Mark) {
        if m.time <= (kept?.time ?? 0) { return }
        kept = m
        if detail() != nil { queue.yield([m]) }
        _state.value = _state.value.copy { $0.last = m }
    }

    private static let CHECK_MS = 150_000
    private static let REST_MS = 270_000
}
