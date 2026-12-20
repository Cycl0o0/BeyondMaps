package org.beyondmaps.guidance

import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.beyondmaps.Graph
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Guide
import org.beyondmaps.core.GuideEvent
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Progress
import org.beyondmaps.core.Route
import org.beyondmaps.core.Step
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.RouteRequest
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Timing
import org.beyondmaps.data.VoiceChoice
import org.beyondmaps.location.Fix
import java.time.Instant

enum class Phase {
    /** No position yet. */
    Waiting,
    OnRoute,

    /** Left the route, looking for another. */
    Rerouting,

    /** Left the route, and no other could be found: no network, or no way. */
    Lost,
    Arrived,
}

/** Guidance at one moment: what the banner, the card and the notification show. */
data class Guidance(
    val route: Route,
    val to: String,
    val phase: Phase,
    val progress: Progress,
    /** The maneuver ahead, and the one after it. */
    val next: Step?,
    val after: Step?,
    val arrival: Instant,
    /** Meters per second. */
    val speed: Double?,
    /** km/h */
    val limit: Double?,
    /** The trip is being shown, not driven. */
    val preview: Boolean,
    /** When the trip began: the same for every way found on it. */
    val trip: Long = 0,
    /** The prompts given so far on this trip, the first one apart: the watch taps the wrist at each new one. */
    val said: Int = 0,
) {
    val step: Step? get() = route.steps.getOrNull(progress.step)

    /** The ride or walk under way, on a public transport trip. */
    val leg: Leg? get() = route.legs.getOrNull(progress.step)

    /** Faster than allowed, beyond what a speedometer may be wrong by. */
    val speeding: Boolean get() = limit != null && speed != null && speed * 3.6 > limit + 4
}

/** Conducts a trip from Go to arrival: follows the positions, speaks, finds another way when the route is left. */
class Conductor(private val graph: Graph) {
    private val _state = MutableStateFlow<Guidance?>(null)
    val state: StateFlow<Guidance?> = _state.asStateFlow()

    private val voice = Voice(graph.context)
    private var guide: Guide? = null
    private var request: RouteRequest? = null
    private var to = ""
    private var preview = false
    private var trip: Job? = null
    private var rerouting: Job? = null
    private var lastReroute = 0L
    private var began = 0L
    private var said = 0

    fun start(route: Route, request: RouteRequest, to: String, preview: Boolean) {
        end(stopService = false)
        this.request = request
        this.to = to
        this.preview = preview
        began = System.currentTimeMillis()
        said = 0
        take(route, Phase.Waiting)
        if (!preview) {
            graph.location.start(USER)
            graph.offline.follow(route)
        }
        ContextCompat.startForegroundService(graph.context, Intent(graph.context, GuidanceService::class.java))
        trip = graph.scope.launch { if (preview) simulate() else graph.location.fix.filterNotNull().collect(::moved) }
    }

    private fun take(route: Route, phase: Phase) {
        val guide = Guide(route, graph.words)
        this.guide = guide
        publish(guide, guide.start(), phase, null)
    }

    private fun publish(guide: Guide, p: Progress, phase: Phase, speed: Double?) {
        val route = guide.route
        _state.value = Guidance(
            route = route,
            to = to,
            phase = phase,
            progress = p,
            next = route.steps.getOrNull(p.step + 1),
            after = route.steps.getOrNull(p.step + 2),
            // A timetable keeps its time of arrival; a road gives it from what is left.
            arrival = route.arrival?.takeIf { route.legs.isNotEmpty() } ?: Instant.now().plusSeconds(p.remainingS.toLong()),
            speed = speed,
            limit = route.limits.firstOrNull { p.index in it.from until it.to }?.value,
            preview = preview,
            trip = began,
            said = said,
        )
    }

    private fun moved(fix: Fix) {
        val guide = guide ?: return
        // A position kept from before the trip, or a vague one, would only mislead.
        if (SystemClock.elapsedRealtime() - fix.elapsedMs > 10_000 || (fix.accuracyM ?: 0.0) > 120) return
        follow(guide, fix.position, fix.accuracyM, fix.speed, fix.course)
    }

