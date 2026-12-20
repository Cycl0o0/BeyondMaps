package org.beyondmaps.map

import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Route
import org.beyondmaps.core.TravelMode
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.location.Fix

/** The ends of a route and the stops on it; true for the ends. */
fun Route.ends(): List<Pair<LatLon, Boolean>> {
    val rides = legs.filter { !it.isWalk }
    val stops = rides.flatMap { listOf(it.from.position, it.to.position) } + steps.filter { it.maneuver.type == "arrive" && it.maneuver.modifier == "stop" }.map { it.at }
    return stops.map { it to false } + listOf(geometry.first() to true, geometry.last() to true)
}

/** Draws a trip under way, the same on the phone and in the car. [begins]: it was not shown yet. */
fun MapController.draw(g: Guidance, fix: Fix?, begins: Boolean) {
    val p = g.progress
    position(if (p.offRoute) fix?.position ?: p.snapped else p.snapped, if (p.offRoute) fix?.course else p.bearing, 0.0, 950)
    if (begins) {
        guide(true)
        setPins(emptyList())
        setEnds(g.route.ends().let { all -> all.filterIndexed { i, _ -> i != all.lastIndex - 1 } })
        follow(Following.Guidance)
    }
    setRoutes(listOf(g.route), 0, p.alongM)
    setTurn(if (g.phase == Phase.OnRoute && g.route.legs.isEmpty() && g.next != null && g.next.maneuver.type != "arrive") g.route.geometry else null, p.alongM + p.toNextM)
    val fast = (g.speed ?: 0.0) > 22
    guidanceZoom(
        when {
            g.route.mode == TravelMode.Walk -> 17.6
            g.route.mode == TravelMode.Cycle -> 17.0
            p.toNextM < 180 -> 17.3
            fast && p.toNextM > 1_500 -> 14.8
            p.toNextM > 900 -> 15.6
            else -> 16.5
        },
    )
}
