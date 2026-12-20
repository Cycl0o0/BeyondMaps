package org.beyondmaps.live

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.data.Failure
import org.beyondmaps.data.ListFile
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Settings
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import java.io.File
import kotlin.math.abs

/** Why a share is over. */
enum class Ending { Stopped, /** Its time was up. */ Expired, /** They got where they were going. */ Arrived, /** The relay ended it. */ Refused }

/** Where a share ends by itself. */
@Serializable
data class Goal(val name: String, val at: LatLon)

/** One live position handed over, kept on the phone. Once it is over, its keys are erased and it stays listed for a day. */
@Serializable
data class Share(
    val id: String,
    val secret: String,
    val token: String,
    val server: String,
    val path: String = "/",
    val since: Long,
    /** When it ends by itself; null: when it is stopped. */
    val until: Long? = null,
    val goal: Goal? = null,
    /** For whom, as the person wrote it. */
    val label: String? = null,
    /** For the person's own page on the web: there is no link to hand over. */
    val own: Boolean = false,
    /** Started with a trip, and over with it. */
    val trip: Boolean = false,
    /** Stopped here, and the relay does not know yet. */
    val ending: Boolean = false,
    val ended: Long? = null,
    val why: Ending? = null,
) {
    val running: Boolean get() = ended == null && !ending
    val link: String? get() = if (running) ShareKeys.of(secret)?.link(server, path) else null
}

/** What becomes of a share's messages since the app runs. */
data class Pulse(val viewers: Int = 0, val sentAt: Long? = null, /** Why the last one did not go through. */ val trouble: Failure? = null, internal val tries: Int = 0, internal val triedAt: Long = 0)

/**
 * Says how often a position is worth sending. Each message wakes the radio: nobody watching, few are sent, and fewer
 * still for the person's [own] page, which runs all day long.
 */
internal fun pause(watched: Boolean, moving: Boolean, own: Boolean = false): Long = when {
    watched && moving -> 3_000
    watched -> 30_000
    own -> if (moving) 30_000 else 300_000
    moving -> 15_000
    // The page shows a position as live for two minutes.
    else -> 110_000
}

/**
 * The live positions this phone hands over: starting one, sending the position to those that run, ending them. A share
 * sends only while the service of positions runs, whose notification says so.
 */
class Shares(private val context: Context, dir: File, scope: CoroutineScope, private val relay: Relay, private val accounts: Accounts, private val settings: () -> Settings) {
    private val file = ListFile(File(dir, "shares.json"), Share.serializer(), scope)
    val items: StateFlow<List<Share>> get() = file.items
    private val _pulses = MutableStateFlow<Map<String, Pulse>>(emptyMap())
    val pulses: StateFlow<Map<String, Pulse>> = _pulses.asStateFlow()
    private val _over = MutableSharedFlow<Share>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Shares that ended by themselves, for the person to be told. */
    val over: SharedFlow<Share> = _over.asSharedFlow()

    val running: List<Share> get() = items.value.filter { it.running }

    /** The person has the list of their shares open: who watches is asked for more often. */
    @Volatile
    var looked = false
    val watched: Boolean get() = running.any { (_pulses.value[it.id]?.viewers ?: 0) > 0 }

    init {
        val day = System.currentTimeMillis() - 24 * 3_600_000
        if (items.value.any { (it.ended ?: Long.MAX_VALUE) < day }) file.change { l -> l.filterNot { (it.ended ?: Long.MAX_VALUE) < day } }
    }

    /** @throws ServiceException when the relay cannot be reached, or refuses */
    suspend fun start(until: Long?, goal: Goal? = null, label: String? = null, own: Boolean = false, trip: Boolean = false): Share {
        val a = accounts.state.value ?: throw ServiceException(Failure.NoKey, "relay")
        val keys = ShareKeys.new()
        val token = Sealing.write(Sealing.random(32))
        val now = System.currentTimeMillis()
        // One that ends on arrival has an end all the same, should the phone never get there.
        val end = relay.open(a.server, a.key, keys.id, token, until ?: goal?.let { now + GOAL_MS })
        val path = if (settings().sharePicture) a.path else a.plain
        val share = Share(keys.id, Sealing.write(keys.secret), token, a.server, path, now, end, goal, label?.trim()?.take(40)?.ifEmpty { null }, own, trip)
        file.change { it + share }
        return share
    }

    /** Nothing more is sent from now on; the relay is told at once, or as soon as it can be reached. */
    suspend fun stop(id: String, why: Ending = Ending.Stopped) {
        file.change { l -> l.map { if (it.id == id && it.running) it.copy(ending = true, why = why) else it } }
        settle()
    }

    suspend fun stopAll() {
        file.change { l -> l.map { if (it.running) it.copy(ending = true, why = Ending.Stopped) else it } }
        settle()
    }

    /** The trip is over, arrived or given up: so are the shares that were to last as long. */
    suspend fun endTrips(arrived: Boolean) = running.filter { it.trip }.forEach { stop(it.id, if (arrived) Ending.Arrived else Ending.Stopped) }

    fun forget(id: String) = file.change { l -> l.filterNot { it.id == id && it.ended != null } }

    /** Tells the relay about the shares that were stopped. */
    private suspend fun settle() {
        for (s in items.value.filter { it.ending }) {
            val told = attempt(15_000) { relay.close(s.server, s.id, s.token) }.exceptionOrNull()?.failure
            // One it does not know any more is over too.
            if (told == null || told == Failure.NotFound || told == Failure.KeyRefused) end(s, s.why ?: Ending.Stopped)
        }
    }

