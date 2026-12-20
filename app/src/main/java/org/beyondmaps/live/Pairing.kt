package org.beyondmaps.live

import android.content.SharedPreferences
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Http
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.SavedPlaces
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.get
import org.beyondmaps.data.num
import org.beyondmaps.data.str
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

/** What a browser and this phone end with: the key they seal with, and four digits that only the two can work out. */
class Agreed(val key: ByteArray, val check: String)

/**
 * A browser and this phone, brought together by a code the browser shows and the phone reads with its camera
 * (web/CONTRACT.md, "A browser and a phone"). The code is the browser's half of a key agreement, and the phone's half
 * goes back through the site, which so never has the key the two seal with.
 */
object Pairing {
    private const val ID = "beyondmaps/v1/pairing/id"
    private const val KEY = "beyondmaps/v1/pairing/key"
    private const val CHECK = "beyondmaps/v1/pairing/check"
    private val curve: ECParameterSpec by lazy { AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java) }

    /** What the site calls a pairing. It comes from the code, which the site is never given. */
    fun id(code: ByteArray): String = Sealing.write(Sealing.derive(code, ID, 16))

    /** What something sealed belongs to: it cannot pass for something else, nor for another pairing's. */
    fun about(id: String, name: String): String = "beyondmaps/v1/pairing/$id/$name"

    /** A point written short (2 or 3 by whether y is even, then x), found again on the curve. Null when it is on none. */
    internal fun point(short: ByteArray): ECPoint? {
        if (short.size != 33 || (short[0] != 2.toByte() && short[0] != 3.toByte())) return null
        val p = (curve.curve.field as ECFieldFp).p
        val x = BigInteger(1, short.copyOfRange(1, 33))
        if (x >= p) return null
        val square = (x.pow(3) + curve.curve.a * x + curve.curve.b).mod(p)
        // The field's size is 3 modulo 4: a root is one power away.
        val y = square.modPow((p + BigInteger.ONE).shiftRight(2), p)
        if ((y * y).mod(p) != square) return null
        return ECPoint(x, if (y.testBit(0) == (short[0] == 3.toByte())) y else p - y)
    }

    /** A point written whole: 4, x, y. */
    internal fun whole(point: ECPoint): ByteArray = byteArrayOf(4) + fixed(point.affineX) + fixed(point.affineY)

    private fun fixed(n: BigInteger): ByteArray = n.toByteArray().let { b -> if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }

    /** The phone's half of a pairing: made for one code, and kept no longer than it takes to agree. */
    fun half(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /**
     * From the phone's own half and the code. Both public halves go into it as they travelled, the code then the
     * phone's ([phoneKey], written whole). Null when the code is no point of the curve.
     */
    fun agree(own: PrivateKey, code: ByteArray, phoneKey: ByteArray): Agreed? = point(code)?.let { agree(own, it, code, phoneKey) }

    /** From one's own half and the other's. */
    internal fun agree(own: PrivateKey, theirs: ECPoint, code: ByteArray, phoneKey: ByteArray): Agreed {
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(own)
            doPhase(KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(theirs, curve)), true)
            generateSecret()
        }
        val salt = MessageDigest.getInstance("SHA-256").digest(code + phoneKey)
        val number = Sealing.derive(secret, CHECK, 4, salt).fold(0L) { n, b -> (n shl 8) or (b.toLong() and 0xff) }
        return Agreed(Sealing.derive(secret, KEY, Sealing.KEY, salt), (number % 10_000).toString().padStart(4, '0'))
    }
}

/** What the code of a browser says: the site it is open on, and its half of the agreement. */
class PairCode private constructor(val server: String, val code: ByteArray) {
    val id: String = Pairing.id(code)
    val host: String get() = server.substringAfter("://")

