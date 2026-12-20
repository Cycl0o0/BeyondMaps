package org.beyondmaps.watch

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.link.Ask
import org.beyondmaps.link.Link

/**
 * What the watch asks the phone, even with the app closed: Google Play services wake this service for it. It answers
 * before returning, so that the app is not frozen halfway.
 */
class WatchListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val graph = (application as BeyondMapsApp).graph
        when (event.path) {
            Link.ASK_BOARD -> runBlocking(Dispatchers.Main) {
                withTimeoutOrNull(20_000) { graph.watch.board(Link.read(Ask.serializer(), event.data) ?: Ask()) }
            }
            Link.ASK_END -> runBlocking(Dispatchers.Main) { graph.conductor.end() }
        }
    }
}
