package org.beyondmaps.history

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.beyondmaps.BuildConfig
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Mark
import org.beyondmaps.data.Detail
import org.beyondmaps.data.History
import kotlin.math.max

/** What the positions are for, from the least to the most demanding. */
enum class Need {
    /** The history alone. */
    History,

    /** Someone reads it now and then: the status bar, the widget, a page that nobody has open. */
    Sight,

    /** Someone follows it as it goes. */
    Watched,
}

/** What the recorder is doing. */
data class Recording(val on: Boolean, val moving: Boolean = false, val last: Mark? = null)

/**
 * Follows the phone with the app closed, for the history and for whoever else needs the position. On the way it listens
 * closely; at rest it asks for a rough position now and then, and the motion sensor, which costs next to nothing, says
 * when one sets off again.
 */
class Recorder(
    private val context: Context,
    private val history: History,
    private val scope: CoroutineScope,
    /** How closely the history is kept; null when it is not. */
    private val detail: () -> Detail?,
    private val need: () -> Need,
    private val heard: (Location) -> Unit,
) {
    private enum class Pace { Rest, /** Something moved: is one leaving? */ Check, Way }

    private val manager = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val motion = sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val _state = MutableStateFlow(Recording(false))
    val state: StateFlow<Recording> = _state.asStateFlow()

    private var pace = Pace.Check
    private var paceSince = 0L

    /** Where one is at rest. */
    private var anchor: LatLon? = null
    private var kept: Mark? = null
    private val waiting = ArrayList<Mark>()
    private val recent = ArrayDeque<Mark>()
    private val queue = Channel<List<Mark>>(Channel.UNLIMITED)

    init {
        scope.launch(Dispatchers.IO) { for (marks in queue) history.add(marks) }
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            heard(location)
            accept(location)
        }
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    private val trigger = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            if (_state.value.on && pace == Pace.Rest) turn(Pace.Check)
        }
    }

    fun start() {
        if (_state.value.on) return
        _state.value = Recording(true)
        anchor = null
        kept = null
        turn(Pace.Check)
    }

    fun stop() {
        if (!_state.value.on) return
        manager.removeUpdates(listener)
        motion?.let { sensors.cancelTriggerSensor(trigger, it) }
        waiting.clear()
        recent.clear()
        _state.value = Recording(false)
    }

    /** The detail wanted has changed, or who needs the position. */
    fun refresh() {
        if (_state.value.on) turn(pace)
    }

    /** Looks once, as well as the phone can, without changing the pace. */
    @SuppressLint("MissingPermission")
    fun look() {
        val provider = provider() ?: return
        val request = LocationRequest.Builder(1_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).setDurationMillis(25_000).build()
        try {
            manager.getCurrentLocation(provider, request, null, ContextCompat.getMainExecutor(context)) { it?.let(listener::onLocationChanged) }
        } catch (e: SecurityException) {
            return
        }
    }

    private fun provider(): String? = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { manager.hasProvider(it) }

    @SuppressLint("MissingPermission")
    private fun turn(next: Pace) {
        pace = next
        // By the clock of the positions.
        paceSince = waiting.lastOrNull()?.time ?: recent.lastOrNull()?.time ?: kept?.time ?: System.currentTimeMillis()
        if (next != Pace.Way) recent.clear()
        if (next != Pace.Check) waiting.clear()
        manager.removeUpdates(listener)
        motion?.let { sensors.cancelTriggerSensor(trigger, it) }
        val need = need()
        val kept = detail() ?: Detail.Normal
        val request = when (next) {
            Pace.Rest -> when (need) {
                Need.History -> LocationRequest.Builder(10 * 60_000).setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY).setMinUpdateIntervalMillis(60_000)
                // A minute: the phone wakes for it, and tells those it shares with that it is still there.
                Need.Sight -> LocationRequest.Builder(60_000).setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
                Need.Watched -> LocationRequest.Builder(10_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            }
            Pace.Check -> LocationRequest.Builder(5_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            Pace.Way ->
                if (need == Need.History) LocationRequest.Builder(kept.everyMs).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).setMinUpdateIntervalMillis(kept.everyMs / 2).setMaxUpdateDelayMillis(kept.delayMs)
                else LocationRequest.Builder(minOf(kept.everyMs, if (need == Need.Watched) 2_000 else 3_000)).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).setMinUpdateIntervalMillis(1_000)
        }.build()
        val provider = provider() ?: return
        try {
            manager.requestLocationUpdates(provider, request, ContextCompat.getMainExecutor(context), listener)
        } catch (e: SecurityException) {
            // The permission was taken back: nothing more is recorded.
            return stop()
        }
        if (next == Pace.Rest) motion?.let { sensors.requestTriggerSensor(trigger, it) }
        _state.value = _state.value.copy(moving = next == Pace.Way)
    }

    private fun accept(l: Location) {
        // A made-up position (of an app that plays with them) is no history.
        if (l.isMock && !BuildConfig.DEBUG) return
        accept(
            Mark(
                l.time, LatLon.of(l.latitude, l.longitude) ?: return, if (l.hasAccuracy()) l.accuracy else null,
                if (l.hasMslAltitude()) l.mslAltitudeMeters.toFloat() else if (l.hasAltitude()) l.altitude.toFloat() else null, if (l.hasSpeed()) l.speed else null,
            ),
        )
    }

    internal fun accept(m: Mark) {
        if (!_state.value.on || m.time <= (kept?.time ?: 0)) return
        val vague = (m.accuracyM ?: 50f).toDouble()
        val here = anchor
        when (pace) {
            Pace.Rest -> {
                if (here == null || Geodesy.quick(here, m.at) > max(100.0, vague + 50)) {
                    turn(Pace.Check)
                    waiting += m
                } else if (m.time - (kept?.time ?: 0) >= 9 * 60_000) keep(m)
            }
            Pace.Check -> {
                waiting += m
                val since = m.time - paceSince
                when {
                    here == null -> if (vague <= 35 || since > 30_000) {
                        // The first position: what comes next tells whether one is moving.
                        anchor = m.at
                        keep(m)
                        waiting.clear()
                        if ((m.speed ?: 0f) > 1.5f) turn(Pace.Way)
                    }
                    vague <= 80 && Geodesy.quick(here, m.at) > max(60.0, vague + 25) -> {
                        val way = waiting.toList()
                        turn(Pace.Way)
                        way.forEach(::keep)
                        recent += way
                    }
                    since > CHECK_MS -> {
                        if (m.time - (kept?.time ?: 0) >= 9 * 60_000) keep(m)
                        turn(Pace.Rest)
                    }
                }
            }
            Pace.Way -> {
                val last = kept
                // Followed more closely than the history asks for, it keeps no more.
                val every = detail()?.takeIf { need() != Need.History }?.let { it.everyMs * 3 / 4 } ?: 0
                if (last == null || Geodesy.quick(last.at, m.at) > 4 && m.time - last.time >= every || m.time - last.time > 45_000) keep(m)
                recent += m
                while (m.time - recent.first().time > REST_MS + 60_000) recent.removeFirst()
                val sharp = recent.filter { (it.accuracyM ?: 50f) <= 60 }.ifEmpty { recent }
                val middle = LatLon(sharp.sumOf { it.at.lat } / sharp.size, sharp.sumOf { it.at.lon } / sharp.size)
                if (m.time - recent.first().time >= REST_MS && sharp.all { Geodesy.quick(it.at, middle) < 55 }) {
                    anchor = middle
                    turn(Pace.Rest)
                }
            }
        }
    }

    private fun keep(m: Mark) {
        if (m.time <= (kept?.time ?: 0)) return
        kept = m
        if (detail() != null) queue.trySend(listOf(m))
        _state.value = _state.value.copy(last = m)
    }

    private companion object {
        const val CHECK_MS = 150_000L
        const val REST_MS = 270_000L
    }
}
