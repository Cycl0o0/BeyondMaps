package org.beyondmaps.live

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Http
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.get
import org.beyondmaps.data.list
import org.beyondmaps.data.num
import org.beyondmaps.data.str

/** The relay's answer to a position: how many people have the page open. */
data class Heard(val viewers: Int, val expiresAt: Long?)

/**
 * Whom the relay takes this phone for, and where its pages of live positions are: [path] for this person, with their
 * picture when the site is theirs, and [plain] for anyone.
 */
data class Standing(val name: String, val path: String, val plain: String)

/** A sealed item of the vault, and its revision. */
data class VaultItem(val rev: Long, val sealed: Sealed)

/** The relay over HTTP, as `web/CONTRACT.md` describes it. */
class Relay(private val http: Http) {
    private val jsonType = "application/json".toMediaType()

    private suspend fun ask(method: String, url: String, key: String?, body: JsonObject? = null): JsonElement {
        val request = Request.Builder().url(url).apply { if (key != null) header("Authorization", "Bearer $key") }
            .method(method, body?.toString()?.toRequestBody(jsonType) ?: if (method == "PUT" || method == "POST") ByteArray(0).toRequestBody(null) else null).build()
        val text = http.text(NAME, request, key.orEmpty())
        return if (text.isEmpty()) JsonNull else try {
            Http.JSON.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            throw ServiceException(Failure.BadAnswer, NAME)
        }
    }

    // ----- A place or a way handed over -----

    /**
     * An id for a link to a place or a way (web/CONTRACT.md, "Places and ways"): only it is kept on the site, which draws the
     * page's map with Mapbox's for 30 days. Also who sends it, as the site names the owner. [key]: this phone's at the
     * person's own site; none at a site open to all, which gives an id to whoever asks and names no one.
     */
    suspend fun spot(server: String, key: String?): Pair<String, String?> {
        val a = ask("POST", "$server/api/v1/spots", key, buildJsonObject { })
        return (a["id"].str ?: throw ServiceException(Failure.BadAnswer, NAME)) to a["by"].str
    }

    // ----- This phone -----

    /** The salt and the number of turns that a password is stretched with. */
    suspend fun account(server: String): Pair<ByteArray, Int> {
        val a = ask("GET", "$server/api/v1/account", null)
        val salt = a["salt"].str?.let(Sealing::read)
        val turns = a["iterations"].num?.toInt()
        // A server that asked for too few would learn the password.
        if (salt == null || salt.size < 16 || turns == null || turns !in 100_000..5_000_000) throw ServiceException(Failure.BadAnswer, NAME)
        return salt to turns
    }

    /** Links this phone, and returns its key. */
    suspend fun link(server: String, proof: String, name: String): String =
        ask("POST", "$server/api/v1/devices", null, buildJsonObject { put("proof", proof); put("name", name) })["key"].str ?: throw ServiceException(Failure.BadAnswer, NAME)

    suspend fun me(server: String, key: String): Standing = ask("GET", "$server/api/v1/me", key).let { a -> (a["live"].str ?: "/").let { plain -> Standing(a["name"].str.orEmpty(), a["own"].str ?: plain, plain) } }

    // ----- Shares -----

    /** @param expiresAt when the relay ends it by itself; null: never. Returns what the relay made of it. */
    suspend fun open(server: String, key: String, id: String, token: String, expiresAt: Long?): Long? =
        ask("PUT", "$server/api/v1/shares/$id", key, buildJsonObject {
            put("writeTokenHash", Sealing.mark(token))
            put("expiresAt", expiresAt?.let(::JsonPrimitive) ?: JsonNull)
        })["expiresAt"].num?.toLong()

    suspend fun send(server: String, id: String, token: String, seq: Long, position: Sealed): Heard =
        ask("POST", "$server/api/v1/shares/$id/updates", token, buildJsonObject { put("seq", seq); put("iv", position.iv); put("ct", position.ct) })
            .let { Heard(it["viewers"].num?.toInt() ?: 0, it["expiresAt"].num?.toLong()) }

    suspend fun close(server: String, id: String, token: String) {
        ask("DELETE", "$server/api/v1/shares/$id", token)
    }

    // ----- What the phone and the web share -----

    /** Null when there is nothing by this name yet. */
    suspend fun read(server: String, key: String, name: String): VaultItem? = try {
        ask("GET", "$server/api/v1/vault/$name", key).let { v ->
            VaultItem(v["rev"].num?.toLong() ?: throw ServiceException(Failure.BadAnswer, NAME), Sealed(v["iv"].str.orEmpty(), v["ct"].str.orEmpty()))
        }
    } catch (e: ServiceException) {
        if (e.failure == Failure.NotFound) null else throw e
    }

    /** Null when someone else wrote since [from]: to be read again and merged. */
    suspend fun write(server: String, key: String, name: String, from: Long, item: Sealed): Long? = try {
        ask("PUT", "$server/api/v1/vault/$name", key, buildJsonObject { put("baseRev", from); put("iv", item.iv); put("ct", item.ct) })["rev"].num?.toLong()
    } catch (e: ServiceException) {
        if ("\"newer\"" in e.message.orEmpty()) null else throw e
    }

    // ----- A browser and this phone (web/CONTRACT.md, "A browser and a phone") -----

    /** How the site took the phone's half of a pairing. */
    enum class Joined { Done, /** Another phone had read the code. */ Taken, /** The code is over, or the site pairs nothing. */ Gone }

    /** What the site says of a pairing: the revision of what the two keep there, by name, and how many things wait for the phone. */
    class PairingState(val items: Map<String, Long>, val sent: Int)

    /** Something a browser sent, as the site keeps it. */
    class Waiting(val n: Long, val sealed: Sealed)

