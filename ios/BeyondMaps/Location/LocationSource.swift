import CoreLocation
import Foundation
import UIKit

enum Permission { case None, Approximate, Precise }

/// Where the phone is, from Core Location, and which way it points. Listens only while someone needs it: the app on
/// screen, or a trip being guided.
final class LocationSource: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private let _fix = MutableStateFlow<Fix?>(nil)
    private let _heading = MutableStateFlow<Double?>(nil)
    private let _permission = MutableStateFlow(Permission.None)
    private var users = Set<String>()
    private var listening = false
    private var on = true

    /// The last position received, kept while nothing listens.
    var fix: StateFlow<Fix?> { _fix }

    /// Degrees from north that the top of the screen points to.
    var heading: StateFlow<Double?> { _heading }

    /// How many degrees east of true north the compass points, and where the phone was when the system said so: it knows
    /// it only where the phone is.
    private(set) var declination: Pair<LatLon, Double>?
    var permission: StateFlow<Permission> { _permission }
    var enabled: Bool { on }

    /// What is granted now, which may have changed while nothing listened.
    func granted() -> Permission { readPermission() }

    /// The position may be read with the app closed.
    var always: Bool { manager.authorizationStatus == .authorizedAlways }

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.headingFilter = 1
        _permission.value = readPermission()
        lookIfOn()
    }

    private func readPermission() -> Permission {
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse: manager.accuracyAuthorization == .fullAccuracy ? .Precise : .Approximate
        default: .None
        }
    }

    /// Whether the phone gives positions at all: asked aside, the answer may take a while.
    private func lookIfOn() {
        DispatchQueue.global(qos: .utility).async { [weak self] in
            let on = CLLocationManager.locationServicesEnabled()
            DispatchQueue.main.async { self?.on = on }
        }
    }

    /// Asks the person, once: the system asks again only from its settings.
    func ask() { manager.requestWhenInUseAuthorization() }

    private let prefs = DevicePrefs("location")

    /// The history goes on with the app closed: the system asks for that once, then only its settings can give it.
    func askAlways() {
        if prefs.getBoolean("always", false) {
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            return
        }
        prefs.putBoolean("always", true)
        manager.requestAlwaysAuthorization()
    }

    /// Whether the system would still ask the person, or only its settings can change the answer.
    var asked: Bool { manager.authorizationStatus != .notDetermined }

    func accept(_ location: CLLocation) {
        // The system tells again what it told before, when a listener starts.
        let elapsed = Int((location.timestamp.timeIntervalSince1970 - Fix.started) * 1_000)
        if elapsed < (_fix.value?.elapsedMs ?? 0) { return }
        guard let position = LatLon.of(location.coordinate.latitude, location.coordinate.longitude) else { return }
        _fix.value = Fix(
            position: position,
            accuracyM: location.horizontalAccuracy >= 0 ? location.horizontalAccuracy : nil,
            speed: location.speed >= 0 ? location.speed : nil,
            course: location.course >= 0 && (location.speed < 0 || location.speed > 0.8) ? location.course : nil,
            altitudeM: location.verticalAccuracy > 0 ? location.altitude : nil,
            altitudeAccuracyM: location.verticalAccuracy > 0 ? location.verticalAccuracy : nil,
            provider: "core",
            elapsedMs: elapsed
        )
    }

    /// Takes the last position the system knows, when nothing has been heard yet.
    func recall() {
        if readPermission() == .None { return }
        if let last = manager.location { accept(last) }
    }

    /// Someone needs the position; `user` names who, so that one leaving does not cut the others.
    func start(_ user: String) {
        users.insert(user)
        refresh()
    }

    func stop(_ user: String) {
        users.remove(user)
        if users.isEmpty { end() }
    }

    /// During a trip, the positions keep coming with the screen off or another app in front; the system shows it.
    func keepGoing(_ on: Bool) {
        manager.allowsBackgroundLocationUpdates = on
        manager.showsBackgroundLocationIndicator = on
        manager.pausesLocationUpdatesAutomatically = !on
        manager.activityType = on ? .automotiveNavigation : .other
    }

    /// After the person answered a permission question, or came back from the system's settings.
    func refresh() {
        let permission = readPermission()
        let changed = permission != _permission.value
        _permission.value = permission
        lookIfOn()
        if permission == .None || users.isEmpty { return end() }
        if listening && !changed { return }
        end()
        manager.startUpdatingLocation()
        if _fix.value == nil, let last = manager.location { accept(last) }
        if CLLocationManager.headingAvailable() {
            manager.headingOrientation = LocationSource.orientation()
            manager.startUpdatingHeading()
        }
        listening = true
    }

    private func end() {
        if !listening { return }
        listening = false
        manager.stopUpdatingLocation()
        manager.stopUpdatingHeading()
    }

    private var smooth: Double?

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        for location in locations { accept(location) }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateHeading heading: CLHeading) {
        if heading.headingAccuracy < 0 { return }
        manager.headingOrientation = LocationSource.orientation()
        if heading.trueHeading >= 0 && heading.magneticHeading >= 0, let at = _fix.value?.position {
            declination = Pair(at, (heading.trueHeading - heading.magneticHeading + 540).truncatingRemainder(dividingBy: 360) - 180)
        }
        let raw = heading.trueHeading >= 0 ? heading.trueHeading : heading.magneticHeading
        var next = raw
        if let before = smooth {
            let turn = (raw - before + 540).truncatingRemainder(dividingBy: 360) - 180
            next = (before + 0.18 * turn + 360).truncatingRemainder(dividingBy: 360)
        }
        smooth = next
        // A tremble of the hand is not a turn.
        if let shown = _heading.value, abs((next - shown + 540).truncatingRemainder(dividingBy: 360) - 180) <= 1.5 { return }
        _heading.value = next
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) { refresh() }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    /// The way the screen is turned, which the compass counts from.
    private static func orientation() -> CLDeviceOrientation {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        return switch scene?.interfaceOrientation {
        case .landscapeLeft: .landscapeRight
        case .landscapeRight: .landscapeLeft
        case .portraitUpsideDown: .portraitUpsideDown
        default: .portrait
        }
    }

    /// Meters from the phone to a place, as the crow flies.
    func distanceTo(_ place: LatLon) -> Double? { _fix.value.map { Geodesy.quick($0.position, place) } }
}
