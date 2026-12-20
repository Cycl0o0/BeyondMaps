package org.beyondmaps.wear

import androidx.concurrent.futures.SuspendToFutureAdapter
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The next departures of the stop nearest the phone, in a tile, as in the phone's widget ([BoardLayout]). The phone asks
 * Transitous when the tile is looked at and its board has aged; the minutes count down by themselves.
 */
class BoardTile : TileService() {
    private val phone get() = (application as WatchApp).phone
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val drawn by lazy { BoardLayout(this) }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        SuspendToFutureAdapter.launchFuture(Dispatchers.Main) {
            phone.ready()
            val board = phone.board.value
            val now = System.currentTimeMillis()
            val refresh = requestParams.currentState?.lastClickableId == BoardLayout.REFRESH
            val age = board?.let { now - it.made } ?: Long.MAX_VALUE
            // The tile is drawn again when the phone answers, the touch still the last one: a board just come is not asked again.
            val asking = when {
                refresh && age > 15_000 -> phone.askBoard(force = true)
                age > Departures.STALE_MS -> phone.askBoard()
                else -> false
            }
            drawn.tile(board, now, asking, requestParams.deviceConfiguration)
        }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        SuspendToFutureAdapter.launchFuture(Dispatchers.Main) { drawn.resources() }

    /** Looked at, with a board that has aged: the phone is asked, and the tile is drawn again when it answers. */
    override fun onTileEnterEvent(requestParams: EventBuilders.TileEnterEvent) = looked()

    override fun onRecentInteractionEventsAsync(events: List<EventBuilders.TileInteractionEvent>): ListenableFuture<Void?> =
        SuspendToFutureAdapter.launchFuture(Dispatchers.Main) {
            if (events.any { it.eventType == EventBuilders.TileInteractionEvent.ENTER }) looked()
            null
        }

    private fun looked() {
        scope.launch {
            phone.ready()
            val board = phone.board.value
            if (board == null || System.currentTimeMillis() - board.made > Departures.STALE_MS) phone.askBoard()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
