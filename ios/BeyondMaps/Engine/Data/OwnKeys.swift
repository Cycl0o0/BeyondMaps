import Foundation
import Security

/// The person's own keys, typed in the app: each takes the place of the build's. They stay on this phone, in its keychain,
/// readable once it is unlocked, and go to no backup nor to another phone. Read once, when the app starts: its services
/// are made with them.
final class OwnKeys {
    private let service: String

    init(_ service: String = OwnKeys.ALIAS) { self.service = service }

    /// The keys kept, by service. None when the keychain has none for them: they are typed again.
    func all() -> [Door: String] {
        var query = item()
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var found: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &found)
        guard status == errSecSuccess, let data = found as? Data, let text = String(data: data, encoding: .utf8) else {
            if status != errSecItemNotFound { Log.w(OwnKeys.TAG, "read: \(status)") }
            return [:]
        }
        return OwnKeys.read(text)
    }

    /// Keeps these keys in place of those before; false when the phone could not keep them. They are written before this
    /// returns: the app starts again right after.
    func keep(_ keys: [Door: String]) -> Bool {
        let held = keys.filter { !$0.value.isEmpty }
        let removed = SecItemDelete(item() as CFDictionary)
        if held.isEmpty { return removed == errSecSuccess || removed == errSecItemNotFound }
        var sealed = item()
        sealed[kSecValueData as String] = Data(OwnKeys.write(held).utf8)
        sealed[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(sealed as CFDictionary, nil)
        if status != errSecSuccess { Log.w(OwnKeys.TAG, "keep: \(status)") }
        return status == errSecSuccess
    }

    private func item() -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: OwnKeys.SEALED]
    }

    /// Why a key cannot be kept as it was typed.
    enum Wrong {
        /// Not what a key is made of.
        case Shape

        /// Mapbox's secret token, or anything but its public one.
        case Secret
    }

    private static let TAG = "Keys"
    private static let SEALED = "sealed"
    private static let ALIAS = "beyondmaps.keys"

    /// What is kept: the keys, by the names of their services.
    static func write(_ keys: [Door: String]) -> String { JSON(Door.allCases.compactMap { door in keys[door].map { (door.id, JSON($0)) } }).toString() }

    static func read(_ text: String) -> [Door: String] {
        var keys: [Door: String] = [:]
        for (id, key) in (try? JSON.parse(text))?.fields ?? JSON.Fields() {
            if let door = Door.of(id), let value = key.str { keys[door] = value }
        }
        return keys
    }

    /// What is wrong with a key as it was typed; nil when it may be kept. Mapbox gives two kinds of tokens: the public
    /// one (pk.) is made to be in an app, where anyone can read it; a secret one (sk.) must never be.
    static func wrong(_ door: Door, _ key: String) -> Wrong? {
        if key.isEmpty { return nil }
        if key.utf16.count > 600 || !key.unicodeScalars.allSatisfy({ ("a"..."z").contains($0) || ("A"..."Z").contains($0) || ("0"..."9").contains($0) || "-_.~+/=".unicodeScalars.contains($0) }) { return .Shape }
        if door == .Mapbox && !key.hasPrefix("pk.") { return .Secret }
        return nil
    }
}
