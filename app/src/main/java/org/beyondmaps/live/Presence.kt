package org.beyondmaps.live

import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Place
import org.beyondmaps.data.Role
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.attempt
import org.beyondmaps.location.Fix
import kotlin.math.max

/** Where the phone is, as one would say it. Times in milliseconds since 1970. */
data class Here(
    val fix: Fix,
    /** When the phone was last known to be there. */
    val at: Long,
    /** The one of the person's own places this is. */
    val place: SavedPlace? = null,
    val address: Place? = null,
    /** Since when they have not moved; null on the way. */
    val still: Long? = null,
) {
    val street: String? get() = address?.let { it.address.line ?: it.name }

    /** What to call it: the name they gave it, else the street, else the figures. */
    val title: String get() = place?.name ?: street ?: fix.position.decimal()

    /** What goes under the title without repeating it. */
    val under: String? get() = if (place != null) street else address?.address?.town ?: address?.address?.area

    /** Meters per second when it is a movement, and not the trembling of the position. */
    val speed: Double? get() = fix.speed?.takeIf { it >= 0.8 && still == null }
}

/**
 * Puts the positions of the phone into words, for the status bar, the widget and the people it is shared with. One
 * service is asked for the address, and only after a real move.
 */
class Presence(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val places: StateFlow<List<SavedPlace>>,
    /** Somebody reads the words: without it, no address is asked for. */
    private val read: () -> Boolean,
    private val address: suspend (LatLon) -> Place?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val uptime: () -> Long = SystemClock::elapsedRealtime,
) {
    private val _here = MutableStateFlow<Here?>(null)
    val here: StateFlow<Here?> = _here.asStateFlow()

    /** Where they stopped, and when: kept when the app is closed, or each update would start the stay again. */
    private var anchor: Pair<LatLon, Long>? = prefs.getString("anchor", null)?.split(' ')?.let { p -> runCatching { LatLon(p[0].toDouble(), p[1].toDouble()) to p[2].toLong() }.getOrNull() }

    /** The position the address is of. */
    private var asked: LatLon? = null
    private var askedAt = 0L
    private var words: Pair<LatLon, Place>? = null

    fun take(fix: Fix) {
        val at = clock() - (uptime() - fix.elapsedMs).coerceAtLeast(0)
        val vague = fix.accuracyM ?: 100.0
        val before = anchor
        if (before == null || Geodesy.quick(before.first, fix.position) > max(60.0, vague + 25) || at < before.second) {
            anchor = fix.position to at
            prefs.edit().putString("anchor", "${fix.position.lat} ${fix.position.lon} $at").apply()
        }
        val still = anchor?.second?.takeIf { at - it >= STILL_MS }
        val last = _here.value
        // At rest, a rough position now and then only confirms the good one.
        val best = if (last != null && still != null && last.still != null && vague > (last.fix.accuracyM ?: 100.0) && Geodesy.quick(last.fix.position, fix.position) < vague + 25) last.fix.copy(elapsedMs = fix.elapsedMs, speed = null, course = null) else fix
        _here.value = Here(best, at, own(best.position), words?.takeIf { Geodesy.quick(it.first, best.position) < max(120.0 + (best.speed ?: 0.0) * 20, best.accuracyM ?: 0.0) }?.second, still)
        ask(best, still != null)
    }

    private fun own(at: LatLon): SavedPlace? = places.value.filter { it.role != Role.Parked && Geodesy.quick(it.position, at) < if (it.role == Role.Favorite) 50 else 80 }.minByOrNull { Geodesy.quick(it.position, at) }

    /** Asks for the address of a position, when it is worth it: a real move since the last one, and not at each corner on the road. */
    private fun ask(fix: Fix, still: Boolean) {
        val vague = fix.accuracyM ?: 1_000.0
        if (!read() || vague > 200) return
        val now = clock()
        val fast = (fix.speed ?: 0.0) > 4
        val moved = asked?.let { Geodesy.quick(it, fix.position) } ?: Double.MAX_VALUE
        if (moved < max(if (fast) 60.0 else 20.0, vague * 0.7) || now - askedAt < if (fast) 15_000 else if (still) 60_000 else 8_000) return
        asked = fix.position
        askedAt = now
        val at = fix.position
        scope.launch {
            val found = attempt(10_000) { address(at) }.getOrNull()
            if (asked != at) return@launch
            // Asked again at the next position, a little later.
            if (found == null) return@launch run { asked = null }
            words = at to found
            _here.value = _here.value?.copy(address = found)
        }
    }

    /** Asks for the words now, for someone who has just begun to read them. */
    fun refresh() {
        _here.value?.let { ask(it.fix, it.still != null) }
    }

    private companion object {
        /** Standing still for a red light is not staying. */
        const val STILL_MS = 180_000L
    }
}
