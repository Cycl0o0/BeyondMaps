package org.beyondmaps.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.beyondmaps.core.Forecasts
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Route
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Timing
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import java.time.Instant

// The weather, from AccuWeather: on the map for what it looks at, in a panel when asked for, and where a way ends.
// It is asked by squares of some five kilometers, and what was answered serves for a while (data/Weather.kt).

/** From this scale the map looks at a town and what is around it: its middle has one weather. */
private const val SKY_ZOOM = 9.0

/** How long after a refusal the map asks again by itself. Opening the panel asks at once. */
private fun again(failure: Failure): Long = when (failure) {
    Failure.Offline, Failure.Timeout, Failure.ServerError, Failure.BadAnswer -> 2 * 60_000L
    Failure.RateLimited -> 15 * 60_000L
    // A key that is refused, an allowance that is spent, a place AccuWeather does not have: nothing changes soon.
    else -> 60 * 60_000L
}

/** The weather of the middle of the map: looked at when the map comes to rest, and again as time passes. */
internal fun AppModel.lookAtSky() {
    val center = map.center
    if (!graph.weather.available || !settings.value.weather || guidance.value != null || center == null || map.zoom < SKY_ZOOM) {
        skyJob?.cancel()
        sky = null
        skyCell = null
        return
    }
    val cell = Forecasts.cell(center)
    val now = System.currentTimeMillis()
    val same = cell == skyCell
    val shown = sky
    val current = when (shown) {
        null -> false
        Load.Busy -> true
        // As long as the source would give the same answer again.
        is Load.Ready -> graph.weather.known(cell) != null
        // Unless the answer came since by another way: the panel, a route, Topo.
        is Load.Failed -> now - skyAt < again(shown.failure) && graph.weather.known(cell) == null
    }
    if (same && current) return
    skyJob?.cancel()
    skyCell = cell
    skyAt = now
    graph.weather.known(cell)?.let { (place, observed) ->
        sky = Load.Ready(Glance(place, observed))
        return
    }
    // In the same square, what is shown stays while it is renewed.
    if (!same || shown !is Load.Ready) sky = Load.Busy
    skyJob = viewModelScope.launch {
        // Only where the map stays: passing over a region asks nothing.
        delay(1_200)
        attempt(12_000) { graph.weather.place(cell).let { Glance(it, graph.weather.now(it)) } }
            .onSuccess { sky = Load.Ready(it) }
            .onFailure { sky = Load.Failed(it.failure) }
    }
}

/** The weather of a point, or of what the map looks at. */
fun AppModel.openWeather(at: LatLon? = null) {
    val point = at ?: skyCell ?: map.center ?: fix.value?.position ?: return
    val cell = Forecasts.cell(point)
    if ((panel as? WeatherPanel)?.let { Forecasts.cell(it.at) } == cell) return
    val p = WeatherPanel(point)
    // What the map already shows is there at once.
    (sky as? Load.Ready)?.value?.takeIf { skyCell == cell }?.let {
        p.place = Load.Ready(it.place)
        p.now = Load.Ready(it.now)
    }
    push(p)
    loadWeather(p)
}

/** Asks for the weather of a panel; what it already shows stays until the new answer is there. */
fun AppModel.loadWeather(p: WeatherPanel) {
    p.job?.cancel()
    p.asked = System.currentTimeMillis()
    p.job = viewModelScope.launch {
        if (p.place !is Load.Ready) p.place = Load.Busy
        val place = attempt(12_000) { graph.weather.place(p.at) }.getOrElse {
            p.place = Load.Failed(it.failure)
            return@launch
        }
        p.place = Load.Ready(place)
        // Each part by itself: one that fails leaves the others.
        launch {
            part({ p.now }, { p.now = it }) { graph.weather.now(place) }
            // The map shows it too, if it had none for this square.
            lookAtSky()
        }
        launch { part({ p.hours }, { p.hours = it }) { graph.weather.hours(place) } }
        launch { part({ p.days }, { p.days = it }) { graph.weather.days(place) } }
    }
}

private suspend fun <T> part(shown: () -> Load<T>, show: (Load<T>) -> Unit, ask: suspend () -> T) {
    if (shown() !is Load.Ready) show(Load.Busy)
    attempt(12_000) { ask() }.onSuccess { show(Load.Ready(it)) }.onFailure { if (shown() !is Load.Ready) show(Load.Failed(it.failure)) }
}

/** When a way arrives, as its row says it. */
fun DirectionsPanel.arrival(route: Route, now: Instant = Instant.now()): Instant = route.arrival ?: when (val timing = timing) {
    is Timing.ArriveBy -> timing.at
    is Timing.DepartAt -> timing.at.plusSeconds(route.durationS.toLong())
    Timing.Now -> now.plusSeconds(route.durationS.toLong())
}

/** The weather where the way looked at ends, for when it gets there. Like its hills: without an answer, nothing is shown. */
internal fun AppModel.lookAhead(p: DirectionsPanel) {
    val route = p.route ?: return
    val end = route.geometry.lastOrNull() ?: return
    if (!graph.weather.available || !settings.value.weather) {
        p.skiesJob?.cancel()
        p.skies = null
        return
    }
    val at = p.arrival(route)
    val known = p.skies?.takeIf { Forecasts.cell(it.at) == Forecasts.cell(end) }
    if (known != null && Forecasts.expected(known.hours, known.days, at) != null) return
    if (known == null) p.skies = null
    p.skiesJob?.cancel()
    p.skiesJob = viewModelScope.launch {
        val place = attempt(12_000) { graph.weather.place(end) }.getOrNull() ?: return@launch
        val hours = attempt(12_000) { graph.weather.hours(place) }.getOrNull().orEmpty()
        // The days only when the hours do not reach the arrival.
        val days = if (Forecasts.hour(hours, at) == null) attempt(12_000) { graph.weather.days(place) }.getOrNull()?.days.orEmpty() else known?.days.orEmpty()
        if (hours.isNotEmpty() || days.isNotEmpty()) p.skies = Skies(place, end, hours, days)
    }
}
