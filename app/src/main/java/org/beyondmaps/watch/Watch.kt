package org.beyondmaps.watch

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.beyondmaps.Graph
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.Maneuver
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.attempt
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.link.Ask
import org.beyondmaps.link.Lines
import org.beyondmaps.link.Link
import org.beyondmaps.link.Mode
import org.beyondmaps.link.Spot
import org.beyondmaps.link.Stage
import org.beyondmaps.link.Stretch
import org.beyondmaps.link.Turn
import org.beyondmaps.link.WatchBoard
import org.beyondmaps.link.WatchGuidance
import org.beyondmaps.link.WatchLine
import org.beyondmaps.link.WatchLook
import org.beyondmaps.link.WatchRoute
import org.beyondmaps.map.Markers
import org.beyondmaps.palette.WHITE
import org.beyondmaps.ui.Boards
import org.beyondmaps.ui.Glyphs
import org.beyondmaps.ui.Icons
import java.io.ByteArrayOutputStream
import java.time.Instant

/**
 * The watch, when it has the app: the theme of the phone, the trip on the wrist, and the departures its tile asks for.
 * Whether there is one is asked once a trip; a phone without a watch, or a watch without the app, is sent nothing.
 */
class Watch(private val graph: Graph) {
    private val context = graph.context
    private val data by lazy { Wearable.getDataClient(context) }
    private val capabilities by lazy { Wearable.getCapabilityClient(context) }
    private val prefs by lazy { context.getSharedPreferences("watch", Context.MODE_PRIVATE) }

    /** What the banner shows; [key] holds what is told at once, the rest moves at most every [EVERY_MS]. */
    private data class Face(val g: WatchGuidance, val sign: Drawing, val then: Drawing?) {
        val key: List<Any?> get() = listOf(g.stage, g.step, g.said, g.title, g.text, g.then, sign.key, then?.key)
    }

    /** What is drawn beside the words, made once on the phone: the watch has neither the arrows nor the icons. */
    private sealed class Drawing(val key: String) {
        class Arrow(val maneuver: Maneuver) : Drawing("arrow/${maneuver.type}/${maneuver.modifier}/${maneuver.exit}")
        class Mark(name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) : Drawing("icon/$name")
        class Badge(val line: String, val ground: Int, val ink: Int) : Drawing("badge/$line/$ground/$ink")
    }

    private var present = false
    private var trip = 0L
    private var route: org.beyondmaps.core.Route? = null
    private var last: Face? = null
    private var lastAt = 0L
    private val drawn = LinkedHashMap<String, ByteArray>()

