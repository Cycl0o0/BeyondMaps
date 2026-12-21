import Foundation
import SQLite3

/// The name found for a spot, kept so that it is asked for once.
struct Known: Hashable {
    let at: LatLon
    let name: String
    let `where`: String?
    let kind: Kind

    init(_ at: LatLon, _ name: String, _ where: String?, _ kind: Kind) {
        self.at = at
        self.name = name
        self.where = `where`
        self.kind = kind
    }
}

/// The recorded positions, in a database of the app: on this phone only, and left out of backups. What the person says
/// of them (the name of a place, the way of a trip) is kept apart from what was measured.
final class History {
    struct SQLiteException: Error, CustomStringConvertible {
        let description: String

        init(_ description: String) { self.description = description }
    }

    private let file: URL
    private let queue = DispatchQueue(label: "org.beyondmaps.history")
    private var db: OpaquePointer?
    private let lock = NSLock()
    private var told = 0

    init(_ folder: URL) {
        file = folder.appendingPathComponent("history.db")
    }

    private func open() throws -> OpaquePointer {
        if let db { return db }
        var made: OpaquePointer?
        let opened = sqlite3_open_v2(file.path, &made, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil)
        guard opened == SQLITE_OK, let made else {
            let message = made.map { String(cString: sqlite3_errmsg($0)) } ?? "\(opened)"
            sqlite3_close(made)
            throw SQLiteException(message)
        }
        do {
            try History.run(made, "PRAGMA journal_mode = WAL")
            // What is erased is overwritten, not only forgotten.
            try History.run(made, "PRAGMA secure_delete = ON")
            let version = try Query(made, "PRAGMA user_version")
            if try version.next(), version.long(0) == 0 {
                try History.run(made, "BEGIN IMMEDIATE")
                do {
                    // Positions in ten-millionths of a degree (about 1 cm), the rest in tenths.
                    try History.run(made, "CREATE TABLE mark (time INTEGER PRIMARY KEY, lat INTEGER NOT NULL, lon INTEGER NOT NULL, accuracy INTEGER, altitude INTEGER, speed INTEGER)")
                    try History.run(made, "CREATE TABLE remark (id INTEGER PRIMARY KEY, start INTEGER NOT NULL, stop INTEGER NOT NULL, lat INTEGER, lon INTEGER, name TEXT, place TEXT, kind TEXT, travel TEXT, line TEXT, color INTEGER, ink INTEGER, own INTEGER NOT NULL)")
                    try History.run(made, "CREATE INDEX remark_time ON remark (start, stop)")
                    try History.run(made, "CREATE TABLE known (lat INTEGER NOT NULL, lon INTEGER NOT NULL, name TEXT NOT NULL, place TEXT, kind TEXT NOT NULL, PRIMARY KEY (lat, lon))")
                    try History.run(made, "PRAGMA user_version = 1")
                    try History.run(made, "COMMIT")
                } catch {
                    sqlite3_exec(made, "ROLLBACK", nil, nil, nil)
                    throw error
                }
            }
        } catch {
            sqlite3_close(made)
            throw error
        }
        db = made
        return made
    }

    private static func run(_ db: OpaquePointer, _ sql: String) throws {
        var error: UnsafeMutablePointer<CChar>?
        guard sqlite3_exec(db, sql, nil, nil, &error) == SQLITE_OK else {
            let message = error.map { String(cString: $0) } ?? String(cString: sqlite3_errmsg(db))
            sqlite3_free(error)
            throw SQLiteException(message)
        }
    }

    private let _changes = MutableStateFlow(0)

    /// Moves each time something is written or erased.
    var changes: StateFlow<Int> { _changes }

    /// Moves when something is said of the positions, or some are erased: what was told of them before no longer holds.
    var said: Int { lock.withLock { told } }

    private func moveSaid() { lock.withLock { told += 1 } }

    private func onQueue<T>(_ block: @escaping (OpaquePointer) throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { (going: CheckedContinuation<T, Error>) in
            queue.async { [self] in going.resume(with: Result { try block(try open()) }) }
        }
    }

    private func read<T>(_ none: T, _ block: @escaping (OpaquePointer) throws -> T) async -> T {
        do {
            return try await onQueue(block)
        } catch {
            Log.w("History", "\(error)")
            return none
        }
    }

    @discardableResult
    private func write<T>(_ block: @escaping (OpaquePointer) throws -> T) async throws -> T {
        let done = try await onQueue { db in
            try History.run(db, "BEGIN IMMEDIATE")
            do {
                let done = try block(db)
                try History.run(db, "COMMIT")
                return done
            } catch {
                sqlite3_exec(db, "ROLLBACK", nil, nil, nil)
                throw error
            }
        }
        _changes.update { $0 + 1 }
        return done
    }

    private static func e7(_ x: Double) -> Int { Int((x * 1e7 + 0.5).rounded(.down)) }