    private fun follow(guide: Guide, at: LatLon, accuracyM: Double?, speed: Double?, course: Double?) {
        val (progress, events) = guide.update(at, accuracyM)
        val arrived = events.any { it is GuideEvent.Arrived } || _state.value?.phase == Phase.Arrived
        val phase = when {
            arrived -> Phase.Arrived
            progress.offRoute -> if (rerouting?.isActive == true) Phase.Rerouting else Phase.Lost
            else -> Phase.OnRoute
        }
        val prompt = events.filterIsInstance<GuideEvent.Say>().lastOrNull()
        // The first words of a way say how it starts, which the person sees: the wrist is left alone.
        if (prompt != null && !(progress.step == 0 && prompt.text == guide.route.steps.firstOrNull()?.instruction)) said++
        publish(guide, progress, phase, speed)
        prompt?.let { say(it.text) }
        if (progress.offRoute && !arrived) reroute(at, course)
        if (phase == Phase.Arrived && trip?.isActive == true) {
            trip?.cancel()
            graph.location.stop(USER)
        }
    }

    private fun say(text: String) {
        if (graph.settings.state.value.voice == VoiceChoice.Full) voice.say(text, graph.locale)
    }

    private fun reroute(at: LatLon, course: Double?) {
        val asked = request ?: return
        // A public transport trip is never replaced by itself: its vehicles do not wait.
        if (asked.mode == TravelMode.Transit || rerouting?.isActive == true) return
        // There is no one to ask: the first position after the network is back does.
        if (!graph.network.online.value) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastReroute < REROUTE_EVERY_MS) return
        lastReroute = now
        rerouting = graph.scope.launch {
            _state.value = _state.value?.copy(phase = Phase.Rerouting)
            try {
                val next = asked.copy(stops = listOf(at) + remainingStops(asked), bearing = course, alternatives = false, timing = Timing.Now)
                val route = graph.routes.complete(graph.routes.routes(next).first())
                request = next
                take(route, Phase.OnRoute)
                graph.offline.follow(route)
                if (graph.settings.state.value.voice != VoiceChoice.Off) voice.say(graph.context.getString(org.beyondmaps.R.string.spoken_new_route), graph.locale)
            } catch (e: ServiceException) {
                _state.value = _state.value?.copy(phase = Phase.Lost)
            }
        }
    }

    /** The stops still ahead: those already passed are not gone back to. */
    private fun remainingStops(request: RouteRequest): List<LatLon> {
        val state = _state.value ?: return request.stops.drop(1)
        val passed = state.route.steps.take(state.progress.step + 1).count { it.maneuver.type == "arrive" }
        return request.stops.drop(1 + passed).ifEmpty { listOf(request.destination) }
    }

    /** In a preview: straight to the next maneuver. */
    fun skip() {
        skipping = true
    }

    private var skipping = false

    /** Runs along the route at the speed of each step, faster than life on the long ones. */
    private suspend fun simulate() {
        val route = guide?.route ?: return
        var along = 0.0
        val line = route.geometry
        delay(600)
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val g = guide ?: return
            val state = _state.value ?: return
            val step = state.step
            val pace = if (step != null && step.durationS > 1) (step.distanceM / step.durationS).coerceIn(1.0, 38.0) else 8.0
            // Time runs faster far from a maneuver, so that a preview does not take as long as the trip.
            val rush = (state.progress.toNextM / 100).coerceIn(1.6, if (route.mode == TravelMode.Drive) 12.0 else 8.0)
            along += if (skipping) (state.progress.toNextM - 45).coerceAtLeast(60.0) else pace * rush
            skipping = false
            follow(g, pointAt(line, along), 4.0, pace, null)
            if (_state.value?.phase == Phase.Arrived) return
            delay(1_000)
        }
    }

    private fun pointAt(line: List<LatLon>, meters: Double): LatLon {
        var left = meters
        for (i in 0 until line.size - 1) {
            val d = Geodesy.quick(line[i], line[i + 1])
            if (left <= d && d > 0) return Geodesy.between(line[i], line[i + 1], left / d)
            left -= d
        }
        return line.last()
    }

    fun setVoice(choice: VoiceChoice) {
        graph.settings.change { it.copy(voice = choice) }
        if (choice != VoiceChoice.Full) voice.quiet()
    }

    fun end() = end(stopService = true)

    private fun end(stopService: Boolean) {
        trip?.cancel()
        rerouting?.cancel()
        trip = null
        rerouting = null
        guide = null
        request = null
        voice.end()
        graph.location.stop(USER)
        graph.offline.end()
        _state.value = null
        if (stopService) graph.context.stopService(Intent(graph.context, GuidanceService::class.java))
    }

    private companion object {
        const val USER = "guidance"
        const val REROUTE_EVERY_MS = 12_000L
    }
}