    fun start() {
        graph.scope.launch {
            // The trip of a phone that stopped without ending it would stay on the wrist.
            if (graph.conductor.state.value == null && prefs.getBoolean(SEEN, false)) runCatching { clear() }
            graph.conductor.state.collect { g ->
                try {
                    follow(g)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A watch out of reach, or Wear OS taken off the phone: the trip goes on without it.
                    Log.w(TAG, "watch: $e")
                }
            }
        }
        // The watch wears the theme of the phone: told when the app starts, and whenever another is chosen.
        graph.scope.launch {
            graph.settings.state.map { it.palette }.distinctUntilChanged().collect {
                try {
                    if (has()) putLook()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "look: $e")
                }
            }
        }
    }

    private suspend fun follow(g: Guidance?) {
        if (g == null) {
            if (route != null && present) clear()
            route = null
            last = null
            return
        }
        if (route == null || g.trip != trip) {
            trip = g.trip
            last = null
            present = has()
            // A watch that got the app since the phone's was started.
            if (present) putLook()
        }
        if (!present) {
            route = g.route
            return
        }
        if (g.route !== route) {
            putRoute(g)
            route = g.route
        }
        var face = face(g)
        if (face.g == last?.g) return
        // Only figures moved: not more often than every two seconds, then what is true by then.
        val wait = EVERY_MS - (SystemClock.elapsedRealtime() - lastAt)
        if (face.key == last?.key && wait > 0) {
            delay(wait)
            face = face(graph.conductor.state.value?.takeIf { it.trip == trip } ?: return)
            if (face.g == last?.g) return
        }
        putGuidance(face)
        last = face
        lastAt = SystemClock.elapsedRealtime()
    }

    /** A watch with the app, paired even if out of reach: what is put reaches it when it comes back. */
    private suspend fun has(): Boolean = try {
        capabilities.getCapability(Link.WATCH, CapabilityClient.FILTER_ALL).await().nodes.isNotEmpty().also { if (it) prefs.edit { putBoolean(SEEN, true) } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // No Wear OS on this phone.
        false
    }

    private suspend fun clear() {
        for (path in listOf(Link.GUIDANCE, Link.ROUTE)) data.deleteDataItems(uri(path)).await()
    }

    private fun uri(path: String): Uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(path).build()

    private suspend fun putLook() {
        // Mapbox's token goes along, for a watch built without one: the public one, and only where the phone draws that map.
        val token = graph.keys.mapbox.takeIf { it.startsWith("pk.") && graph.styles.available(BaseMap.Mapbox) }
        val request = PutDataMapRequest.create(Link.LOOK).apply { dataMap.putByteArray(Link.JSON, Link.write(WatchLook.serializer(), WatchLook(graph.palette.id, token))) }
        data.putDataItem(request.asPutDataRequest().setUrgent()).await()
    }

    private suspend fun putRoute(g: Guidance) {
        val r = g.route
        val end = r.geometry.lastOrNull() ?: return
        fun line(points: List<LatLon>, most: Int) = Lines.encode(Lines.fit(points.map { Spot(it.lat, it.lon) }, most))
        val stretches = if (r.legs.isNotEmpty()) r.legs.filter { it.geometry.size >= 2 }.map { Stretch(line(it.geometry, 1_500), walk = it.isWalk, color = it.color) }
        else listOf(Stretch(line(r.geometry, 3_000)))
        val item = WatchRoute(trip, Mode.valueOf(r.mode.name), g.to, Spot(end.lat, end.lon), stretches)
        val request = PutDataMapRequest.create(Link.ROUTE).apply { dataMap.putByteArray(Link.JSON, Link.write(WatchRoute.serializer(), item)) }
        data.putDataItem(request.asPutDataRequest().setUrgent()).await()
    }

    private suspend fun putGuidance(face: Face) {
        val request = PutDataMapRequest.create(Link.GUIDANCE).apply {
            dataMap.putByteArray(Link.JSON, Link.write(WatchGuidance.serializer(), face.g.copy(made = System.currentTimeMillis())))
            // An asset is known by its content: the same arrow is not sent twice.
            dataMap.putAsset(Link.SIGN, Asset.createFromBytes(png(face.sign)))
            face.then?.let { dataMap.putAsset(Link.THEN, Asset.createFromBytes(png(it))) }
        }
        data.putDataItem(request.asPutDataRequest().setUrgent()).await()
    }

    private fun face(g: Guidance): Face {
        val f = graph.format
        val next = g.next ?: g.step
        val leg = g.leg
        var sign: Drawing = Drawing.Arrow(next?.maneuver ?: Maneuver("continue"))
        var then: Drawing? = null
        var colored = false
        var figure: String? = null
        var unit: String? = null
        var title: String? = null
        var road: String? = null
        val text: String
        fun say(id: Int, vararg args: Any) = context.getString(id, *args)
        when (g.phase) {
            Phase.Arrived -> {
                sign = Drawing.Mark("trophy", Icons.Trophy)
                title = say(R.string.arrived)
                text = g.to
            }
            Phase.Rerouting -> {
                sign = Drawing.Mark("refresh", Icons.Refresh)
                title = say(R.string.rerouting)
                text = g.to
            }
            Phase.Lost -> {
                sign = Drawing.Mark("warning", Icons.WarningFill)
                title = say(R.string.off_route)
                text = say(if (graph.network.online.value) R.string.off_route_about else R.string.off_route_alone)
            }
            Phase.Waiting -> {
                sign = Drawing.Mark("locate", Icons.Locate)
                title = say(R.string.waiting_position)
                text = g.route.steps.firstOrNull()?.instruction ?: g.to
            }
            Phase.OnRoute -> when {
                leg != null && leg.isWalk -> {
                    sign = Drawing.Mark("walk", Icons.Walk)
                    f.approach(g.progress.toNextM).let { figure = it.value; unit = it.unit }
                    text = g.step?.instruction.orEmpty()
                }
                leg != null -> {
                    val boarding = Instant.now() < leg.departure
                    sign = badge(leg)
                    colored = true
                    // The time reads first, where a distance would; then what to do, and where.
                    figure = f.time(if (boarding) leg.departure else leg.arrival)
                    text = if (boarding) say(R.string.board_at, listOfNotNull(leg.from.name, leg.headsign).joinToString(" → ")) else say(R.string.get_off_at, leg.to.name)
                }
                else -> {
                    f.approach(g.progress.toNextM).let { figure = it.value; unit = it.unit }
                    text = next?.road ?: next?.instruction.orEmpty()
                    // The maneuver after, when it follows closely: as on the phone's banner.
                    val after = g.after
                    if (after != null && (g.next?.distanceM ?: 0.0) < 250 && g.progress.toNextM < 400 && after.maneuver.type != "arrive") {
                        then = Drawing.Arrow(after.maneuver)
                        road = after.road.orEmpty()
                    }
                }
            }
        }
        val instruction = when {
            g.phase == Phase.OnRoute && leg == null -> next?.instruction.orEmpty()
            leg != null && g.phase == Phase.OnRoute -> "$text, $figure"
            figure != null -> listOfNotNull(figure, unit).joinToString(" ") + ", $text"
            else -> "$title. $text"
        }
        val turn = if (g.phase == Phase.Arrived) Turn.Arrive else Turn.of(next?.maneuver?.type, next?.maneuver?.modifier)
        val w = WatchGuidance(
            trip = trip,
            stage = Stage.valueOf(g.phase.name),
            step = g.progress.step,
            colored = colored,
            figure = figure,
            unit = unit,
            title = title,
            text = text,
            instruction = instruction,
            then = road,
            arrival = f.time(g.arrival),
            left = Format.duration(g.progress.remainingS),
            distance = f.distance(g.progress.remainingM).toString(),
            toNextM = g.progress.toNextM,
            said = g.said,
            turn = turn,
            at = Spot(g.progress.snapped.lat, g.progress.snapped.lon),
            bearing = g.progress.bearing,
            made = 0,
        )
        return Face(w, sign, then)
    }

    /** A line without a color of its own takes the accent of the theme. */
    private fun badge(leg: Leg) = graph.palette.night.let { Drawing.Badge(leg.line ?: "•", leg.color ?: it.action, leg.textColor ?: if (leg.color == null) it.onAction else WHITE) }

    /** White on nothing, for the watch to tint; a badge keeps its colors. */
    private fun png(d: Drawing): ByteArray = drawn.getOrPut(d.key) {
        val bitmap = when (d) {
            is Drawing.Arrow -> Glyphs.bitmap(d.maneuver, SIZE, WHITE, 0x61FFFFFF)
            is Drawing.Mark -> Markers.glyph(d.icon, SIZE, WHITE)
            is Drawing.Badge -> Markers.badge(d.line, d.ground, d.ink, 2.75f)
        }
        if (drawn.size > 40) drawn.remove(drawn.keys.first())
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** The departures of the stop nearest the watch, or the phone: the board of the widget. */
    suspend fun board(ask: Ask) {
        putLook()
        val here = ask.at?.let { LatLon(it.lat, it.lon) } ?: run {
            if (graph.presence.here.value == null) graph.location.recall()
            graph.presence.refresh()
            graph.presence.here.value?.fix?.position
        }
        val made = System.currentTimeMillis()
        val board = if (here == null) WatchBoard(null, made = made) else {
            // Without an answer, the watch keeps what it had.
            val list = attempt(12_000) { graph.transit.departures(here, 450, 40) }.getOrNull() ?: return
            Boards.near(list, here)?.let { b ->
                val now = Instant.now()
                val lines = b.lines.map { it to it.next.filter { d -> d.time.isAfter(now.minusSeconds(30)) && !d.cancelled }.take(3) }
                    .filter { it.second.isNotEmpty() }.sortedBy { it.second.first().time }.take(4)
                    .map { (line, next) -> WatchLine(line.line ?: "•", line.color, line.textColor, line.headsign ?: line.line.orEmpty(), next.map { it.time.toEpochMilli() }, next.first().realtime) }
                WatchBoard(b.stop, graph.format.distance(Geodesy.distance(here, b.position)).toString(), lines, made)
            } ?: WatchBoard(null, made = made)
        }
        val request = PutDataMapRequest.create(Link.BOARD).apply { dataMap.putByteArray(Link.JSON, Link.write(WatchBoard.serializer(), board)) }
        data.putDataItem(request.asPutDataRequest().setUrgent()).await()
    }

    private companion object {
        const val TAG = "Watch"
        const val SEEN = "seen"
        const val EVERY_MS = 2_000L

        /** The drawings, in pixels: some 48 dp on a watch. */
        const val SIZE = 112
    }
}
