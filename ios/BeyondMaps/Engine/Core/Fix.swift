import Foundation

/// A position of the phone, with what it knows about it.
struct Fix: Hashable {
    let position: LatLon
    let accuracyM: Double?
    let speed: Double?

    /// Direction of travel, known only while moving.
    let course: Double?
    let altitudeM: Double?
    let altitudeAccuracyM: Double?
    let provider: String

    /// Milliseconds since the phone started, for ages.
    let elapsedMs: Int

    /// Good enough to say which street it is on.
    var precise: Bool { (accuracyM ?? 1_000) <= 60 }
}

extension Fix {
    /// When the phone started, for the ages of the positions.
    static let started = Date().timeIntervalSince1970 - ProcessInfo.processInfo.systemUptime
}

/// Milliseconds since the phone started, on the clock of the positions.
func elapsedRealtime() -> Int { Int((Date().timeIntervalSince1970 - Fix.started) * 1_000) }
