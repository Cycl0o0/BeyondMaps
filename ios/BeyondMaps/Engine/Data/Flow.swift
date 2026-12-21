import Foundation

/// Stops what it was given for when it is cancelled, or let go of.
final class Watch {
    private var stop: (() -> Void)?

    init(_ stop: @escaping () -> Void) { self.stop = stop }

    func cancel() {
        stop?()
        stop = nil
    }

    deinit { cancel() }
}

private extension Equatable {
    func equals(_ other: Any) -> Bool { (other as? Self) == self }
}

private func same<T>(_ a: T, _ b: T) -> Bool { (a as? any Equatable)?.equals(b) ?? false }

/// A value that changes, and tells whoever watches it. Set to what it already is, it tells nothing.
class StateFlow<T> {
    fileprivate let lock = NSRecursiveLock()
    fileprivate var current: T
    private var watchers: [Int: (T) -> Void] = [:]
    private var last = 0

    init(_ value: T) { current = value }

    var value: T { lock.withLock { current } }

    /// Told the value as it is now, then each one it takes, until the watch is cancelled.
    func watch(_ told: @escaping (T) -> Void) -> Watch {
        let (id, now) = lock.withLock {
            last += 1
            watchers[last] = told
            return (last, current)
        }
        told(now)
        return Watch { [weak self] in self?.lock.withLock { _ = self?.watchers.removeValue(forKey: id) } }
    }

    /// The value as it is now, then each one it takes.
    var values: AsyncStream<T> {
        AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            let watch = self.watch { continuation.yield($0) }
            continuation.onTermination = { _ in watch.cancel() }
        }
    }

    fileprivate func set(_ value: T) {
        let told: [(T) -> Void] = lock.withLock {
            if same(current, value) { return [] }
            current = value
            return Array(watchers.values)
        }
        for tell in told { tell(value) }
    }
}

final class MutableStateFlow<T>: StateFlow<T> {
    override var value: T {
        get { super.value }
        set { set(newValue) }
    }

    /// Changes the value from what it is, with nothing changing it in between.
    func update(_ transform: (T) -> T) {
        lock.withLock { set(transform(current)) }
    }

    func asStateFlow() -> StateFlow<T> { self }
}

/// Waits so many milliseconds; throws when what waits is cancelled meanwhile.
func delay(_ ms: Int) async throws { try await Task.sleep(nanoseconds: UInt64(max(ms, 0)) * 1_000_000) }

/// What some work gives, or nil when it has not come in time: the work is then cancelled.
func withTimeoutOrNil<T>(_ ms: Int, _ work: @escaping () async throws -> T) async throws -> T? {
    try await withThrowingTaskGroup(of: T?.self) { group in
        group.addTask { try await work() }
        group.addTask {
            try await delay(ms)
            return nil
        }
        defer { group.cancelAll() }
        return try await group.next() ?? nil
    }
}

/// Lets one piece of work through at a time, the others waiting their turn.
final class Mutex {
    private let lock = NSLock()
    private var held = false
    private var waiting: [CheckedContinuation<Void, Never>] = []

    func withLock<T>(_ work: () async throws -> T) async rethrows -> T {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            let free = lock.withLock {
                if held {
                    waiting.append(continuation)
                    return false
                }
                held = true
                return true
            }
            if free { continuation.resume() }
        }
        defer {
            let next: CheckedContinuation<Void, Never>? = lock.withLock {
                if waiting.isEmpty {
                    held = false
                    return nil
                }
                return waiting.removeFirst()
            }
            next?.resume()
        }
        return try await work()
    }
}