    companion object {
        private const val MARK = "#pair:"
        private val CODE = Regex("[A-Za-z0-9_-]{44}")

        /** From what the camera read, or what was pasted: `https://host/#pair:<code>`. Null for anything else. */
        fun parse(text: String): PairCode? {
            val t = text.trim()
            val at = t.indexOf(MARK)
            if (at < 0) return null
            val server = Invitation.origin(t.substring(0, at)) ?: return null
            val code = t.substring(at + MARK.length).takeIf(CODE::matches)?.let(Sealing::read) ?: return null
            return if (Pairing.point(code) == null) null else PairCode(server, code)
        }
    }
}

/** A browser this phone is paired with. */
@Serializable
data class Paired(
    val server: String,
    val id: String,
    /** What this phone is known by at the site. */
    val token: String,
    /** The key the two seal with. */
    val key: String,
    val since: Long,
    /** How the browser calls itself. Null until it has said so, which it does once the person has typed [check] there. */
    val browser: String? = null,
    /** The digits to type in the browser, for as long as it has not heard them. */
    val check: String? = null,
    /** When the last things taken from it were sent, by its own clock: none of them is taken twice. */
    val taken: List<Long> = emptyList(),
) {
    val host: String get() = server.substringAfter("://")
}

/** What a browser sends the phone: a place, or a way by its two ends and how one goes. */
sealed interface Sending {
    data class Place(val name: String, val at: LatLon) : Sending

    /** [from] null: from where the phone is. */
    data class Way(val mode: TravelMode, val from: Place?, val to: Place) : Sending

    companion object {
        private val MODES = mapOf("drive" to TravelMode.Drive, "transit" to TravelMode.Transit, "walk" to TravelMode.Walk, "cycle" to TravelMode.Cycle)

        private fun place(of: JsonElement?): Place? {
            val name = of["n"].str?.trim()?.take(200)?.ifEmpty { null } ?: return null
            val at = LatLon.of(of["p"][0].num, of["p"][1].num) ?: return null
            return Place(name, at)
        }

        /**
         * Reads what a browser sealed, with when it was sent. Null for what is no sending this phone knows: it comes
         * from the person's own browser, and is still read as if it could say anything.
         */
        fun read(text: String): Pair<Long, Sending>? {
            val said = try {
                Http.JSON.parseToJsonElement(text)
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (said["v"].num != 1.0) return null
            val at = said["at"].num?.toLong()?.takeIf { it > 0 } ?: return null
            return when (said["k"].str) {
                "place" -> place(said)?.let { at to it }
                "route" -> {
                    val mode = MODES[said["m"].str] ?: return null
                    val to = place(said["to"]) ?: return null
                    // A start that cannot be read is not taken for none.
                    val from = said["f"]?.let { place(it) ?: return null }
                    at to Way(mode, from, to)
                }
                else -> null
            }
        }
    }
}

/** What a browser sent, to open: [n] is its number at the site, [at] when it was sent. */
data class Received(val from: Paired, val n: Long, val at: Long, val sending: Sending)

/** How reading a code ended. */
sealed interface Joining {
    /** The site has this phone's half: the digits of [with] are for the person to type in the browser. */
    data class Done(val with: Paired) : Joining

    /** Another phone had read the code. */
    data object Taken : Joining

