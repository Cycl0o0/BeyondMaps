package org.beyondmaps.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import org.beyondmaps.link.Link

/**
 * The map on the wrist. On a trip the phone guides, the next turn over the map, and the trip stays on screen when the watch
 * dims; without one, the map around and the watch face when it dims.
 */
class MainActivity : ComponentActivity() {
    private val phone get() = (application as WatchApp).phone

    /** The dimmed screen, null when lit. */
    private val ambient = mutableStateOf<Dimmed?>(null)

    /** How the dimmed screen is drawn: [shift] moves it a little each minute, where the screen could keep a trace. */
    data class Dimmed(val burnIn: Boolean, val lowBit: Boolean, val shift: Int = 0)

    private val dimming = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            ambient.value = Dimmed(ambientDetails.burnInProtectionRequired, ambientDetails.deviceHasLowBitAmbient)
            // Without a trip, the watch face is what a dimmed watch shows.
            if (!phone.guiding()) moveTaskToBack(true)
        }

        override fun onUpdateAmbient() {
            ambient.value = ambient.value?.let { it.copy(shift = (it.shift + 1) % 4) }
        }

        override fun onExitAmbient() {
            ambient.value = null
        }
    }

    private val observer by lazy { AmbientLifecycleObserver(this, dimming) }

    /** The map, once made: kept to remember where it was left. */
    internal var map: WatchMap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The lab, over adb (`--ez awake true`): the screen stays on, for the app to be tried on a watch left on the desk.
        if (BuildConfig.DEBUG && intent.getBooleanExtra("awake", false)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lifecycle.addObserver(observer)
        lifecycleScope.launch { phone.ready() }
        setContent {
            WatchScreen(
                phone = phone,
                ambient = ambient.value,
                onMap = { map = it },
                onEnd = { lifecycleScope.launch { phone.ask(Link.ASK_END) } },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        if (!observer.isAmbient) ambient.value = null
    }

    override fun onStop() {
        map?.keep()
        super.onStop()
    }
}

/** The location of the watch, or of the phone it is paired with: Wear OS takes the cheaper. */
@SuppressLint("MissingPermission")
fun locations(context: Context): Flow<Location> = callbackFlow {
    val client = LocationServices.getFusedLocationProviderClient(context)
    val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { trySend(it) }
        }
    }
    client.lastLocation.addOnSuccessListener { it?.let { last -> trySend(last) } }
    client.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000).setMinUpdateIntervalMillis(1_000).build(), callback, Looper.getMainLooper())
    awaitClose { client.removeLocationUpdates(callback) }
}

fun located(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** The location, and the notifications that keep a trip on the watch face. */
val asked: Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

/** After two refusals Android no longer asks: its settings of the app are where to allow. */
fun settingsOf(context: Context) = context.startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
)
