package org.beyondmaps.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapSnapshotOptions
import com.mapbox.maps.Size
import com.mapbox.maps.SnapshotOverlayOptions
import com.mapbox.maps.Snapshotter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Mercator
import org.beyondmaps.map.Markers
import org.beyondmaps.map.Scene
import org.beyondmaps.map.StandardMap
import org.beyondmaps.palette.faded
import kotlin.coroutines.resume

/** Room in a picture that something else will cover, in pixels. */
data class Cover(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

/**
 * A picture of the map around a position, for where no map can move: the widget. The renderer of the app draws it, in the
 * same colors, then the dot of the position goes over it.
 */
class MapPicture(private val context: Context, private val starts: Boolean) {
    private val one = Mutex()

    /** Null when the map cannot be had: without a connection for instance, or without the token Mapbox's SDK starts with. Sizes in pixels. */
    suspend fun draw(at: LatLon, accuracyM: Double?, width: Int, height: Int, scene: Scene, zoom: Double, density: Float, cover: Cover = Cover(), dot: Float = 1f): Bitmap? = one.withLock {
        if (!starts) return null
        val map = withTimeoutOrNull(20_000) { withContext(Dispatchers.Main) { snapshot(at, width, height, scene, zoom, density, cover) } } ?: return null
        withContext(Dispatchers.Default) {
            map.copy(Bitmap.Config.ARGB_8888, true).also { b ->
                val canvas = Canvas(b)
                val x = cover.left + (b.width - cover.left - cover.right) / 2f
                val y = cover.top + (b.height - cover.top - cover.bottom) / 2f
                val ring = ((accuracyM ?: 0.0) / Mercator.metersPerPixel(at.lat, zoom) * density).toFloat()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                if (ring > 14 * density * dot) {
                    canvas.drawCircle(x, y, ring, paint.apply { color = faded(scene.shades.map.puck, 0.15) })
                    canvas.drawCircle(x, y, ring, paint.apply { color = faded(scene.shades.map.puck, 0.3); style = Paint.Style.STROKE; strokeWidth = density })
                }
                val puck = Markers.puck(density * dot, scene.shades.map.puck)
                canvas.drawBitmap(puck, x - puck.width / 2f, y - puck.height / 2f, null)
            }
        }
    }

    private suspend fun snapshot(at: LatLon, width: Int, height: Int, scene: Scene, zoom: Double, density: Float, cover: Cover): Bitmap? = suspendCancellableCoroutine { continuation ->
        val options = MapSnapshotOptions.Builder().size(Size(width.toFloat(), height.toFloat())).pixelRatio(density).build()
        val shooter = Snapshotter(context, options, SnapshotOverlayOptions(showLogo = false, showAttributes = false))
        continuation.invokeOnCancellation { shooter.cancel(); shooter.destroy() }
        shooter.setStyleJson(StandardMap.json(scene))
        shooter.setCamera(
            CameraOptions.Builder().center(Point.fromLngLat(at.lon, at.lat)).zoom(zoom)
                .padding(EdgeInsets(cover.top.toDouble(), cover.left.toDouble(), cover.bottom.toDouble(), cover.right.toDouble())).build(),
        )
        shooter.start { bitmap, error ->
            if (bitmap == null) Log.w("Picture", "no map: $error")
            if (continuation.isActive) continuation.resume(bitmap)
            shooter.destroy()
        }
    }
}