    /** The code is over, or its site pairs nothing. */
    data object Gone : Joining
}

/**
 * The browsers this phone is paired with. With each it keeps the saved places the same on both, merged one by one, and
 * takes what the browser sends. Nothing is pushed to a phone: the site is asked when the app is looked at.
 */
class Pairings(
    private val relay: Relay,
    private val prefs: SharedPreferences,
    /** The saved places, those removed lately included, and what takes them once merged. */
    private val places: StateFlow<List<SavedPlace>>,
    private val take: (List<SavedPlace>) -> Unit,
    private val device: String,
    scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val one = Mutex()
    private val _items = MutableStateFlow(load())

    /** Those whose browser has yet to hear the digits included: their [Paired.browser] is null. */
    val items: StateFlow<List<Paired>> = _items.asStateFlow()

    /** The places as they were when a pairing last had them brought together, and the revision the site then had. */
    private class Settled(val rev: Long, val places: List<SavedPlace>)

    private val settled = HashMap<String, Settled>()

    init {
        @OptIn(FlowPreview::class)
        scope.launch { places.drop(1).debounce(SETTLE_MS).collect { if (items.value.any { it.browser != null }) look() } }
    }

    private fun load(): List<Paired> = prefs.getString(KEPT, null)?.let { runCatching { ShareKeys.JSON.decodeFromString(ListSerializer(Paired.serializer()), it) }.getOrNull() }.orEmpty()

    @Synchronized
    private fun keep(list: List<Paired>) {
        _items.value = list
        prefs.edit().putString(KEPT, ShareKeys.JSON.encodeToString(ListSerializer(Paired.serializer()), list)).apply()
    }

    /** Changes one pairing, or drops it when [with] answers null. Returns it as it is after, null when it is no longer there. */
    @Synchronized
    private fun change(id: String, with: (Paired) -> Paired?): Paired? {
        val next = items.value.mapNotNull { if (it.id == id) with(it) else it }
        if (next != items.value) keep(next)
        return next.firstOrNull { it.id == id }
    }

    /** What the site need not have heard right now: it learns of it another time, or does without. */
    private suspend fun quietly(say: suspend () -> Unit) {
        try {
            say()
        } catch (e: ServiceException) {
            // Not now.
        }
    }

    /**
     * This phone has read a code: its half goes to the site, with a first word that only the browser can open. Nothing
     * else is shared until the person has typed the digits in the browser, which then says its name ([look]).
     */
    suspend fun join(code: PairCode): Joining {
        val half = Pairing.half()
        val phoneKey = Pairing.whole((half.public as ECPublicKey).w)
        val agreed = Pairing.agree(half.private, code.code, phoneKey) ?: return Joining.Gone
        val token = Sealing.write(Sealing.random(32))
        val hello = Sealing.seal(agreed.key, Pairing.about(code.id, "hello"), buildJsonObject { put("v", 1); put("name", device.take(60)) }.toString().encodeToByteArray())
        when (relay.join(code.server, code.id, Sealing.write(phoneKey), token, hello)) {
            Relay.Joined.Taken -> return Joining.Taken
            Relay.Joined.Gone -> return Joining.Gone
            Relay.Joined.Done -> Unit
        }
        val with = Paired(code.server, code.id, token, Sealing.write(agreed.key), now(), check = agreed.check)
        keep(items.value.filterNot { it.id == with.id } + with)
        return Joining.Done(with)
    }

    /**
     * Looks at each pairing, or at [only] one: whether its browser has heard the digits, the places of both, and what
     * the browser sent, which is returned for the app to open and then to say it [took]. Quietly: a site that does not
     * answer is asked again the next time.
     */
    suspend fun look(only: String? = null): List<Received> = one.withLock {
        val out = ArrayList<Received>()
        for (p in items.value) {
            if (only != null && p.id != only) continue
            try {
                out += lookAt(p)
            } catch (e: ServiceException) {
                // Not now.
            } catch (e: IllegalArgumentException) {
                // Sealed by the browser, and not what this phone reads: left as it is.
            }
        }
        // Undone meanwhile, it opens nothing.
        out.filter { r -> items.value.any { it.id == r.from.id } }
    }

    private suspend fun lookAt(p: Paired): List<Received> {
        val state = relay.pairing(p.server, p.id, p.token)
        if (state == null) {
            // Undone from the browser, or forgotten by the site: nothing ties this phone any more.
            change(p.id) { null }
            settled.remove(p.id)
            return emptyList()
        }
        val key = Sealing.read(p.key) ?: return emptyList()
        var with = p
        if (with.browser == null) {
            val said = if ("browser" in state.items) relay.item(p.server, p.id, p.token, "browser")?.let { Sealing.open(key, Pairing.about(p.id, "browser"), it.sealed) } else null
            if (said == null) {
                // The digits were never typed: a pairing left at that is undone.
                if (now() - p.since > UNSURE_MS) {
                    change(p.id) { null }
                    quietly { relay.unpair(p.server, p.id, p.token) }
                }
                return emptyList()
            }
            val name = runCatching { Http.JSON.parseToJsonElement(said.decodeToString())["name"].str }.getOrNull()?.take(60).orEmpty()
            with = change(p.id) { it.copy(browser = name, check = null) } ?: return emptyList()
        }
        share(with, key, state.items["places"] ?: 0)
        return if (state.sent > 0) received(with, key) else emptyList()
    }

    /** Brings the saved places of the phone and of the browser together, as the vault does with the person's own site. */
    private suspend fun share(p: Paired, key: ByteArray, there: Long) {
        // Nothing has changed on either side since the last time.
        if (settled[p.id]?.let { it.rev == there && it.places === places.value } == true) return
        val about = Pairing.about(p.id, "places")
        var kept = there != 0L
        repeat(3) {
            val item = if (kept) relay.item(p.server, p.id, p.token, "places") else null
            val theirs = item?.let {
                val plain = Sealing.open(key, about, it.sealed) ?: throw ServiceException(Failure.KeyRefused, NAME)
                ShareKeys.JSON.decodeFromString(Places.serializer(), plain.decodeToString()).places
            }
            val merged = SavedPlaces.merge(places.value, theirs.orEmpty())
            take(merged)
            // Changed here while this was going on: it is all looked at again the next time.
            val mine = places.value.takeIf { it == merged }
            val rev = if (item != null && theirs != null && merged.toSet() == theirs.toSet()) item.rev
            else relay.keep(p.server, p.id, p.token, "places", item?.rev ?: 0, Sealing.seal(key, about, ShareKeys.JSON.encodeToString(Places.serializer(), Places(places = merged)).encodeToByteArray()))
            if (rev != null) {
                if (mine != null) settled[p.id] = Settled(rev, mine) else settled.remove(p.id)
                return
            }
            // The browser wrote in between: read again, merged again.
            kept = true
        }
    }

    private suspend fun received(p: Paired, key: ByteArray): List<Received> {
        val waiting = relay.sent(p.server, p.id, p.token)
        val good = waiting.mapNotNull { s ->
            val text = Sealing.open(key, Pairing.about(p.id, "sent"), s.sealed)?.decodeToString() ?: return@mapNotNull null
            val (at, sending) = Sending.read(text) ?: return@mapNotNull null
            // Kept by the site and given twice, it is still opened once.
            if (at in p.taken) null else Received(p, s.n, at, sending)
        }.distinctBy { it.at }
        // Nothing in it for this phone: it need not wait there.
        if (good.isEmpty() && waiting.isNotEmpty()) quietly { relay.took(p.server, p.id, p.token, waiting.maxOf { it.n }) }
        return good
    }

    /** The app has opened what was sent: it is not taken twice, and the site forgets it. */
    suspend fun took(all: List<Received>) {
        for ((id, list) in all.groupBy { it.from.id }) {
            val p = change(id) { it.copy(taken = (it.taken + list.map { r -> r.at }).takeLast(REMEMBERED)) } ?: continue
            quietly { relay.took(p.server, p.id, p.token, list.maxOf { it.n }) }
        }
    }

    /** Undoes a pairing: here at once, and at the site, where the browser learns of it. The places stay on both. */
    suspend fun unpair(p: Paired) {
        change(p.id) { null }
        quietly { relay.unpair(p.server, p.id, p.token) }
    }

    companion object {
        private const val NAME = "pairing"
        private const val KEPT = "pairings"
        private const val SETTLE_MS = 2_500L

        /** How many sendings are remembered as taken: more than the site ever keeps waiting. */
        private const val REMEMBERED = 40

        /** How long the browser is waited for to hear the digits: as long as the site waits (web/src/pairing.ts). */
        const val UNSURE_MS = 3_600_000L
    }
}
