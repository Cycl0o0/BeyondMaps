package org.beyondmaps

import android.annotation.SuppressLint
import android.app.Application
import android.content.res.Configuration
import com.mapbox.common.MapboxOptions
import com.mapbox.common.TelemetryUtils
import kotlinx.coroutines.launch
import org.beyondmaps.data.Door
import org.beyondmaps.data.OwnKeys
import org.beyondmaps.widget.PositionWidget

class BeyondMapsApp : Application() {
    lateinit var graph: Graph
        private set

    // The switch is for Mapbox's own libraries, and it is also the only one there is.
    @SuppressLint("RestrictedApi")
    override fun onCreate() {
        super.onCreate()
        // The person's own keys take the place of the build's. A build that asks the services through a site takes none.
        val typed = if (BuildConfig.RELAY.isEmpty()) OwnKeys(getSharedPreferences(OwnKeys.FILE, MODE_PRIVATE)).all() else emptyMap()
        MapboxOptions.accessToken = typed[Door.Mapbox] ?: BuildConfig.MAPBOX_TOKEN
        // The map SDK would report its use and positions to Mapbox: nothing leaves but the questions asked.
        TelemetryUtils.setEventsCollectionState(false, null)
        graph = Graph(this, typed)
        // The trip on the wrist, when there is a watch with the app.
        graph.watch.start()
    }

    /** Night falls, or the language changes: the widget is the app's, and follows. */
    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (PositionWidget.placed) graph.scope.launch { PositionWidget.draw(this@BeyondMapsApp, graph, onlyNew = true) }
    }
}