    /** The phone has read a code: its half, what it will be known by, and a first word sealed for the browser. */
    suspend fun join(server: String, id: String, phoneKey: String, token: String, hello: Sealed): Joined = try {
        ask("POST", "$server/api/v1/pairings/$id/phone", null, buildJsonObject {
            put("key", phoneKey)
            put("tokenHash", Sealing.mark(token))
            put("hello", buildJsonObject { put("iv", hello.iv); put("ct", hello.ct) })
        })
        Joined.Done
    } catch (e: ServiceException) {
        if (e.failure == Failure.NotFound) Joined.Gone else if ("\"taken\"" in e.message.orEmpty()) Joined.Taken else throw e
    }

    /** Null when the site knows no such pairing: it was undone, or forgotten. */
    suspend fun pairing(server: String, id: String, token: String): PairingState? = try {
        ask("GET", "$server/api/v1/pairings/$id", token).let { a ->
            PairingState((a["items"] as? JsonObject).orEmpty().mapValues { it.value["rev"].num?.toLong() ?: 0 }, a["sent"].num?.toInt() ?: 0)
        }
    } catch (e: ServiceException) {
        if (e.failure == Failure.NotFound) null else throw e
    }

    /** Null when the two keep nothing by this name yet. */
    suspend fun item(server: String, id: String, token: String, name: String): VaultItem? = try {
        ask("GET", "$server/api/v1/pairings/$id/items/$name", token).let { v ->
            VaultItem(v["rev"].num?.toLong() ?: throw ServiceException(Failure.BadAnswer, NAME), Sealed(v["iv"].str.orEmpty(), v["ct"].str.orEmpty()))
        }
    } catch (e: ServiceException) {
        if (e.failure == Failure.NotFound) null else throw e
    }

    /** Null when the browser wrote since [from]: to be read again and merged. */
    suspend fun keep(server: String, id: String, token: String, name: String, from: Long, item: Sealed): Long? = try {
        ask("PUT", "$server/api/v1/pairings/$id/items/$name", token, buildJsonObject { put("baseRev", from); put("iv", item.iv); put("ct", item.ct) })["rev"].num?.toLong()
    } catch (e: ServiceException) {
        if ("\"newer\"" in e.message.orEmpty()) null else throw e
    }

    /** What the browser sent and this phone has not taken, the oldest first. */
    suspend fun sent(server: String, id: String, token: String): List<Waiting> =
        ask("GET", "$server/api/v1/pairings/$id/sent", token)["sent"].list.mapNotNull { s -> s["n"].num?.toLong()?.let { Waiting(it, Sealed(s["iv"].str.orEmpty(), s["ct"].str.orEmpty())) } }

    /** The phone has what was sent, up to [n]. */
    suspend fun took(server: String, id: String, token: String, n: Long) {
        ask("DELETE", "$server/api/v1/pairings/$id/sent/$n", token)
    }

    suspend fun unpair(server: String, id: String, token: String) {
        ask("DELETE", "$server/api/v1/pairings/$id", token)
    }

    private companion object {
        const val NAME = "relay"
    }
}

/** Where this phone shares through, and as whom. [vault]: the key of what it shares with the web page of the same person. */
@Serializable
data class Account(val server: String, val key: String, val path: String = "/", val name: String = "", val vault: String? = null, val plain: String = path) {
    val host: String get() = server.substringAfter("://")
    /** The person's own site, and not someone else's relay. */
    val own: Boolean get() = vault != null
}

/** Links this phone to the person's own site by their password, or to a relay by an invitation. */
class Accounts(private val relay: Relay, private val prefs: SharedPreferences, private val device: String) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<Account?> = _state.asStateFlow()

    private fun load(): Account? = prefs.getString("account", null)?.let { runCatching { ShareKeys.JSON.decodeFromString(Account.serializer(), it) }.getOrNull() }

    private fun keep(a: Account?) {
        _state.value = a
        prefs.edit().apply { if (a == null) remove("account") else putString("account", ShareKeys.JSON.encodeToString(Account.serializer(), a)) }.apply()
    }

    /** The site this phone was last linked to: what the field of its address starts with. */
    val site: String get() = prefs.getString("site", null).orEmpty()

    /** The password is stretched here and leaves the phone in no form; what is sent proves that it is known. */
    suspend fun link(server: String, password: String): Account {
        val (salt, turns) = relay.account(server)
        val root = withContext(Dispatchers.Default) { Sealing.stretch(password, salt, turns) }
        val key = relay.link(server, Sealing.write(Sealing.derive(root, PROOF)), device)
        return finish(Account(server, key, vault = Sealing.write(Sealing.derive(root, VAULT)))).also { prefs.edit().putString("site", server).apply() }
    }

    suspend fun accept(i: Invitation): Account = finish(Account(i.server, i.key, name = i.name))

    private suspend fun finish(a: Account): Account {
        val me = relay.me(a.server, a.key)
        return a.copy(path = me.path, plain = me.plain, name = a.name.ifEmpty { me.name }).also(::keep)
    }

    /** Asks again where the pages are: the site changes, the link with it stays. */
    suspend fun refresh() {
        val a = state.value ?: return
        val me = relay.me(a.server, a.key)
        if (state.value == a && (me.path != a.path || me.plain != a.plain)) keep(a.copy(path = me.path, plain = me.plain))
    }

    fun leave() = keep(null)

    companion object {
        /** What was typed as the address of a site, as `https://host`; null when it is not one. */
        fun address(typed: String): String? = typed.trim().let { Invitation.origin(if ("://" in it) it else "https://$it") }

        const val PROOF = "beyondmaps/v1/proof"
        const val VAULT = "beyondmaps/v1/vault"
    }
}
