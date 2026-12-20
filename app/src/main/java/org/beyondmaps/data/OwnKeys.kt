package org.beyondmaps.data

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The person's own keys, typed in the app: each takes the place of the build's. They stay on this phone, sealed with a
 * key of the Android Keystore that never leaves it, and go to no backup nor to another phone (res/xml/data_rules.xml).
 * Read once, when the app starts: its services are made with them.
 */
class OwnKeys(private val prefs: SharedPreferences) {
    /** The keys kept, by service. None when the phone's key for them is gone: they are typed again. */
    fun all(): Map<Door, String> {
        val kept = prefs.getString(SEALED, null) ?: return emptyMap()
        return try {
            val key = key(make = false) ?: return emptyMap()
            val bytes = Base64.decode(kept, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES)) }
            read(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString())
        } catch (e: Exception) {
            Log.w(TAG, "read: ${e.javaClass.simpleName}")
            emptyMap()
        }
    }

    /**
     * Keeps these keys in place of those before; false when the phone could not seal them. They are written before this
     * returns: the app starts again right after.
     */
    @SuppressLint("ApplySharedPref")
    fun keep(keys: Map<Door, String>): Boolean {
        val held = keys.filterValues { it.isNotEmpty() }
        if (held.isEmpty()) return prefs.edit().remove(SEALED).commit()
        return try {
            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key(make = true)) }
            check(cipher.iv.size == IV_BYTES)
            prefs.edit().putString(SEALED, Base64.encodeToString(cipher.iv + cipher.doFinal(write(held).encodeToByteArray()), Base64.NO_WRAP)).commit()
        } catch (e: Exception) {
            Log.w(TAG, "keep: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun key(make: Boolean): SecretKey? {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!make) return null
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    /** Why a key cannot be kept as it was typed. */
    enum class Wrong {
        /** Not what a key is made of. */
        Shape,

        /** Mapbox's secret token, or anything but its public one. */
        Secret,
    }

    companion object {
        /** The file of the app's preferences they are in. */
        const val FILE = "keys"
        private const val TAG = "Keys"
        private const val SEALED = "sealed"
        private const val STORE = "AndroidKeyStore"
        private const val ALIAS = "beyondmaps.keys"
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        /** What is sealed: the keys, by the names of their services. */
        internal fun write(keys: Map<Door, String>): String = buildJsonObject { keys.forEach { (door, key) -> put(door.id, key) } }.toString()

        internal fun read(text: String): Map<Door, String> =
            (Http.JSON.parseToJsonElement(text) as? JsonObject).orEmpty().mapNotNull { (id, key) -> Door.of(id)?.let { door -> key.str?.let { door to it } } }.toMap()

        /**
         * What is wrong with a key as it was typed; null when it may be kept. Mapbox gives two kinds of tokens: the public
         * one (pk.) is made to be in an app, where anyone can read it; a secret one (sk.) must never be.
         */
        fun wrong(door: Door, key: String): Wrong? = when {
            key.isEmpty() -> null
            key.length > 600 || !key.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_.~+/=" } -> Wrong.Shape
            door == Door.Mapbox && !key.startsWith("pk.") -> Wrong.Secret
            else -> null
        }
    }
}
