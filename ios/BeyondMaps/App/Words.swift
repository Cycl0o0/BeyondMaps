import Foundation

/// The sentences made outside the screens, in the language of the app.
final class Words {
    func inDistance(_ meters: Double, _ instruction: String) -> String {
        let d = Format(.Metric, Locale.current).distance(meters)
        let unit = d.unit == "km" ? string(.spoken_kilometers) : string(.spoken_meters)
        return string(.spoken_in_distance, "\(d.value) \(unit)", instruction.prefix(1).lowercased() + instruction.dropFirst())
    }

    func getOffSoon(_ stop: String) -> String { string(.spoken_get_off, stop) }
    var arrived: String { string(.spoken_arrived) }
    func walkTo(_ place: String) -> String { string(.walk_to, place) }
    func take(_ line: String, _ towards: String?, _ from: String) -> String { towards.map { string(.take_line_towards, line, $0, from) } ?? string(.take_line, line, from) }
    func arriveAt(_ place: String) -> String { string(.arrive_at, place) }
    var start: String { string(.start_point) }
    var destination: String { string(.destination) }

    func failure(_ f: Failure) -> String { string(Words.failureText(f)) }

    static func failureText(_ f: Failure) -> Texts {
        switch f {
        case .NoKey: .failure_no_key
        case .KeyRefused: .failure_key
        case .Forbidden: .failure_forbidden
        case .NotFound: .failure_not_found
        case .RateLimited: .failure_rate
        case .OverAllowance: .failure_allowance
        case .OverDay: .failure_day
        case .BadRequest, .BadAnswer: .failure_answer
        case .ServerError: .failure_server
        case .Timeout: .failure_timeout
        case .Offline: .failure_offline
        }
    }
}

extension Words: TransitWords {}

extension Words: GuideWords {}
