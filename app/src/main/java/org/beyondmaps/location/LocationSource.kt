package org.beyondmaps.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.view.Surface
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import kotlin.math.abs

/** A position of the phone, with what it knows about it. */
data class Fix(
    val position: LatLon,
    val accuracyM: Double?,
    val speed: Double?,
    /** Direction of travel, known only while moving. */
    val course: Double?,
    val altitudeM: Double?,
    val altitudeAccuracyM: Double?,
    val provider: String,
    /** Milliseconds since the phone started, for ages. */
    val elapsedMs: Long,
) {
    /** Good enough to say which street it is on. */
    val precise: Boolean get() = (accuracyM ?: 1_000.0) <= 60
}

enum class Permission { None, Approximate, Precise }

/**
 * Where the phone is, from Android's fused provider, and which way it points. Listens only while someone needs it: the
 * app on screen, or a trip being guided.
 */
class LocationSource(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val _fix = MutableStateFlow<Fix?>(null)
    private val _heading = MutableStateFlow<Double?>(null)
    private val _permission = MutableStateFlow(readPermission())
    private val users = HashSet<String>()
    private var listening = false

    /** The last position received, kept while nothing listens. */
    val fix: StateFlow<Fix?> = _fix.asStateFlow()

    /** Degrees from north that the top of the screen points to. */
    val heading: StateFlow<Double?> = _heading.asStateFlow()
    val permission: StateFlow<Permission> = _permission.asStateFlow()
    val enabled: Boolean get() = manager.isLocationEnabled

    /** What is granted now, which may have changed while nothing listened. */
    fun granted(): Permission = readPermission()

    /** The position may be read with the app closed. */
    val always: Boolean get() = has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun has(name: String) = ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED

    private fun readPermission(): Permission {
        fun granted(name: String) = has(name)
        return when {
            granted(Manifest.permission.ACCESS_FINE_LOCATION) -> Permission.Precise
            granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> Permission.Approximate
            else -> Permission.None
        }
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = accept(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    /** For the lab, which makes positions up: what it lets through. */
    internal var sift: ((Location) -> Boolean)? = null

    fun accept(location: Location) {
        if (sift?.invoke(location) == false) return
        // Two listeners may hear the same positions, one later than the other.
        if (location.elapsedRealtimeNanos / 1_000_000 < (_fix.value?.elapsedMs ?: 0)) return
        _fix.value = Fix(
            position = LatLon.of(location.latitude, location.longitude) ?: return,
            accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            speed = if (location.hasSpeed()) location.speed.toDouble() else null,
            course = if (location.hasBearing() && (!location.hasSpeed() || location.speed > 0.8f)) location.bearing.toDouble() else null,
            altitudeM = if (location.hasMslAltitude()) location.mslAltitudeMeters else if (location.hasAltitude()) location.altitude else null,
            altitudeAccuracyM = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters.toDouble() else null,
            provider = location.provider ?: "fused",
            elapsedMs = location.elapsedRealtimeNanos / 1_000_000,
        )
    }

    /** Takes the last position Android knows, when nothing has been heard yet. */
    @SuppressLint("MissingPermission")
    fun recall() {
        if (readPermission() == Permission.None) return
        listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { manager.hasProvider(it) }.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.elapsedRealtimeNanos }?.let(::accept)
    }

    /** Someone needs the position; [user] names who, so that one leaving does not cut the others. */
    @Synchronized
    fun start(user: String) {
        users += user
        refresh()
    }

    @Synchronized
    fun stop(user: String) {
        users -= user
        if (users.isEmpty()) end()
    }

    /** After the person answered a permission question, or came back from the system's settings. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun refresh() {
        val permission = readPermission()
        val changed = permission != _permission.value
        _permission.value = permission
        if (permission == Permission.None || users.isEmpty()) return end()
        if (listening && !changed) return
        end()
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { manager.hasProvider(it) } ?: return
        val request = LocationRequest.Builder(1_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).setMinUpdateIntervalMillis(500).build()
        manager.requestLocationUpdates(provider, request, ContextCompat.getMainExecutor(context), listener)
        if (_fix.value == null) manager.getLastKnownLocation(provider)?.let(::accept)
        sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sensors.registerListener(compass, it, SensorManager.SENSOR_DELAY_UI) }
        listening = true
    }

    private fun end() {
        if (!listening) return
        listening = false
        manager.removeUpdates(listener)
        sensors.unregisterListener(compass)
    }

    private val compass = object : SensorEventListener {
        private val matrix = FloatArray(9)
        private val turned = FloatArray(9)
        private val angles = FloatArray(3)
        private var smooth: Double? = null

        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(matrix, event.values)
            val rotation = runCatching { context.display }.getOrNull()?.rotation ?: Surface.ROTATION_0
            val (x, y) = when (rotation) {
                Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            }
            SensorManager.remapCoordinateSystem(matrix, x, y, turned)
            SensorManager.getOrientation(turned, angles)
            val raw = (Math.toDegrees(angles[0].toDouble()) + 360) % 360
            val before = smooth
            val next = if (before == null) raw else (before + 0.18 * ((raw - before + 540) % 360 - 180) + 360) % 360
            smooth = next
            // A tremble of the hand is not a turn.
            val shown = _heading.value
            if (shown == null || abs((next - shown + 540) % 360 - 180) > 1.5) _heading.value = next
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** Meters from the phone to a place, as the crow flies. */
    fun distanceTo(place: LatLon): Double? = _fix.value?.let { Geodesy.quick(it.position, place) }

}