    private final class Query {
        private static let TRANSIENT = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        private let db: OpaquePointer
        private let handle: OpaquePointer

        init(_ db: OpaquePointer, _ sql: String, _ args: [Any?] = []) throws {
            self.db = db
            var made: OpaquePointer?
            guard sqlite3_prepare_v2(db, sql, -1, &made, nil) == SQLITE_OK, let made else {
                sqlite3_finalize(made)
                throw SQLiteException(String(cString: sqlite3_errmsg(db)))
            }
            handle = made
            if !args.isEmpty { try bind(args) }
        }

        deinit { sqlite3_finalize(handle) }

        func bind(_ args: [Any?]) throws {
            sqlite3_reset(handle)
            sqlite3_clear_bindings(handle)
            for (i, arg) in args.enumerated() {
                let at = Int32(i + 1)
                let bound: Int32
                switch arg {
                case let n as Int: bound = sqlite3_bind_int64(handle, at, sqlite3_int64(n))
                case let s as String: bound = sqlite3_bind_text(handle, at, s, -1, Query.TRANSIENT)
                default: bound = sqlite3_bind_null(handle, at)
                }
                guard bound == SQLITE_OK else { throw SQLiteException(String(cString: sqlite3_errmsg(db))) }
            }
        }

        func next() throws -> Bool {
            switch sqlite3_step(handle) {
            case SQLITE_ROW: return true
            case SQLITE_DONE: return false
            default: throw SQLiteException(String(cString: sqlite3_errmsg(db)))
            }
        }

        func run() throws { _ = try next() }

        func all<T>(_ each: (Query) -> T) throws -> [T] {
            var rows = [T]()
            while try next() { rows.append(each(self)) }
            return rows
        }

        func isNull(_ i: Int32) -> Bool { sqlite3_column_type(handle, i) == SQLITE_NULL }

        func long(_ i: Int32) -> Int { Int(sqlite3_column_int64(handle, i)) }

        func text(_ i: Int32) -> String { sqlite3_column_text(handle, i).map { String(cString: $0) } ?? "" }

        func point(_ lat: Int32, _ lon: Int32) -> LatLon? { isNull(lat) || isNull(lon) ? nil : LatLon(Double(long(lat)) / 1e7, Double(long(lon)) / 1e7) }

        func tenths(_ i: Int32) -> Double? { isNull(i) ? nil : Double(long(i)) / 10 }

        func textOrNull(_ i: Int32) -> String? { isNull(i) ? nil : text(i) }

        func remark() -> Remark {
            Remark(
                long(0), long(1), at: point(2, 3), name: textOrNull(4), where: textOrNull(5), kind: textOrNull(6).flatMap(Kind.init(rawValue:)),
                travel: textOrNull(7).flatMap(Travel.init(rawValue:)), line: textOrNull(8).map { LineSign($0, isNull(9) ? nil : long(9), isNull(10) ? nil : long(10)) }
            )
        }
    }

    // ----- Positions -----

    func add(_ marks: [Mark]) async throws {
        try await write { db in
            let s = try Query(db, "INSERT OR REPLACE INTO mark (time, lat, lon, accuracy, altitude, speed) VALUES (?, ?, ?, ?, ?, ?)")
            for m in marks {
                var args: [Any?] = [m.time, History.e7(m.at.lat), History.e7(m.at.lon)]
                for v in [m.accuracyM, m.altitudeM, m.speed] { args.append(v.flatMap { $0.isFinite ? ($0 * 10).roundToInt() : nil }) }
                try s.bind(args)
                try s.run()
            }
        }
    }

    func marks(_ from: Int, _ to: Int) async -> [Mark] {
        await read([]) { db in
            try Query(db, "SELECT time, lat, lon, accuracy, altitude, speed FROM mark WHERE time BETWEEN ? AND ? ORDER BY time", [from, to])
                .all { c in Mark(c.long(0), c.point(1, 2)!, accuracyM: c.tenths(3), altitudeM: c.tenths(4), speed: c.tenths(5)) }
        }
    }

    /// The first and the last position kept, and how many there are.
    func extent() async -> (first: Int, last: Int, count: Int)? {
        await read(nil) { db in
            let c = try Query(db, "SELECT MIN(time), MAX(time), COUNT(*) FROM mark")
            return try c.next() && !c.isNull(0) ? (first: c.long(0), last: c.long(1), count: c.long(2)) : nil
        }
    }

    /// Erases a stretch of time: its positions, and what was said of it.
    func erase(_ from: Int, _ to: Int) async throws {
        try await write { [self] db in
            try Query(db, "DELETE FROM mark WHERE time BETWEEN ? AND ?", [from, to]).run()
            try Query(db, "DELETE FROM remark WHERE start >= ? AND stop <= ?", [from, to]).run()
            moveSaid()
        }
    }

    func eraseAll() async throws {
        try await write { db in for t in ["mark", "remark", "known"] { try History.run(db, "DELETE FROM \(t)") } }
        moveSaid()
        try await onQueue { db in try History.run(db, "VACUUM") }
    }

