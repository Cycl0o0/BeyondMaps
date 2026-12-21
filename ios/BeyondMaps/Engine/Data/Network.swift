import Foundation
import Network

/// Whether the phone has a network.
final class Network {
    private let monitor = NWPathMonitor()
    private let _online = MutableStateFlow(true)
    private let _gone = MutableStateFlow(false)
    private var waiting: Task<Void, Never>?
    private var watching: Watch?

    /// As the system says, at once: what waits for a network goes on.
    var online: StateFlow<Bool> { _online }

    /// There has been none for a while: a bridge, or the change from one network to another, is not worth telling.
    var gone: StateFlow<Bool> { _gone }

    /// Its data is paid for by how much there is.
    var metered: Bool { monitor.currentPath.isExpensive || monitor.currentPath.isConstrained }

    init() {
        monitor.pathUpdateHandler = { [weak self] path in self?._online.value = path.status == .satisfied }
        monitor.start(queue: DispatchQueue(label: "network"))
        watching = _online.watch { [weak self] on in
            guard let self else { return }
            waiting?.cancel()
            waiting = Task { [weak self] in
                guard (try? await delay(on ? Network.BACK_MS : Network.GONE_MS)) != nil else { return }
                self?._gone.value = !on
            }
        }
    }

    deinit { monitor.cancel() }

    private static let GONE_MS = 4_000
    private static let BACK_MS = 1_500
}
