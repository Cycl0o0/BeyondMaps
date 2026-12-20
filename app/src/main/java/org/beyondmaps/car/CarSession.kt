package org.beyondmaps.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.Graph
import org.beyondmaps.R
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Links
import org.beyondmaps.core.Place
import org.beyondmaps.core.Route
import org.beyondmaps.data.Recent
import org.beyondmaps.data.RouteRequest
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.location.Permission
import org.beyondmaps.map.TripMap

/** One drive with the app on the screen of the car. A trip is the app's: started here or on the phone, both show it. */
class CarSession : Session() {
    val graph: Graph by lazy { (carContext.applicationContext as BeyondMapsApp).graph }
    val map: CarMap by lazy { CarMap(carContext, this) }
    private val screens get() = carContext.getCarService(ScreenManager::class.java)
    private val navigation get() = carContext.getCarService(NavigationManager::class.java)

    /** A car that is tried out, and does not move: trips run by themselves. */
    private var auto = false
    private var navigating = false

    fun say(id: Int, vararg args: Any): String = graph.context.getString(id, *args)

    override fun onCreateScreen(intent: Intent): Screen {
        carShades = graph.palette.night
        map.begin()
        navigation.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() = graph.conductor.end()
            override fun onAutoDriveEnabled() {
                auto = true
            }
        })
        lifecycleScope.launch { graph.conductor.state.collect(::guided) }
        lifecycleScope.launch {
            graph.network.gone.collect { gone ->
                if (gone && navigating) CarToast.makeText(carContext, say(if (graph.offline.trip.value == TripMap.Here) R.string.no_network_kept else R.string.no_network), CarToast.LENGTH_LONG).show()
            }
        }
        if (graph.location.granted() == Permission.None) return CarAsk(this)
        val home = CarHome(this)
        val asked = wanted(intent) ?: return home
        screens.push(home)
        return asked
    }

    override fun onNewIntent(intent: Intent) {
        val asked = wanted(intent)
        // Nothing is asked for: it is the car that begins again. One that starts the app does so twice in a row, and the
        // map given to the first try is lost with it.
        if (asked == null || !map.shown) {
            map.again()
            if (navigating) navigation.navigationStarted()
        }
        if (asked != null) {
            screens.popToRoot()
            screens.push(asked)
        }
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) = map.dress()

    /** Asked for aloud, or by another app: « go to… ». A position, or words to search for. */
    private fun wanted(intent: Intent): Screen? {
        val target = intent.dataString?.let { Links.parse(it) } ?: return null
        val at = target.position ?: return target.query?.let { CarPlaces(this, Looked.For(it)) }
        return CarWays(this, Place(target.query ?: say(R.string.dropped_pin), at, Kind.Place, null))
    }

    /** Looks at the ways to a place. */
    fun go(to: Place) {
        graph.recents.add(Recent(to.name, to.position, to.kind, to.where))
        screens.push(CarWays(this, to))
    }

    fun start(route: Route, request: RouteRequest, to: String) = graph.conductor.start(route, request, to, preview = auto)

    private fun guided(g: Guidance?) {
        val under = g != null && g.phase != Phase.Arrived
        if (under && !navigating) {
            navigating = true
            navigation.navigationStarted()
        }
        if (g != null && navigating) navigation.updateTrip(trip(graph, g))
        if (!under && navigating) {
            navigating = false
            navigation.navigationEnded()
        }
        if (g != null && screens.stackSize > 0 && screens.top !is CarGuide) {
            screens.popToRoot()
            screens.push(CarGuide(this))
        }
        if (g == null && screens.stackSize > 0 && screens.top is CarGuide) screens.popToRoot()
        if (g != null) map.look = CarMap.Look.Trip(g) else if (map.look is CarMap.Look.Trip) map.look = CarMap.Look.Around
    }
}
