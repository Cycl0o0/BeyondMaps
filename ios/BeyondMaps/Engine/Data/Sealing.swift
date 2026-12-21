import CommonCrypto
import CryptoKit
import Foundation

/// Data no one can read without the key: what the relay stores and forwards. `iv` and `ct` are base64url.
struct Sealed: Hashable {
    var iv: String
    var ct: String
}

/// The few pieces of cryptography that the phone, the relay and the web page agree on (`web/CONTRACT.md`).
enum Sealing {
    static let KEY = 32
    private static let IV = 12
    private static let TAG_BITS = 128

    static func random(_ count: Int) -> Data {
        var generator = SystemRandomNumberGenerator()
        return Data((0..<count).map { _ in UInt8.random(in: .min ... .max, using: &generator) })
    }

    /// Base64url without padding.
    static func write(_ bytes: Data) -> String {
        bytes.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    /// Nil when the text is not base64url; padding is let through.
    static func read(_ text: String) -> Data? {
        guard text.utf8.allSatisfy({ (0x61...0x7A).contains($0) || (0x41...0x5A).contains($0) || (0x30...0x39).contains($0) || $0 == 0x2D || $0 == 0x5F || $0 == 0x3D }) else { return nil }
        var t = text
        while t.hasSuffix("=") { t.removeLast() }
        // Padding in the middle, or a last sign that holds no whole byte.
        if t.contains("=") || t.count % 4 == 1 { return nil }
        let standard = t.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return Data(base64Encoded: standard + String(repeating: "=", count: (4 - standard.count % 4) % 4))
    }

    /// What a server keeps instead of a key: enough to recognize it, not to use it.
    static func mark(_ key: String) -> String { write(Data(SHA256.hash(data: Data(key.utf8)))) }

    /// HKDF-SHA256 (RFC 5869): several keys out of one secret.
    static func derive(_ secret: Data, _ info: String, _ length: Int = Sealing.KEY, _ salt: Data = Data(count: 32)) -> Data { derive(secret, Data(info.utf8), length, salt) }

    static func derive(_ secret: Data, _ info: Data, _ length: Int, _ salt: Data) -> Data {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: secret), salt: salt, info: info, outputByteCount: length).withUnsafeBytes { Data($0) }
    }

    /// PBKDF2-HMAC-SHA256 of a password: slow on purpose, so that guessing is. Takes about a second.
    static func stretch(_ password: String, _ salt: Data, _ iterations: Int) -> Data {
        // The same letters typed on two keyboards can be different characters.
        let typed = Data(password.precomposedStringWithCompatibilityMapping.utf8)
        var out = Data(count: 32)
        let count = out.count
        let status = out.withUnsafeMutableBytes { o in
            typed.withUnsafeBytes { p in
                salt.withUnsafeBytes { s in
                    // Fewer turns than one are one.
                    CCKeyDerivationPBKDF(
                        CCPBKDFAlgorithm(kCCPBKDF2), p.baseAddress?.assumingMemoryBound(to: CChar.self), typed.count, s.baseAddress?.assumingMemoryBound(to: UInt8.self), salt.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(max(iterations, 1)), o.baseAddress!.assumingMemoryBound(to: UInt8.self), count
                    )
                }
            }
        }
        precondition(status == kCCSuccess, "PBKDF2 refused: \(status)")
        return out
    }

    /// AES-256-GCM. `about`: what the data belongs to, so that it cannot pass for something else.
    static func seal(_ key: Data, _ about: String, _ plain: Data, _ iv: Data = random(IV)) throws -> Sealed {
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: AES.GCM.Nonce(data: iv), authenticating: Data(about.utf8))
        // The tag goes after the data, where the page looks for it.
        return Sealed(iv: write(iv), ct: write(box.ciphertext + box.tag))
    }

    /// Nil with the wrong key, or when the data was changed or belongs to something else.
    static func open(_ key: Data, _ about: String, _ sealed: Sealed) -> Data? {
        guard let iv = read(sealed.iv), iv.count == IV else { return nil }
        guard let ct = read(sealed.ct), ct.count >= TAG_BITS / 8 else { return nil }
        do {
            let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: iv), ciphertext: ct.dropLast(TAG_BITS / 8), tag: ct.suffix(TAG_BITS / 8))
            return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: Data(about.utf8))
        } catch {
            return nil
        }
    }
}
