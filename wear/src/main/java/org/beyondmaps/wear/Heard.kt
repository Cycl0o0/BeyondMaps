package org.beyondmaps.wear

import org.beyondmaps.link.Turn
import org.beyondmaps.link.WatchGuidance
import kotlin.math.abs

/** The prompts of [trip] the wrist has felt: the phone has said [said] of them. */
data class Heard(val trip: Long, val said: Int) {
    /**
     * The turn to tap the wrist for on [g], when it carries a prompt not felt yet, and what is felt after it. Quiet, what
     * the phone said before the watch heard it is felt without a tap; so is a prompt that reaches a watch come back in
     * reach long after: the tap is for the turn ahead, not one passed.
     */
    fun next(g: WatchGuidance, quiet: Boolean, now: Long): Pair<Turn?, Heard> {
        val base = if (g.trip != trip) Heard(g.trip, if (quiet) g.said else 0) else this
        if (g.said <= base.said) return null to base
        val fresh = !quiet && abs(now - g.made) < FRESH_MS
        return (if (fresh) g.turn else null) to Heard(g.trip, g.said)
    }

    companion object {
        const val FRESH_MS = 15_000L
    }
}
