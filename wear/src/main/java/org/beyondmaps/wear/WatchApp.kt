package org.beyondmaps.wear

import android.annotation.SuppressLint
import android.app.Application
import android.util.Log
import androidx.wear.phone.interactions.notifications.BridgingConfig
import androidx.wear.phone.interactions.notifications.BridgingManager
import com.mapbox.common.MapboxOptions
import com.mapbox.common.TelemetryUtils
import org.beyondmaps.link.Link

class WatchApp : Application() {
    /** What the phone has said, for the app, its tile and its services alike. */
    lateinit var phone: Phone
        private set

    @SuppressLint("RestrictedApi")
    override fun onCreate() {
        super.onCreate()
        // The build's token; without one, the one the phone sent.
        MapboxOptions.accessToken = BuildConfig.MAPBOX_TOKEN.ifEmpty { getSharedPreferences(Phone.FILE, MODE_PRIVATE).getString(Phone.TOKEN, null).orEmpty() }
        // As on the phone: nothing leaves but the questions asked.
        TelemetryUtils.setEventsCollectionState(false, null)
        phone = Phone(this)
        // The phone's guidance notification stays on the phone: the watch shows the trip itself. Its other notifications come.
        try {
            BridgingManager.fromContext(this).setConfig(BridgingConfig.Builder(this, true).addExcludedTag(Link.BRIDGE_TAG).build())
        } catch (e: Exception) {
            Log.w("Watch", "bridging: $e")
        }
    }
}
