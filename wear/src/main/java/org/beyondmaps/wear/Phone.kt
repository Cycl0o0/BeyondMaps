package org.beyondmaps.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.mapbox.common.MapboxOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.beyondmaps.link.Ask
import org.beyondmaps.link.Link
import org.beyondmaps.link.Spot
import org.beyondmaps.link.Turn
import org.beyondmaps.link.WatchBoard
import org.beyondmaps.link.WatchGuidance
import org.beyondmaps.link.WatchLook
import org.beyondmaps.link.WatchRoute

/**
 * What the phone has said: its theme, the trip under way and the departures. Its items stay in the Data Layer of the
 * watch, so what it said last is read again when the app or a service starts.
 */
class Phone(private val context: Context) {
    /** The banner as the phone wrote it, with its drawings. */
    class Shown(val g: WatchGuidance, val sign: Bitmap?, val then: Bitmap?)

    val route = MutableStateFlow<WatchRoute?>(null)
    val guidance = MutableStateFlow<Shown?>(null)
    val board = MutableStateFlow<WatchBoard?>(null)

    private val data by lazy { Wearable.getDataClient(context) }
    private val messages by lazy { Wearable.getMessageClient(context) }
    private val capabilities by lazy { Wearable.getCapabilityClient(context) }

    /** The drawings, by their digest: an arrow is fetched once. */
    private val drawings = LinkedHashMap<String, Bitmap>()

    /** The app and its services take items on two threads: one at a time. */
    private val lock = Mutex()
    private var loaded = false

    /**
     * The prompts the wrist was already tapped for, on [heardTrip]: kept, for Wear OS ends the process between two prompts,
     * and the next one would tap again for those before.
     */
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private var heard = prefs.getInt("heard", 0)
    private var heardTrip = prefs.getLong("heardTrip", 0)
    private var askedAt = 0L

    /**
     * There is a token to draw the map with: the build's, or the one the phone sent. Mapbox's SDK makes no map without
     * one, so a watch built without it waits for the phone's app to have run once.
     */
    val mapped = MutableStateFlow(BuildConfig.MAPBOX_TOKEN.isNotEmpty() || prefs.getString(TOKEN, null) != null)

    /** A trip is under way, as far as the watch knows. */
    fun guiding(): Boolean {
        val g = guidance.value?.g ?: return false
        return route.value?.trip == g.trip && System.currentTimeMillis() - g.made < STALE_MS
    }

    /** What the phone left, when the app or a service starts. The wrist is not tapped for what was said before. */
    suspend fun load() {
        try {
            val items = data.dataItems.await()
            val frozen = try {
                items.map { it.freeze() }
            } finally {
                items.release()
            }
            lock.withLock {
                // An item the phone deleted while the watch was away is not among them.
                for (path in listOf(Link.LOOK, Link.ROUTE, Link.GUIDANCE, Link.BOARD)) if (frozen.none { it.uri.path == path }) drop(path)
                for (item in frozen) takeIn(item, quiet = true)
                loaded = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "load: $e")
        }
    }

    /** What the phone left, once per process. */
    suspend fun ready() {
        if (!loaded) load()
    }

    /** Takes what the phone wrote: the turn to tap the wrist for, when it is a new prompt. */
    suspend fun take(item: DataItem): Turn? = lock.withLock { takeIn(item, quiet = false) }

    private suspend fun takeIn(item: DataItem, quiet: Boolean): Turn? {
        val map = DataMapItem.fromDataItem(item).dataMap
        when (item.uri.path) {
            Link.LOOK -> Link.read(WatchLook.serializer(), map.getByteArray(Link.JSON)).let { look ->
                Look.wear(look?.palette)
                look?.token?.let(::token)
            }
            Link.ROUTE -> route.value = Link.read(WatchRoute.serializer(), map.getByteArray(Link.JSON)) ?: return null
            Link.GUIDANCE -> {
                val g = Link.read(WatchGuidance.serializer(), map.getByteArray(Link.JSON)) ?: return null
                guidance.value = Shown(g, drawing(map.getAsset(Link.SIGN)), drawing(map.getAsset(Link.THEN)))
                return tap(g, quiet)
            }
            Link.BOARD -> board.value = Link.read(WatchBoard.serializer(), map.getByteArray(Link.JSON))
        }
        return null
    }

    /**
     * Mapbox's token as the phone has it, for a watch whose own build was given none: kept, and the map is drawn with it
     * the next time it is made. Only a public one is taken.
     */
    private fun token(sent: String) {
        if (BuildConfig.MAPBOX_TOKEN.isNotEmpty() || !sent.startsWith("pk.") || sent == prefs.getString(TOKEN, null)) return
        prefs.edit { putString(TOKEN, sent) }
        MapboxOptions.accessToken = sent
        mapped.value = true
    }

    /** The turn of a prompt the wrist has not been tapped for yet; none for those said before the watch heard them. */
    private fun tap(g: WatchGuidance, quiet: Boolean): Turn? {
        val (turn, next) = Heard(heardTrip, heard).next(g, quiet, System.currentTimeMillis())
        if (next.trip != heardTrip || next.said != heard) {
            heardTrip = next.trip
            heard = next.said
            prefs.edit { putLong("heardTrip", heardTrip).putInt("heard", heard) }
        }
        return turn
    }

    fun drop(path: String) {
        when (path) {
            Link.LOOK -> Look.wear(null)
            Link.ROUTE -> route.value = null
            Link.GUIDANCE -> guidance.value = null
            Link.BOARD -> board.value = null
        }
    }

    private suspend fun drawing(asset: Asset?): Bitmap? {
        asset ?: return null
        val key = asset.digest ?: return null
        drawings[key]?.let { return it }
        return try {
            val bitmap = data.getFdForAsset(asset).await().inputStream.use { BitmapFactory.decodeStream(it) } ?: return null
            if (drawings.size > 24) drawings.remove(drawings.keys.first())
            drawings[key] = bitmap
            bitmap
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "drawing: $e")
            null
        }
    }

    /** Sends [path] to the phone with the app, when it is within reach: false without one. */
    suspend fun ask(path: String, body: ByteArray = ByteArray(0)): Boolean = try {
        val nodes = capabilities.getCapability(Link.PHONE, CapabilityClient.FILTER_REACHABLE).await().nodes
        val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
        if (node == null) false else {
            messages.sendMessage(node.id, path, body).await()
            true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "ask $path: $e")
        false
    }

    /** The departures around [at], or around the phone: at most once a minute, Transitous being run by volunteers. */
    suspend fun askBoard(at: Spot? = null, force: Boolean = false): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - askedAt < if (force) 15_000 else 60_000) return false
        askedAt = now
        return ask(Link.ASK_BOARD, Link.write(Ask.serializer(), Ask(at)))
    }

    companion object {
        private const val TAG = "Phone"

        /** The file of what the watch keeps of the phone, and Mapbox's token in it. */
        const val FILE = "phone"
        const val TOKEN = "token"

        /** A trip the phone has not spoken of for this long was left behind: a phone that died on the way. */
        const val STALE_MS = 45 * 60_000L
    }
}
