import Foundation
import Observation

/// A value of the engine as the screen reads it: what reads it is drawn again when it changes.
@MainActor
@Observable
final class Watched<T> {
    private(set) var value: T
    @ObservationIgnored private var watch: Watch?

    init(_ flow: StateFlow<T>) {
        value = flow.value
        watch = flow.watch { [weak self] next in
            if Thread.isMainThread {
                MainActor.assumeIsolated { self?.value = next }
            } else {
                DispatchQueue.main.async { self?.value = next }
            }
        }
    }
}

/// Does `act` with what `read` reads, now and each time something it read changes. With `same`, only for another value.
@MainActor
final class Follow<T> {
    private let read: () -> T
    private let act: (T) -> Void
    private let same: ((T, T) -> Bool)?
    private var last: T?
    private var stopped = false

    init(_ read: @escaping () -> T, same: ((T, T) -> Bool)? = nil, _ act: @escaping (T) -> Void) {
        self.read = read
        self.act = act
        self.same = same
        turn()
    }

    convenience init(_ read: @escaping () -> T, _ act: @escaping (T) -> Void) where T: Equatable { self.init(read, same: ==, act) }

    private func turn() {
        if stopped { return }
        let value = withObservationTracking(read) { [weak self] in
            // Told before the change is made: read again after it.
            DispatchQueue.main.async { self?.turn() }
        }
        if let last, let same, same(last, value) { return }
        last = value
        act(value)
    }

    func cancel() { stopped = true }
}
