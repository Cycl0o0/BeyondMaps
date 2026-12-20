package org.beyondmaps.ui

import android.content.ClipboardManager
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.data.Recent
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.live.Joining
import org.beyondmaps.live.PairCode
import org.beyondmaps.live.Paired
import org.beyondmaps.live.Sending

// A browser linked to this phone: reading its code, and taking what it sends. The part of AppModel that deals with it.

/** How often the linked browsers are asked what they sent, while the app is looked at. */
private const val WATCH_MS = 15_000L

/** How often the site is asked whether the browser has heard the digits, while they are on the screen. */
private const val HEAR_MS = 2_000L

fun AppModel.openPairings() {
    if (guidance.value != null || panel is PairPanel) return
    push(PairPanel())
}

fun AppModel.scanCode() = push(PairPanel(PairStep.Scan))

/** The digits of a pairing the browser has not finished, again. */
fun AppModel.showDigits(with: Paired) = push(PairPanel(PairStep.Digits(with.id)))

/** What the camera read, or what was pasted. A code is asked about before anything is done with it. */
fun AppModel.readCode(p: PairPanel, text: String) {
    // The camera may tell the same code several times over.
    if (panel !== p) return
    val code = PairCode.parse(text) ?: return run { p.said = R.string.pair_not_a_code }
    val next = PairPanel(PairStep.Confirm(code))
    if (p.step == PairStep.Scan) replace(next) else push(next)
}

fun AppModel.pasteCode(p: PairPanel) {
    val text = graph.context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(graph.context)?.toString().orEmpty()
    readCode(p, text)
}

/** Back to the browsers, with what there is to say. */
private fun AppModel.leave(p: PairPanel, said: Int) {
    if (panel !== p) return
    back()
    (panel as? PairPanel)?.said = said
}

/** The person has said yes: this phone's half goes to the site, and its digits come on the screen. */
fun AppModel.link(p: PairPanel, code: PairCode) {
    if (p.busy) return
    p.busy = true
    p.said = null
    viewModelScope.launch {
        val joined = attempt(20_000) { graph.pairings.join(code) }
        p.busy = false
        when (val how = joined.getOrNull()) {
            is Joining.Done -> if (panel === p) replace(PairPanel(PairStep.Digits(how.with.id)))
            Joining.Taken -> leave(p, R.string.pair_taken)
            Joining.Gone -> leave(p, R.string.pair_gone)
            null -> p.said = joined.exceptionOrNull()?.let { Words.failureText(it.failure) }
        }
    }
}

/** The digits are on the screen: the site is asked until the browser has heard them, or has given up. */
suspend fun AppModel.awaitBrowser(p: PairPanel, id: String) {
    while (true) {
        val with = graph.pairings.items.value.firstOrNull { it.id == id } ?: return leave(p, R.string.pair_refused)
        if (with.browser != null) {
            if (panel === p) back()
            message = graph.context.getString(R.string.linked_to, with.browser.ifEmpty { graph.context.getString(R.string.pair_browser_unnamed) })
            return
        }
        delay(HEAR_MS)
        receive(id)
    }
}

/** The person gives up a pairing whose digits were on the screen. */
fun AppModel.cancelPairing(p: PairPanel, with: Paired?) {
    if (panel === p) back()
    if (with != null) unpair(with)
}

fun AppModel.unpair(with: Paired) {
    viewModelScope.launch { graph.pairings.unpair(with) }
}

/** While the app is looked at, the linked browsers are asked now and then what they sent: nothing is pushed to a phone. */
internal fun AppModel.watchBrowsers() {
    browsers?.cancel()
    browsers = viewModelScope.launch {
        while (onScreen) {
            receive()
            delay(WATCH_MS)
        }
    }
}

/**
 * Asks the linked browsers, or [only] one, what they sent, and opens it. Never over a trip: it waits at the site until
 * the trip is over. Of several things, the last one sent is opened, and the others are found with the recent searches.
 */
internal suspend fun AppModel.receive(only: String? = null) {
    val got = graph.pairings.look(only)
    if (got.isEmpty() || guidance.value != null) return
    val last = got.maxBy { it.at }
    for (r in got) {
        if (r === last) continue
        val to = when (val s = r.sending) {
            is Sending.Place -> s
            is Sending.Way -> s.to
        }
        graph.recents.add(Recent(to.name, to.at))
    }
    when (val s = last.sending) {
        is Sending.Place -> dropPin(s.at, s.name)
        is Sending.Way -> {
            val p = DirectionsPanel(listOf(s.from?.let { RouteStop(it.name, it.at) } ?: RouteStop(null, null), RouteStop(s.to.name, s.to.at)), s.mode)
            push(p)
            compute(p)
        }
    }
    graph.pairings.took(got)
    message = graph.context.getString(R.string.pair_received, last.from.browser?.ifEmpty { null } ?: graph.context.getString(R.string.pair_browser_unnamed))
}
