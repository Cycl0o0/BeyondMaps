package org.beyondmaps.live

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URISyntaxException

/**
 * A live position on its way to whoever holds the link. A share is born from 32 random bytes, the secret, which travel
 * only after the `#` of its link, where browsers keep them. From it come the share's public name and the key that seals
 * every position: the relay passes on what it cannot read (web/CONTRACT.md).
 */
class ShareKeys(val secret: ByteArray) {
    /** What the relay calls the share. */
    val id: String = Sealing.write(Sealing.derive(secret, "beyondmaps/v1/id", 16))
    private val key = Sealing.derive(secret, "beyondmaps/v1/key")
    private val about get() = "beyondmaps/v1/$id"

    fun seal(position: LivePosition): Sealed = Sealing.seal(key, about, JSON.encodeToString(LivePosition.serializer(), position).encodeToByteArray())
    fun open(sealed: Sealed): LivePosition? = Sealing.open(key, about, sealed)?.let { JSON.decodeFromString(LivePosition.serializer(), it.decodeToString()) }

    /** The link to hand over. */
    fun link(server: String, path: String): String = "${server.trimEnd('/')}$path#${Sealing.write(secret)}"

    companion object {
        const val SECRET = 32
        internal val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

        fun new() = ShareKeys(Sealing.random(SECRET))
        fun of(secret: String): ShareKeys? = Sealing.read(secret)?.takeIf { it.size == SECRET }?.let(::ShareKeys)
    }
}

/** What one message tells the person watching. All but the position may be missing. Times in milliseconds since 1970. */
@Serializable
data class LivePosition(
    val v: Int = 1,
    val seq: Long,
    /** When the phone was there, and when this was sent. */
    val t: Long,
    val sent: Long? = null,
    val lat: Double,
    val lon: Double,
    val acc: Double? = null,
    val alt: Double? = null,
    /** Meters per second, and degrees from north. */
    val spd: Double? = null,
    val crs: Double? = null,
    /** `satellite`, `network` or `system`. */
    val src: String? = null,
    val addr: String? = null,
    val town: String? = null,
    val country: String? = null,
    val name: String? = null,
    /** Battery in percent, and whether it is charging. */
    val bat: Int? = null,
    val chg: Boolean? = null,
    /** Where they are going, when they arrive, and how. */
    val dest: String? = null,
    val eta: Long? = null,
    val mode: String? = null,
    /** Since when they have not moved. */
    val still: Long? = null,
)

/** The right to share through someone's relay: its address and a key of one's own. */
@Serializable
data class Invitation(val v: Int = 1, val server: String, val key: String, val name: String = "") {
    companion object {
        private val KEY = Regex("[A-Za-z0-9_-]{43}")

        /** From a link (`https://host/join#…`, `beyondmaps://join?c=…`) or from its last part alone. */
        fun parse(text: String): Invitation? {
            val t = text.trim()
            val part = when {
                t.startsWith("beyondmaps://", ignoreCase = true) -> t.substringAfter("c=", "").substringBefore('&').substringBefore('#')
                '#' in t -> t.substringAfterLast('#')
                else -> t
            }
            if (part.isEmpty()) return null
            val found = try {
                ShareKeys.JSON.decodeFromString(serializer(), (Sealing.read(part) ?: return null).decodeToString())
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (found.v != 1 || !KEY.matches(found.key)) return null
            return found.copy(server = origin(found.server) ?: return null, name = found.name.trim().take(40))
        }

        /** An address as `https://host`, nothing after it; `http` only for this very machine, where a relay is tried out. */
        fun origin(text: String): String? {
            val uri = try { URI(text.trim().trimEnd('/')) } catch (e: URISyntaxException) { return null }
            val host = uri.host?.lowercase() ?: return null
            val here = host == "localhost" || host == "127.0.0.1"
            val scheme = uri.scheme?.lowercase()
            if (scheme != "https" && !(scheme == "http" && here)) return null
            if (!uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null || uri.userInfo != null) return null
            return "$scheme://$host" + if (uri.port == -1) "" else ":${uri.port}"
        }
    }
}
