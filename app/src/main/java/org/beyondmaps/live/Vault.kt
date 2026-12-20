package org.beyondmaps.live

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import org.beyondmaps.data.Failure
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.SavedPlaces
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Settings

/** The saved places as they are sealed: for the person's own site, and for a browser this phone is paired with. */
@Serializable
internal data class Places(val v: Int = 1, val places: List<SavedPlace> = emptyList())

@Serializable
private data class Phone(val v: Int = 1, val secret: String? = null, val name: String? = null)

/**
 * What the phone and the person's own site share, sealed with a key that comes from their password: the site keeps what
 * it cannot read. The saved places, merged one by one, and the way to see where this phone is.
 */
class Vault(private val relay: Relay, private val accounts: Accounts, private val saved: SavedPlaces, private val shares: Shares, private val settings: () -> Settings, scope: CoroutineScope) {
    private val one = Mutex()
    private val _outdated = MutableStateFlow(false)

    /** The password of the site has changed since this phone was linked: it still shares, but can no longer read the vault. */
    val outdated: StateFlow<Boolean> = _outdated.asStateFlow()

    init {
        @OptIn(FlowPreview::class)
        scope.launch { saved.all.drop(1).debounce(2_500).collect { sync() } }
        scope.launch {
            accounts.state.drop(1).collect {
                _outdated.value = false
                if (it != null) sync()
            }
        }
    }

    private fun own(): Pair<Account, ByteArray>? = accounts.state.value?.let { a -> a.vault?.let(Sealing::read)?.let { a to it } }

    private suspend fun <T> read(name: String, serializer: KSerializer<T>): Pair<Long, T?> {
        val (a, key) = own() ?: throw ServiceException(Failure.NoKey, "vault")
        val item = relay.read(a.server, a.key, name) ?: return 0L to null
        val plain = Sealing.open(key, "beyondmaps/v1/vault/$name", item.sealed) ?: throw ServiceException(Failure.KeyRefused, "vault")
        return item.rev to ShareKeys.JSON.decodeFromString(serializer, plain.decodeToString())
    }

    private suspend fun <T> write(name: String, from: Long, serializer: KSerializer<T>, value: T): Boolean {
        val (a, key) = own() ?: throw ServiceException(Failure.NoKey, "vault")
        return relay.write(a.server, a.key, name, from, Sealing.seal(key, "beyondmaps/v1/vault/$name", ShareKeys.JSON.encodeToString(serializer, value).encodeToByteArray())) != null
    }

    /** Brings the saved places of the phone and of the site together. Quietly: it is tried again at the next change or opening. */
    suspend fun sync(): Boolean = one.withLock {
        if (own() == null) return false
        // The site may have learnt something since this phone was linked.
        runCatching { accounts.refresh() }
        try {
            repeat(3) {
                val (rev, there) = read("places", Places.serializer())
                val merged = SavedPlaces.merge(saved.all.value, there?.places.orEmpty())
                saved.take(merged)
                if (there != null && merged.toSet() == there.places.toSet()) return true
                if (write("places", rev, Places.serializer(), Places(places = merged))) return true
                // The site wrote in between: read again, merged again.
            }
            false
        } catch (e: ServiceException) {
            if ("linked_before" in e.message.orEmpty()) _outdated.value = true
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /** Lets the person's own page follow this phone, by a share without an end whose secret only the vault holds. */
    suspend fun showPhone(on: Boolean): Unit = one.withLock {
        for (s in shares.running.filter { it.own }) shares.stop(s.id)
        val secret = if (on) shares.start(null, own = true).secret else null
        repeat(3) { if (write("phone", read("phone", Phone.serializer()).first, Phone.serializer(), Phone(secret = secret, name = settings().shareName.ifBlank { null }))) return }
    }
}