    private fun end(s: Share, why: Ending) {
        val over = s.copy(secret = "", token = "", ending = false, ended = System.currentTimeMillis(), why = why)
        file.change { l -> l.map { if (it.id == s.id) over else it } }
        _pulses.update { it - s.id }
        if (why != Ending.Stopped) _over.tryEmit(over)
    }

    /** Sends the position to those it is shared with, as often as it is worth, until cancelled. */
    suspend fun follow(here: StateFlow<Here?>, settings: () -> Settings, guidance: () -> Guidance?) {
        val last = HashMap<String, Here>()
        val reached = HashMap<String, Long>()
        while (true) {
            val now = System.currentTimeMillis()
            for (s in running) if (s.until != null && now >= s.until) end(s, Ending.Expired)
            if (items.value.any { it.ending }) settle()
            val h = here.value
            var next = now + 60_000
            for (s in running) {
                if (h == null) break
                val near = s.goal != null && Geodesy.quick(h.fix.position, s.goal.at) < ARRIVED_M && (h.fix.accuracyM ?: 1_000.0) <= 60
                // Driving past one's own door is not arriving.
                if (near) reached.putIfAbsent(s.id, now) else reached -= s.id
                val there = near && ((h.fix.speed ?: 0.0) < 2.5 || now - (reached[s.id] ?: now) > 25_000)
                val pulse = _pulses.value[s.id] ?: Pulse()
                val sent = last[s.id]
                val moving = h.still == null && (sent == null || Geodesy.quick(sent.fix.position, h.fix.position) > 8 || abs((sent.fix.speed ?: 0.0) - (h.fix.speed ?: 0.0)) > 1.5)
                val due = pulse.triedAt + when {
                    pulse.tries > 0 -> (3_000L shl pulse.tries.coerceAtMost(5)).coerceAtMost(60_000)
                    sent == null || there -> 0
                    // The street is known a moment after the position.
                    sent.address == null && h.address != null -> 1_500
                    looked && !s.own -> minOf(8_000, pause(pulse.viewers > 0, moving))
                    else -> pause(pulse.viewers > 0, moving, s.own)
                }
                if (now < due) {
                    next = minOf(next, due)
                    continue
                }
                if (send(s, h, settings(), guidance())) last[s.id] = h
                if (there && (_pulses.value[s.id]?.trouble == null)) stopArrived(s)
                next = minOf(next, System.currentTimeMillis() + 1_000)
            }
            // Until something is due, unless one moves, or a share comes or goes.
            withTimeoutOrNull((next - System.currentTimeMillis()).coerceAtLeast(500)) { merge(here.drop(1), items.drop(1)).first() }
        }
    }

    private suspend fun stopArrived(s: Share) {
        file.change { l -> l.map { if (it.id == s.id && it.running) it.copy(ending = true, why = Ending.Arrived) else it } }
        settle()
    }

    private suspend fun send(s: Share, h: Here, settings: Settings, guidance: Guidance?): Boolean {
        val keys = ShareKeys.of(s.secret) ?: return false.also { end(s, Ending.Refused) }
        val now = System.currentTimeMillis()
        val before = _pulses.value[s.id] ?: Pulse()
        // Asleep, the phone would cut the message short.
        val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "beyondmaps:share")
        awake.acquire(25_000)
        val answer = try {
            attempt(20_000) { relay.send(s.server, s.id, s.token, now, keys.seal(say(now, s, h, settings, guidance))) }
        } finally {
            if (awake.isHeld) awake.release()
        }
        val failure = answer.exceptionOrNull()?.failure
        if (failure == Failure.NotFound || failure == Failure.KeyRefused) {
            end(s, if (s.until != null && now >= s.until - 5_000) Ending.Expired else Ending.Refused)
            return false
        }
        _pulses.update { it + (s.id to if (failure == null) Pulse(answer.getOrThrow().viewers, now, triedAt = now) else before.copy(trouble = failure, tries = before.tries + 1, triedAt = now)) }
        return failure == null
    }

    /** What is said of the position: no more than the person agreed to. */
    private fun say(now: Long, s: Share, h: Here, settings: Settings, g: Guidance?): LivePosition {
        val f = h.fix
        val a = if (settings.shareAddress || s.own) h.address else null
        val battery = if (settings.shareBattery || s.own) context.getSystemService(BatteryManager::class.java) else null
        val trip = g?.takeIf { !it.preview && it.phase != Phase.Arrived }
        return LivePosition(
            seq = now, t = h.at, sent = now, lat = f.position.lat, lon = f.position.lon, acc = f.accuracyM, alt = f.altitudeM, spd = f.speed?.takeIf { h.still == null }, crs = f.course?.takeIf { h.still == null },
            src = when (f.provider) { "gps" -> "satellite"; "network" -> "network"; else -> "system" },
            addr = a?.let { listOfNotNull(it.address.line ?: it.name, it.address.town, it.address.country).joinToString(", ") }, town = a?.address?.city, country = a?.address?.country,
            name = settings.shareName.ifBlank { null },
            bat = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }, chg = battery?.isCharging,
            dest = trip?.to ?: s.goal?.name, eta = trip?.arrival?.toEpochMilli(), mode = trip?.route?.mode?.name?.lowercase(), still = h.still,
        )
    }

    private companion object {
        const val GOAL_MS = 24L * 3_600_000
        const val ARRIVED_M = 90.0
    }
}
