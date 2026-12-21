import Foundation

/// What the app remembers of small things, by name: on the device, or in memory for a test.
protocol Prefs: AnyObject {
    func value(_ key: String) -> Any?
    func set(_ key: String, _ value: Any?)
    var keys: [String] { get }
}

extension Prefs {
    func contains(_ key: String) -> Bool { value(key) != nil }

    func getString(_ key: String, _ otherwise: String?) -> String? { value(key) as? String ?? otherwise }
    func getInt(_ key: String, _ otherwise: Int) -> Int { value(key) as? Int ?? otherwise }
    func getLong(_ key: String, _ otherwise: Int) -> Int { value(key) as? Int ?? otherwise }
    func getBoolean(_ key: String, _ otherwise: Bool) -> Bool { value(key) as? Bool ?? otherwise }
    func getDouble(_ key: String, _ otherwise: Double) -> Double { value(key) as? Double ?? otherwise }
    func getStringSet(_ key: String, _ otherwise: Set<String>?) -> Set<String>? { (value(key) as? [String]).map(Set.init) ?? otherwise }

    func putString(_ key: String, _ value: String?) { set(key, value) }
    func putInt(_ key: String, _ value: Int) { set(key, value) }
    func putLong(_ key: String, _ value: Int) { set(key, value) }
    func putBoolean(_ key: String, _ value: Bool) { set(key, value) }
    func putDouble(_ key: String, _ value: Double) { set(key, value) }
    func putStringSet(_ key: String, _ value: Set<String>) { set(key, value.sorted()) }
    func remove(_ key: String) { set(key, nil) }

    func clear() {
        for key in keys { set(key, nil) }
    }
}

/// Preferences of the device, one set to a name: a file among the app's own, which go to no backup.
final class DevicePrefs: Prefs {
    private let file: URL
    private let lock = NSLock()
    private var map: [String: Any]

    init(_ name: String) {
        file = DevicePrefs.folder.appendingPathComponent("\(name).plist")
        map = (try? Data(contentsOf: file)).flatMap { try? PropertyListSerialization.propertyList(from: $0, format: nil) as? [String: Any] } ?? [:]
    }

    func value(_ key: String) -> Any? { lock.withLock { map[key] } }

    func set(_ key: String, _ value: Any?) {
        lock.withLock {
            map[key] = value
            if let data = try? PropertyListSerialization.data(fromPropertyList: map, format: .binary, options: 0) { try? data.write(to: file, options: .atomic) }
        }
    }

    var keys: [String] { lock.withLock { Array(map.keys) } }

    private static let folder: URL = {
        let folder = Files.own.appendingPathComponent("prefs", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }()
}

/// The app's own files. Places never go to a backup in the cloud, nor to another device: none of them does.
enum Files {
    static let own: URL = {
        var folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        return folder
    }()
}

/// Preferences kept in memory.
final class Memory: Prefs {
    private let lock = NSLock()
    private var map: [String: Any] = [:]

    init() {}

    func value(_ key: String) -> Any? { lock.withLock { map[key] } }

    func set(_ key: String, _ value: Any?) { lock.withLock { map[key] = value } }

    var keys: [String] { lock.withLock { Array(map.keys) } }
}