    // ----- What is said of them -----

    /// [own]: said by the person in the app, which then also names the same spot on other days.
    func remark(_ remarks: [Remark], own: Bool) async throws {
        try await write { [self] db in
            moveSaid()
            for r in remarks {
                // A new word on the same time replaces the one before.
                let what = r.travel != nil ? "travel" : "name"
                // Looked for among the days around: a file may bring thousands of them.
                try Query(db, "DELETE FROM remark WHERE \(what) IS NOT NULL AND start > ? AND start < ? AND stop > ? AND own <= ?", [r.from - 8 * 86_400_000, r.to - 1, r.from + 1, own ? 1 : 0]).run()
                try Query(
                    db, "INSERT INTO remark (start, stop, lat, lon, name, place, kind, travel, line, color, ink, own) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    [r.from, r.to, r.at.map { History.e7($0.lat) }, r.at.map { History.e7($0.lon) }, r.name, r.where, r.kind?.rawValue, r.travel?.rawValue, r.line?.name, r.line?.color, r.line?.ink, own ? 1 : 0]
                ).run()
            }
        }
    }

    func remarks(_ from: Int, _ to: Int) async -> [Remark] {
        await read([]) { db in
            try Query(db, "SELECT start, stop, lat, lon, name, place, kind, travel, line, color, ink FROM remark WHERE start < ? AND stop > ? ORDER BY start", [to, from]).all { $0.remark() }
        }
    }

    /// What the person called the spot on another day.
    func called(_ at: LatLon) async -> Remark? {
        let (a, b) = (LatLon(at.lat - 0.0008, at.lon - 0.0012), LatLon(at.lat + 0.0008, at.lon + 0.0012))
        return await read([]) { db in
            try Query(
                db, "SELECT start, stop, lat, lon, name, place, kind, travel, line, color, ink FROM remark WHERE own = 1 AND name IS NOT NULL AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? ORDER BY start DESC LIMIT 40",
                [History.e7(a.lat), History.e7(b.lat), History.e7(a.lon), History.e7(b.lon)]
            ).all { $0.remark() }
        }.filter { $0.at != nil && Geodesy.quick($0.at!, at) < 60 }.minBy { Geodesy.quick($0.at!, at) }
    }

    /// A trip the person said how it was made: where it began and ended, and what they said.
    private struct Habit {
        let from: LatLon
        let to: LatLon
        let said: Remark
    }

    /// Read once, until something else is said: a year asks for them a thousand times, from several months at once.
    private var habits: Pair<Int, [Habit]>?

    private func habits(_ db: OpaquePointer) throws -> [Habit] {
        let at = said
        if let habits, habits.first == at { return habits.second }
        let found = try Query(db, "SELECT start, stop, lat, lon, name, place, kind, travel, line, color, ink FROM remark WHERE own = 1 AND travel IS NOT NULL ORDER BY start DESC LIMIT 200").all { $0.remark() }
            .compactMap { r -> Habit? in
                let c = try Query(db, "SELECT lat, lon FROM mark WHERE time BETWEEN ? AND ? ORDER BY time", [r.from, r.to])
                guard try c.next() else { return nil }
                let a = c.point(0, 1)!
                var b = a
                while try c.next() { b = c.point(0, 1)! }
                return Habit(from: a, to: b, said: r)
            }
        habits = Pair(at, found)
        return found
    }

    /// The trips like this one, between the same two ends, that the person said how they were made.
    func habit(_ from: LatLon, _ to: LatLon) async -> Remark? {
        func close(_ a: LatLon, _ b: LatLon) -> Bool { Geodesy.quick(a, b) < 250 }
        return await read(nil) { [self] db in try habits(db).first { h in close(h.from, from) && close(h.to, to) || close(h.from, to) && close(h.to, from) }?.said }
    }

    // ----- Names found -----

    func known(_ at: LatLon) async -> Known? {
        await read([]) { db in
            try Query(
                db, "SELECT lat, lon, name, place, kind FROM known WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
                [History.e7(at.lat - 0.0005), History.e7(at.lat + 0.0005), History.e7(at.lon - 0.0008), History.e7(at.lon + 0.0008)]
            ).all { c in Known(c.point(0, 1)!, c.text(2), c.textOrNull(3), Kind(rawValue: c.text(4)) ?? .Address) }
        }.filter { Geodesy.quick($0.at, at) < 35 }.minBy { Geodesy.quick($0.at, at) }
    }

    func learn(_ k: Known) async {
        do {
            try await onQueue { db in
                try Query(db, "INSERT OR REPLACE INTO known (lat, lon, name, place, kind) VALUES (?, ?, ?, ?, ?)", [History.e7(k.at.lat), History.e7(k.at.lon), k.name, k.where, k.kind.rawValue]).run()
            }
        } catch {
            Log.w("History", "\(error)")
        }
    }
}
