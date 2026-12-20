package org.beyondmaps.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A satellite above the phone. Angles in degrees: from north, and above the horizon. */
data class Satellite(val system: String, val id: Int, val azimuth: Float, val elevation: Float, /** The position is computed with it. */ val used: Boolean)

/** The satellites the phone hears, about once a second while someone looks. */
@SuppressLint("MissingPermission")
fun satellites(context: Context): Flow<List<Satellite>> = callbackFlow {
    val manager = context.getSystemService(LocationManager::class.java)
    val callback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            trySend((0 until s.satelliteCount).map { i -> Satellite(name(s.getConstellationType(i)), s.getSvid(i), s.getAzimuthDegrees(i), s.getElevationDegrees(i), s.usedInFix(i)) }
                // The same satellite is heard on two frequencies.
                .groupBy { it.system to it.id }.map { (_, l) -> l[0].copy(used = l.any { it.used }) })
        }
    }
    val listener = LocationListener { }
    try {
        manager.registerGnssStatusCallback(ContextCompat.getMainExecutor(context), callback)
        // The receiver only works while a position is asked of it.
        if (manager.hasProvider(LocationManager.GPS_PROVIDER)) {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, LocationRequest.Builder(1_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), ContextCompat.getMainExecutor(context), listener)
        }
    } catch (e: SecurityException) {
        close()
    }
    awaitClose {
        manager.unregisterGnssStatusCallback(callback)
        manager.removeUpdates(listener)
    }
}

private fun name(constellation: Int): String = when (constellation) {
    GnssStatus.CONSTELLATION_GPS -> "GPS"
    GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
    GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
    GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
    GnssStatus.CONSTELLATION_QZSS -> "QZSS"
    GnssStatus.CONSTELLATION_IRNSS -> "NavIC"
    GnssStatus.CONSTELLATION_SBAS -> "SBAS"
    else -> "?"
}
