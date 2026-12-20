package org.beyondmaps.wear

import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import org.beyondmaps.link.Link

/**
 * What the phone keeps for the watch has changed: Google Play services wake this service, the app open or not. It taps the
 * wrist at each new prompt, keeps the trip on the watch face, a touch away from its map, and has the tile drawn again
 * for new departures or another theme. Wear OS lets no app come forward by itself: the map opens from the watch face.
 */
class PhoneListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        val app = application as WatchApp
        // The buffer is freed when this returns.
        val changes = events.map { it.type to it.dataItem.freeze() }
        var board = false
        runBlocking {
            for ((type, item) in changes) {
                val path = item.uri.path ?: continue
                if (path == Link.BOARD || path == Link.LOOK) board = true
                if (type == DataEvent.TYPE_DELETED) {
                    app.phone.drop(path)
                    continue
                }
                app.phone.take(item)?.let { Buzz.play(this@PhoneListener, it) }
            }
            // A process just started knows only what changed: the rest of the trip is read after, so that the prompt that
            // woke it is felt.
            app.phone.ready()
        }
        val shown = app.phone.guidance.value
        if (app.phone.guiding() && shown != null) Ongoing.show(this, shown, app.phone.route.value?.to) else Ongoing.end(this)
        if (board) TileService.getUpdater(this).requestUpdate(BoardTile::class.java)
    }
}
