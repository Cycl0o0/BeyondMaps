package org.beyondmaps.ui

import android.appwidget.AppWidgetManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Role
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.live.Accounts
import org.beyondmaps.live.Goal
import org.beyondmaps.live.Invitation
import org.beyondmaps.live.PositionService
import org.beyondmaps.live.Share
import org.beyondmaps.widget.PositionWidget
import java.time.Instant

// The live position: who it is handed to, and where it stays in sight. The part of AppModel that deals with it.

/** How long a share lasts: some time, until a place is reached, or until it is stopped. */
sealed interface Span {
    data class For(val minutes: Int) : Span
    data class Until(val goal: Goal) : Span
    data object Open : Span
}

fun AppModel.openShares() {
    if (guidance.value != null || panel is SharePanel) return
    push(SharePanel())
}

/** The places a share can last until: where the trip goes, home and work when one is not there. */
fun AppModel.goals(): List<Goal> {
    val here = fix.value?.position
    val trip = guidance.value?.takeIf { !it.preview && it.phase != Phase.Arrived }?.let { g -> g.route.geometry.lastOrNull()?.let { Goal(g.to, it) } }
    return listOfNotNull(trip) + graph.saved.items.value.filter { it.role == Role.Home || it.role == Role.Work }.sortedBy { it.role }
        .filter { p -> (here == null || Geodesy.quick(here, p.position) > 250) && (trip == null || Geodesy.quick(trip.at, p.position) > 120) }.map { Goal(it.name, it.position) }
}

/** Links the phone to the person's own site, at the address they typed. What went wrong is said in the panel. */
fun AppModel.linkSite(p: SharePanel, site: String, password: String) {
    if (p.busy || password.isEmpty()) return
    val server = Accounts.address(site) ?: return run { p.failure = Failure.NotFound }
    // The site that asks the services in the app's place is open to all, and holds no one's account.
    if (graph.doors?.at(server) == true) return run { p.failure = Failure.NotFound }
    p.busy = true
    p.failure = null
    viewModelScope.launch {
        attempt(40_000) { graph.accounts.link(server, password) }.onFailure { p.failure = it.failure }
        p.busy = false
    }
}

/** Takes an invitation from what was copied. */
fun AppModel.pasteInvitation(p: SharePanel) {
    val text = graph.context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(graph.context)?.toString().orEmpty()
    accept(p, text)
}

fun AppModel.accept(p: SharePanel, text: String) {
    val invitation = Invitation.parse(text) ?: return run { message = graph.context.getString(R.string.invitation_unknown) }
    if (p.busy) return
    p.busy = true
    p.failure = null
    viewModelScope.launch {
        attempt(20_000) { graph.accounts.accept(invitation) }.onFailure { p.failure = it.failure }
        p.busy = false
    }
}

fun AppModel.unlink() {
    viewModelScope.launch {
        graph.shares.stopAll()
        graph.accounts.leave()
    }
}

/** Starts a share and returns it; null when it could not be, and the panel says why. */
fun AppModel.share(p: SharePanel, span: Span, label: String, then: (Share) -> Unit) {
    if (p.busy) return
    p.busy = true
    p.failure = null
    viewModelScope.launch {
        attempt(20_000) { graph.shares.start((span as? Span.For)?.let { System.currentTimeMillis() + it.minutes * 60_000L }, (span as? Span.Until)?.goal, label) }
            .onSuccess {
                PositionService.follow(graph.context)
                graph.presence.refresh()
                then(it)
            }
            .onFailure { p.failure = it.failure }
        p.busy = false
    }
}

fun AppModel.stopShare(s: Share) {
    viewModelScope.launch { graph.shares.stop(s.id) }
}

/** The message that goes with a link. */
fun AppModel.invite(s: Share): Intent {
    val c = graph.context
    val text = when {
        s.goal != null -> c.getString(R.string.share_text_goal, s.goal.name)
        s.until != null -> c.getString(R.string.share_text_until, graph.format.time(Instant.ofEpochMilli(s.until)))
        else -> c.getString(R.string.share_text)
    }
    return Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$text\n${s.link}"), c.getString(R.string.share_live))
}

/** When one arrives, and the trip to follow on the way there when the phone is linked: it ends at the destination. */
fun AppModel.sendTrip(g: Guidance, open: (Intent) -> Unit) {
    val to = g.route.geometry.lastOrNull()
    if (graph.accounts.state.value == null || to == null) return open(shareArrival(g))
    viewModelScope.launch {
        val running = graph.shares.running.firstOrNull { it.goal?.at?.let { at -> Geodesy.quick(at, to) < 60 } == true }
        val s = running ?: attempt(8_000) { graph.shares.start(null, Goal(g.to, to), trip = true) }.getOrNull()
        if (s == null) return@launch open(shareArrival(g))
        PositionService.follow(graph.context)
        val text = graph.context.getString(R.string.share_arrival_text, graph.format.time(g.arrival), g.to)
        open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$text\n${s.link}"), graph.context.getString(R.string.share_arrival)))
    }
}

/** The position in the status bar, or out of it. */
fun AppModel.setLive(on: Boolean) {
    graph.settings.change { it.copy(live = on) }
    PositionService.follow(graph.context)
    if (on) graph.presence.refresh()
}

/** Asks the launcher to place the widget; false when it does not take any. */
fun AppModel.addWidget(): Boolean {
    val manager = AppWidgetManager.getInstance(graph.context)
    return manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(ComponentName(graph.context, PositionWidget::class.java), null, null)
}

/** The app is in front: the places of the phone and of the web come together, and the list of widgets gets its picture. */
fun AppModel.comeForward() {
    viewModelScope.launch { graph.vault.sync() }
    watchBrowsers()
    viewModelScope.launch {
        // Once the map is drawn: this is not urgent.
        delay(8_000)
        PositionWidget.present(graph.context, graph)
    }
}

/** The person's page on the web shows this phone, or no longer does. */
fun AppModel.showOnWeb(on: Boolean) {
    graph.settings.change { it.copy(onWeb = on) }
    viewModelScope.launch {
        val failed = attempt(30_000) { graph.vault.showPhone(on) }.exceptionOrNull()?.failure
        if (failed != null) {
            graph.settings.change { it.copy(onWeb = !on) }
            message = graph.words.failure(failed)
        }
        PositionService.follow(graph.context)
    }
}
