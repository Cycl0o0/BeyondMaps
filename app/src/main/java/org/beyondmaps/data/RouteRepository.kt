package org.beyondmaps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.core.Eta
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Route
import org.beyondmaps.core.Router
import org.beyondmaps.core.Span
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.folded
import org.beyondmaps.core.spans
import kotlin.math.abs

/**
 * Routes from every service that has some, the same way once with what each says of it; and, where one answer is enough
 * (a time on the home screen, a new way during a trip), from the first service that has one.
 */
class RouteRepository(
    private val mapbox: MapboxDirections,
    private val here: HereRouting,
    private val tomtom: TomTomRouting,
    private val esri: EsriRouting,
    private val valhalla: ValhallaRouting,
    private val transit: Transitous,
    private val words: () -> TransitWords,
) {
    /** Who is asked for a way: a router, or Valhalla asked for the quiet way by bike. */
    data class Source(val router: Router, val quiet: Boolean = false)

    /** The routes of the first service that has some: quick, and cheap. */
    suspend fun routes(request: RouteRequest): List<Route> {
        apart(request)
        val chain: List<suspend () -> List<Route>> = if (request.mode == TravelMode.Transit) listOf({ transit.plan(request) })
        else listOf({ mapbox.routes(request) }, { here.routes(request) }, { valhalla.routes(request) })
        var first: Throwable? = null
        for (ask in chain) {
            val answer = attempt(LIMIT_MS) { ask() }
            answer.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return arranged(it, request) }
            if (first == null || first.failure == Failure.NoKey) first = answer.exceptionOrNull() ?: ServiceException(Failure.NotFound, "route")
        }
        throw first ?: ServiceException(Failure.NotFound, "route")
    }

    /** What each service is asked for [request]: all those that go its way. */
    private fun sources(request: RouteRequest): List<Pair<Source, suspend () -> List<Route>>> = if (request.mode == TravelMode.Transit) listOf(
        Source(Router.Transitous) to { transit.plan(request) },
        Source(Router.Here) to { here.transit(request, words()) },
    ) else listOfNotNull(
        Source(Router.Mapbox) to { mapbox.routes(request) },
        Source(Router.Here) to { here.routes(request) },
        Source(Router.TomTom) to { tomtom.routes(request) },
        // Esri has no way by bike, and takes its roads to avoid only with those of its way of travelling.
        (Source(Router.Esri) to suspend { esri.routes(request) }).takeIf { request.mode != TravelMode.Cycle && request.avoid.isEmpty() },
        Source(Router.Valhalla) to { valhalla.routes(request) },
        // By bike, the way that keeps to cycle paths and small streets; asked once, as Valhalla is a community server.
        (Source(Router.Valhalla, quiet = true) to suspend { valhalla.routes(request.copy(quiet = true, alternatives = false)).take(1) })
            .takeIf { request.mode == TravelMode.Cycle && request.stops.size == 2 },
    )

    /**
     * Every service's routes for [request], as they come: each time the whole list, the same way once, with the route of the
     * service that goes first for it and what each says of it. The first answer waits a moment for the others, so that the
     * list does not change at once under the finger.
     */
    fun all(request: RouteRequest): Flow<List<Route>> = channelFlow {
        apart(request)
        val asks = sources(request)
        val done = Channel<Pair<Source, Result<List<Route>>>>(Channel.UNLIMITED)
        for ((source, ask) in asks) launch { done.send(source to attempt(LIMIT_MS) { ask() }) }
        val answers = LinkedHashMap<Source, List<Route>>()
        var failure: Throwable? = null
        var firstAt = 0L
        var told = false
        var left = asks.size
        while (left > 0) {
            val next = if (!told && answers.isNotEmpty()) withTimeoutOrNull((firstAt + GRACE_MS - System.currentTimeMillis()).coerceAtLeast(1)) { done.receive() }
            else done.receive()
            if (next == null) {
                send(merge(answers, request))
                told = true
                continue
            }
            left--
            val (source, answer) = next
            val routes = answer.getOrNull()
            if (!routes.isNullOrEmpty()) {
                answers[source] = routes
                if (firstAt == 0L) firstAt = System.currentTimeMillis()
                if (told) send(merge(answers, request))
            } else if (failure == null || failure.failure == Failure.NoKey) {
                failure = answer.exceptionOrNull() ?: ServiceException(Failure.NotFound, "route")
            }
        }
        if (!told) {
            if (answers.isEmpty()) throw failure ?: ServiceException(Failure.NotFound, "route")
            send(merge(answers, request))
        }
    }.flowOn(Dispatchers.Default)

    /** A drive with the price of its tolls, and the speed limits its own service did not know. */
    suspend fun complete(route: Route): Route {
        if (route.mode != TravelMode.Drive || (route.toll != null && route.limits.isNotEmpty())) return route
        val known = route.limits.sumOf { it.to - it.from }
        val needsLimits = known < (route.geometry.size - 1) * 0.97
        if (!route.hasToll && !needsLimits) return route
        val (toll, limits) = attempt(LIMIT_MS) { here.along(route.geometry) }.getOrNull() ?: return route
        val filled = if (!needsLimits) route.limits else fill(route, limits)
        return route.copy(toll = toll ?: route.toll, limits = filled)
    }

    /** The route's own limits, and HERE's where it has none. */
    private fun fill(route: Route, others: List<Span<Double>>): List<Span<Double>> {
        val values = arrayOfNulls<Double>(route.geometry.size - 1)
        for (s in others) for (i in s.from until s.to.coerceAtMost(values.size)) values[i] = s.value
        for (s in route.limits) for (i in s.from until s.to.coerceAtMost(values.size)) values[i] = s.value
        return spans(values.toList()).mapNotNull { s -> s.value?.let { Span(s.from, s.to, it) } }
    }

    companion object {
        const val LIMIT_MS = 14_000L
        /** How long the first answer waits for the others before it is shown. */
        private const val GRACE_MS = 700L
        /** At most so many ways: the services' alternatives mostly go the same way. */
        private const val MOST = 6

        /** The order the services' routes go first in: Mapbox's carries the traffic, and the guidance of its SDK. */
        private val ORDER = listOf(Router.Transitous, Router.Mapbox, Router.Here, Router.TomTom, Router.Esri, Router.Valhalla)

        private fun apart(request: RouteRequest) {
            if (Geodesy.quick(request.origin, request.destination) < 5 && request.stops.size == 2) throw ServiceException(Failure.NotFound, "route", "same point")
        }

        /** The quickest first; for public transport, the one there first, or that leaves the latest to be there by a time. */
        private fun arranged(found: List<Route>, request: RouteRequest): List<Route> = when {
            request.mode != TravelMode.Transit -> found.sortedBy { it.durationS }
            request.timing is Timing.ArriveBy -> found.sortedByDescending { it.departure }
            else -> found.sortedWith(compareBy<Route> { it.arrival }.thenByDescending { it.departure })
        }

        /**
         * The routes of all [answers] as one list: the same way once, as the service that goes first gives it, with how long
         * and how far each service that gives it says it is. By bike, the quiet way comes after, at the pace of the
         * quickest, when it is not one of the others and not much longer; when it is one of them, that one is the quiet way.
         */
        fun merge(answers: Map<Source, List<Route>>, request: RouteRequest): List<Route> {
            val ways = ArrayList<Route>()
            val quiet = ArrayList<Route>()
            for ((source, routes) in answers.entries.sortedBy { ORDER.indexOf(it.key.router) }) {
                if (source.quiet) {
                    quiet += routes
                    continue
                }
                for (r in routes) {
                    val i = ways.indexOfFirst { same(it, r) }
                    if (i < 0) ways += r.copy(said = listOf(Eta(r.router, r.durationS, r.distanceM)))
                    else if (ways[i].said.none { it.router == r.router }) ways[i] = ways[i].copy(said = ways[i].said + Eta(r.router, r.durationS, r.distanceM))
                }
            }
            val sorted = arranged(ways, request).take(MOST).toMutableList()
            val quickest = sorted.minByOrNull { it.durationS }
            for (q in quiet) {
                val i = sorted.indexOfFirst { same(it, q) }
                if (i >= 0) {
                    sorted[i] = sorted[i].copy(quiet = true)
                    continue
                }
                // Valhalla rides faster than the others: at the pace of the quickest, the two can be compared.
                val way = if (quickest == null) q else q.copy(durationS = q.distanceM * quickest.durationS / quickest.distanceM.coerceAtLeast(1.0))
                if (quickest == null || way.durationS <= quickest.durationS * 1.4 + 300) sorted += way.copy(quiet = true, said = listOf(Eta(way.router, way.durationS, way.distanceM)))
            }
            return sorted
        }

        /**
         * Whether two routes go the same way: by public transport, the same rides at about the same times; else, of about the
         * same length, each along the other nearly all the way.
         */
        fun same(a: Route, b: Route): Boolean {
            if (a.mode != b.mode) return false
            if (a.mode == TravelMode.Transit) {
                val rides = { r: Route -> r.legs.filter { !it.isWalk }.map { it.line?.folded()?.replace(" ", "") } }
                val departs = (a.departure?.epochSecond ?: 0) - (b.departure?.epochSecond ?: 0)
                val arrives = (a.arrival?.epochSecond ?: 0) - (b.arrival?.epochSecond ?: 0)
                return rides(a) == rides(b) && abs(departs) <= 180 && abs(arrives) <= 300
            }
            if (abs(a.distanceM - b.distanceM) > maxOf(300.0, 0.15 * maxOf(a.distanceM, b.distanceM))) return false
            return along(a.geometry, b.geometry) > 0.8 && along(b.geometry, a.geometry) > 0.8
        }

        /**
         * How much of [way] runs along [line], within 30 m: 1 when they are the same way. Both run the same way, so each point
         * is looked for first a little after the last one found; it gives up once too much of [way] is elsewhere.
         */
        internal fun along(way: List<LatLon>, line: List<LatLon>): Double {
            if (line.size < 2 || way.isEmpty()) return 0.0
            val points = way.indices.step(maxOf(1, way.size / 120)).map { way[it] }
            val allowed = points.size / 4
            var missed = 0
            var cursor = 1
            for (p in points) {
                val near = (maxOf(1, cursor - 20)..minOf(line.lastIndex, cursor + 80)).firstOrNull { Geodesy.project(p, line[it - 1], line[it]).second < 30 }
                    ?: (1..line.lastIndex).firstOrNull { Geodesy.project(p, line[it - 1], line[it]).second < 30 }
                if (near != null) cursor = near else if (++missed > allowed) return 0.0
            }
            return 1 - missed.toDouble() / points.size
        }
    }
}
