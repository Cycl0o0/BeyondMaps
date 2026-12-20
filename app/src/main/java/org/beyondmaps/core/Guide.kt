package org.beyondmaps.core

/** Where the person is on a route. */
data class Progress(
    /** The step being travelled; its end is the next maneuver. */
    val step: Int,
    val toNextM: Double,
    val remainingM: Double,
    val remainingS: Double,
    /** Meters covered along the route. */
    val alongM: Double,
    /** The position on the route nearest to the person, and the direction of the route there. */
    val snapped: LatLon,
    val bearing: Double,
    /** The point of the line just before [snapped]. */
    val index: Int,
    val offRouteM: Double,
    val offRoute: Boolean,
)

sealed interface GuideEvent {
    data class Say(val text: String) : GuideEvent

    /** The person has left the route (once each time). */
    data object OffRoute : GuideEvent
    data object Arrived : GuideEvent
}

/** The sentences [Guide] makes itself, for routes without spoken instructions. */
interface GuideWords {
    fun inDistance(meters: Double, instruction: String): String
    fun getOffSoon(stop: String): String
    val arrived: String
}

/**
 * Guidance along one route, from positions alone: for the routes the Navigation SDK does not drive, such as Valhalla's,
 * HERE's and public transport.
 */
class Guide(val route: Route, private val words: GuideWords) {
    private val line = route.geometry
    private val along = DoubleArray(line.size)
    private val stepStart: DoubleArray
    private val generated = route.steps.all { it.prompts.isEmpty() }
    private val prompts: List<List<Prompt>>
    private val said = HashSet<Pair<Int, Int>>()
    private var progressM = 0.0
    private var strayFixes = 0
    private var offRoute = false
    private var arrived = false

    init {
        for (i in 1 until line.size) along[i] = along[i - 1] + Geodesy.quick(line[i - 1], line[i])
        // Each step starts where its maneuver falls on the route, in order.
        var previous = 0.0
        stepStart = DoubleArray(route.steps.size) { i ->
            if (i > 0) previous = maxOf(previous, locate(route.steps[i].at, previous, ahead = true).at)
            previous
        }
        prompts = route.steps.indices.map(::promptsOf)
    }

    val totalM: Double get() = along.lastOrNull() ?: 0.0

    private fun stepEnd(step: Int) = stepStart.getOrElse(step + 1) { totalM }

    private fun promptsOf(i: Int): List<Prompt> {
        val step = route.steps[i]
        if (!generated) return step.prompts
        val length = stepEnd(i) - stepStart[i]
        val out = ArrayList<Prompt>()
        // When a step starts: the first one, and each part of a public transport trip.
        if (i == 0 || route.legs.isNotEmpty()) out += Prompt(length, step.instruction)
        val next = route.steps.getOrNull(i + 1) ?: return out
        route.legs.getOrNull(i)?.takeIf { !it.isWalk }?.let { ride ->
            out += Prompt(minOf(length / 2, 400.0), words.getOffSoon(ride.to.name))
            return out
        }
        val distances = when (route.mode) {
            TravelMode.Drive -> listOf(1000.0, 300.0, 40.0)
            TravelMode.Cycle -> listOf(200.0, 30.0)
            else -> listOf(100.0, 15.0)
        }
        distances.forEachIndexed { k, d ->
            if (k == distances.lastIndex) out += Prompt(d, next.instruction)
            else if (d < length - 20) out += Prompt(d, words.inDistance(d, next.instruction))
        }
        return out
    }

    private class Match(val at: Double, val off: Double, val index: Int, val t: Double)

    /** Where [p] lies on the route, preferring what is ahead of [from]: a route may pass the same street twice. */
    private fun locate(p: LatLon, from: Double, ahead: Boolean): Match {
        if (line.size < 2) return Match(0.0, line.firstOrNull()?.let { Geodesy.quick(it, p) } ?: 0.0, 0, 0.0)
        var best = Match(0.0, Double.MAX_VALUE, 0, 0.0)
        var bestScore = Double.MAX_VALUE
        for (i in 0 until line.size - 1) {
            val (t, d) = Geodesy.project(p, line[i], line[i + 1])
            val at = along[i] + t * (along[i + 1] - along[i])
            val behind = if (ahead) at < from - 1 else at < from - BACKTRACK_M
            if (ahead && behind) continue
            val score = d + if (behind) BACKTRACK_PENALTY_M else 0.0
            if (score < bestScore) {
                bestScore = score
                best = Match(at, d, i, t)
            }
        }
        return best
    }

    private fun progressAt(at: Double, match: Match?): Progress {
        val step = stepStart.indexOfLast { it <= at + 1 }.coerceAtLeast(0)
        val toNext = (stepEnd(step) - at).coerceAtLeast(0.0)
        val length = (stepEnd(step) - stepStart.getOrElse(step) { 0.0 }).coerceAtLeast(1.0)
        val current = (route.steps.getOrNull(step)?.durationS ?: 0.0) * (toNext / length).coerceAtMost(1.0)
        val index = match?.index ?: along.indexOfLast { it <= at }.coerceIn(0, (line.size - 2).coerceAtLeast(0))
        val next = line.getOrElse(index + 1) { line.last() }
        return Progress(
            step = step,
            toNextM = toNext,
            remainingM = (totalM - at).coerceAtLeast(0.0),
            remainingS = current + route.steps.drop(step + 1).sumOf { it.durationS },
            alongM = at,
            snapped = match?.let { Geodesy.between(line[index], next, it.t) } ?: line[index],
            bearing = Geodesy.bearing(line[index], next),
            index = index,
            offRouteM = match?.off ?: 0.0,
            offRoute = offRoute,
        )
    }

    /** Before the first position. */
    fun start(): Progress = progressAt(0.0, null)

    fun update(position: LatLon, accuracyM: Double?): Pair<Progress, List<GuideEvent>> {
        val events = ArrayList<GuideEvent>()
        val match = locate(position, progressM, ahead = false)
        val driving = route.mode == TravelMode.Drive
        val limit = maxOf(if (driving) 50.0 else 35.0, 1.5 * (accuracyM ?: 0.0))
        if (match.off > limit) {
            strayFixes++
            if (strayFixes >= STRAY_FIXES && !offRoute) {
                offRoute = true
                events += GuideEvent.OffRoute
            }
            return progressAt(progressM, null).copy(offRouteM = match.off, offRoute = offRoute) to events
        }
        strayFixes = 0
        offRoute = false
        progressM = maxOf(match.at, progressM - BACKTRACK_M, 0.0)
        val progress = progressAt(progressM, match)

        // When several instructions were reached at once, only the latest is said.
        val reached = prompts.getOrNull(progress.step).orEmpty().withIndex()
            .filter { (k, p) -> progress.toNextM <= p.beforeM + 5 && (progress.step to k) !in said }
        reached.lastOrNull()?.let { events += GuideEvent.Say(it.value.text) }
        reached.forEach { said += progress.step to it.index }

        val near = if (driving) 40.0 else 20.0
        if (!arrived && (progress.remainingM < near || line.lastOrNull()?.let { Geodesy.quick(it, position) < near } == true)) {
            arrived = true
            if (generated) events += GuideEvent.Say(words.arrived)
            events += GuideEvent.Arrived
        }
        return progress to events
    }

    private companion object {
        /** Positions this far behind the progress already made are unlikely to be the right match. */
        const val BACKTRACK_M = 30.0
        const val BACKTRACK_PENALTY_M = 100.0
        const val STRAY_FIXES = 3
    }
}
