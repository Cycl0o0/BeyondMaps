package org.beyondmaps.live

import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Data no one can read without the key: what the relay stores and forwards. [iv] and [ct] are base64url. */
data class Sealed(val iv: String, val ct: String)

/** The few pieces of cryptography that the phone, the relay and the web page agree on (`web/CONTRACT.md`). */
object Sealing {
    const val KEY = 32
    private const val IV = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun random(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)

    /** Base64url without padding. */
    fun write(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Null when the text is not base64url; padding is let through. */
    fun read(text: String): ByteArray? = try {
        if (text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_=" }) Base64.getUrlDecoder().decode(text.trimEnd('=')) else null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** What a server keeps instead of a key: enough to recognize it, not to use it. */
    fun mark(key: String): String = write(MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()))

    private fun hmac(key: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256")) }

    /** HKDF-SHA256 (RFC 5869): several keys out of one secret. */
    fun derive(secret: ByteArray, info: String, length: Int = KEY, salt: ByteArray = ByteArray(32)): ByteArray = derive(secret, info.encodeToByteArray(), length, salt)

    internal fun derive(secret: ByteArray, info: ByteArray, length: Int, salt: ByteArray): ByteArray {
        val mac = hmac(hmac(salt).doFinal(secret))
        val out = ByteArray(length)
        var block = ByteArray(0)
        var at = 0
        var turn = 1
        while (at < length) {
            mac.update(block)
            mac.update(info)
            block = mac.doFinal(byteArrayOf(turn++.toByte()))
            val take = minOf(block.size, length - at)
            block.copyInto(out, at, 0, take)
            at += take
        }
        return out
    }

    /** PBKDF2-HMAC-SHA256 of a password: slow on purpose, so that guessing is. Takes about a second. */
    fun stretch(password: String, salt: ByteArray, iterations: Int): ByteArray {
        // The same letters typed on two keyboards can be different characters.
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(Normalizer.normalize(password, Normalizer.Form.NFKC).encodeToByteArray(), "HmacSHA256")) }
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out
    }

    /** AES-256-GCM. [about]: what the data belongs to, so that it cannot pass for something else. */
    fun seal(key: ByteArray, about: String, plain: ByteArray, iv: ByteArray = random(IV)): Sealed {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(about.encodeToByteArray())
        return Sealed(write(iv), write(cipher.doFinal(plain)))
    }

    /** Null with the wrong key, or when the data was changed or belongs to something else. */
    fun open(key: ByteArray, about: String, sealed: Sealed): ByteArray? {
        val iv = read(sealed.iv)?.takeIf { it.size == IV } ?: return null
        val ct = read(sealed.ct) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(about.encodeToByteArray())
            cipher.doFinal(ct)
        } catch (e: java.security.GeneralSecurityException) {
            null
        }
    }
}
