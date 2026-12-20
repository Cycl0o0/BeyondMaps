package org.beyondmaps.car

import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.VoiceChoice
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.palette.WHITE
import org.beyondmaps.ui.Icons

/** A trip under way: what to do next, when one arrives, and the road. */
class CarGuide(private val car: CarSession) : Screen(car.carContext) {
    private val graph = car.graph

    init {
        // Drawn again only when something it shows has changed: the car allows so many changes.
        lifecycleScope.launch {
            combine(graph.conductor.state.filterNotNull().map(::face), graph.settings.state.map { it.voice }) { a, b -> a to b }.distinctUntilChanged().collect { invalidate() }
        }
        car.map.onAway = ::invalidate
    }

    private fun face(g: Guidance) = listOf(
        g.phase, g.progress.step, road(g.progress.toNextM, graph.settings.state.value.units), Format.minutes(g.progress.remainingS), graph.format.time(g.arrival),
        near(g), follows(g),
    )

    /** Lanes matter once the maneuver is near enough to choose one. */
    private fun near(g: Guidance) = g.progress.toNextM < if (g.route.mode == TravelMode.Drive && (g.speed ?: 0.0) > 20) 1_500 else 500

    /** The maneuver after, when it follows closely. */
    private fun follows(g: Guidance) = g.after != null && (g.next?.distanceM ?: 0.0) < 250 && g.progress.toNextM < 400 && g.after.maneuver.type != "arrive"

    override fun onGetTemplate(): Template {
        val g = graph.conductor.state.value
        val builder = NavigationTemplate.Builder().setBackgroundColor(NIGHT)
        val strip = ActionStrip.Builder()
        if (g == null) return builder.setActionStrip(strip.addAction(Action.APP_ICON).build()).build()
        fun tell(title: Int, text: String, icon: androidx.compose.ui.graphics.vector.ImageVector) = MessageInfo.Builder(car.say(title)).setText(text).setImage(icon(icon, carShades.go)).build()
        builder.setNavigationInfo(
            when (g.phase) {
                Phase.Arrived -> tell(R.string.arrived, g.to, Icons.Trophy)
                Phase.Lost -> tell(R.string.off_route, car.say(if (car.graph.network.online.value) R.string.off_route_about else R.string.off_route_alone), Icons.WarningFill)
                Phase.Rerouting -> tell(R.string.rerouting, g.to, Icons.Refresh)
                Phase.Waiting -> tell(R.string.waiting_position, g.route.steps.firstOrNull()?.instruction ?: g.to, Icons.Locate)
                Phase.OnRoute -> turn(g)
            },
        )
        if (g.phase != Phase.Arrived) {
            builder.setDestinationTravelEstimate(estimate(graph, g))
            val voice = graph.settings.state.value.voice
            strip.addAction(button(when (voice) { VoiceChoice.Full -> Icons.VoiceOn; VoiceChoice.Alerts -> Icons.VoiceAlerts; VoiceChoice.Off -> Icons.VoiceOff }) {
                graph.conductor.setVoice(VoiceChoice.entries[(voice.ordinal + 1) % VoiceChoice.entries.size])
            })
        }
        strip.addAction(Action.Builder().setTitle(car.say(if (g.phase == Phase.Arrived) R.string.done else R.string.end)).setOnClickListener { graph.conductor.end() }.build())
        val map = ActionStrip.Builder()
            .addAction(if (car.map.away) button(Icons.Locate) { car.map.recenter() } else button(Icons.Overview) { car.map.overview() })
            .addAction(button(Icons.Plus) { car.map.closer() }).addAction(button(Icons.Minus) { car.map.farther() }).addAction(Action.PAN)
        return builder.setActionStrip(strip.build()).setMapActionStrip(map.build()).build()
    }

    private fun turn(g: Guidance): NavigationTemplate.NavigationInfo {
        val next = g.next ?: g.step ?: return RoutingInfo.Builder().setLoading(true).build()
        val builder = RoutingInfo.Builder().setCurrentStep(step(next, near(g)), road(g.progress.toNextM, graph.settings.state.value.units))
        if (follows(g)) g.after?.let { builder.setNextStep(step(it, color = WHITE)) }
        return builder.build()
    }
}
