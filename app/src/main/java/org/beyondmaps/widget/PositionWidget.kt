package org.beyondmaps.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.Graph
import org.beyondmaps.MainActivity
import org.beyondmaps.R
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.MapView
import org.beyondmaps.data.Role
import org.beyondmaps.live.Cover
import org.beyondmaps.live.Here
import org.beyondmaps.live.LiveNotification
import org.beyondmaps.live.PositionService
import org.beyondmaps.location.Permission
import org.beyondmaps.map.Markers
import org.beyondmaps.map.Scene
import org.beyondmaps.palette.Shades
import org.beyondmaps.ui.Icons
import java.time.Instant
import java.time.LocalDate

/**
 * Where one is, on the home screen: the map around, the address, and the live position in one touch. It costs nothing
 * of its own: it is drawn from the positions that the history or a share already bring, and asks for one only when
 * touched.
 */
class PositionWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = redraw(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = redraw(context)
    override fun onEnabled(context: Context) = redraw(context)

    override fun onDeleted(context: Context, ids: IntArray) {
        placed = ids(context).isNotEmpty()
    }

    private fun redraw(context: Context) {
        val graph = (context.applicationContext as BeyondMapsApp).graph
        placed = ids(context).isNotEmpty()
        val done = goAsync()
        graph.scope.launch {
            try {
                // With nothing following the position, the last one Android knows will do.
                if (graph.presence.here.value == null) graph.location.recall()
                graph.presence.refresh()
                // Several copies, or several sizes, are asked for at once: one drawing does for all.
                if (asking) return@launch
                asking = true
                delay(250)
                asking = false
                draw(context.applicationContext, graph)
                // The address comes a moment later.
                if (graph.presence.here.value?.address == null && withTimeoutOrNull(7_000) { graph.presence.here.first { it?.address != null } } != null) draw(context.applicationContext, graph)
            } finally {
                done.finish()
            }
        }
    }

    /** What the widget shows, its map aside. Drawn again when it changes. */
    private data class Face(val title: String, val under: String?, val figures: String?, val role: Role?, val course: Int?, val sharing: Boolean, val allowed: Boolean)

    companion object {
        /** There is one on the home screen. */
        @Volatile
        var placed = false
            private set

        private var asking = false
        private val one = Mutex()
        private val maps = HashMap<String, Pair<LatLon, Bitmap>>()
        private var shown: Pair<Face, Shades>? = null
        private var shownAt = 0L

        private fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, PositionWidget::class.java))

        fun begin(context: Context) {
            placed = ids(context).isNotEmpty()
        }

        /** Keeps it up to date while the position is followed. Seldom: each time wakes the launcher. */
        suspend fun follow(context: Context, graph: Graph) {
            combine(graph.presence.here, graph.shares.items, graph.shares.pulses) { _, _, _ -> }.conflate().collect {
                if (!placed) return@collect
                draw(context, graph, onlyNew = true)
                delay(2_000)
            }
        }

        private fun face(context: Context, graph: Graph, h: Here?): Face {
            val f = graph.format
            val running = graph.shares.running.filter { !it.own }
            val viewers = running.sumOf { graph.shares.pulses.value[it.id]?.viewers ?: 0 }
            val allowed = graph.location.granted() != Permission.None
            val sharing = if (running.isEmpty()) null else context.getString(R.string.sharing_on) + if (viewers > 0) " · " + context.resources.getQuantityString(R.plurals.watching, viewers, viewers) else ""
            return Face(
                title = if (!allowed) context.getString(R.string.widget_allow) else h?.title ?: context.getString(R.string.widget_unknown),
                under = sharing ?: h?.under,
                figures = h?.let {
                    listOfNotNull(
                        it.speed?.let { v -> f.speed(v).toString() }, it.still?.let { s -> context.getString(R.string.here_since, f.time(Instant.ofEpochMilli(s))) } ?: if (it.speed == null) f.time(Instant.ofEpochMilli(it.at)) else null,
                        it.fix.altitudeM?.let { a -> f.elevation(a).toString() }, it.fix.accuracyM?.let { a -> "±${f.distance(a)}" },
                    ).joinToString(" · ")
                },
                role = h?.place?.role, course = h?.fix?.course?.takeIf { h.speed != null }?.let { (it / 15).toInt() * 15 }, sharing = running.isNotEmpty(), allowed = allowed,
            )
        }

        /** Draws every copy of the widget. [onlyNew]: not when it would look the same. */
        suspend fun draw(context: Context, graph: Graph, onlyNew: Boolean = false): Unit = one.withLock {
            val manager = AppWidgetManager.getInstance(context)
            val here = graph.presence.here.value
            val face = face(context, graph, here)
            val shades = graph.shades
            val moved = here != null && maps.values.any { Geodesy.quick(it.first, here.fix.position) > 45 }
            if (onlyNew && !moved) {
                val before = shown?.takeIf { it.second == shades }?.first
                // The figures tremble all the time: they can wait a little.
                if (before == face || before?.copy(figures = face.figures) == face && SystemClock.elapsedRealtime() - shownAt < 15_000) return
            }
            for (id in ids(context)) {
                val sizes = sizes(manager.getAppWidgetOptions(id))
                manager.updateAppWidget(id, RemoteViews(sizes.associateWith { size -> views(context, graph, face, here, size, shades) }))
            }
            shown = face to shades
            shownAt = SystemClock.elapsedRealtime()
        }

        /** What the list of widgets shows of it: the real one, where the phone is. Android takes a new one now and then. */
        suspend fun present(context: Context, graph: Graph) {
            if (Build.VERSION.SDK_INT < 35) return
            val prefs = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
            val today = "${LocalDate.now()}/${graph.palette.id}/${graph.night}"
            val here = graph.presence.here.value ?: return
            if (prefs.getString("presented", null) == today) return
            val views = one.withLock { views(context, graph, face(context, graph, here), here, SizeF(360f, 190f), graph.shades) }
            val taken = runCatching { AppWidgetManager.getInstance(context).setWidgetPreview(ComponentName(context, PositionWidget::class.java), AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, views) }.getOrDefault(false)
            if (taken) prefs.edit().putString("presented", today).apply()
        }

        /** The sizes the launcher shows it at: folded, unfolded, turned. */
        @Suppress("DEPRECATION")
        private fun sizes(options: Bundle): List<SizeF> =
            options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)?.filter { it.width > 0 && it.height > 0 }?.distinct()?.take(4)?.ifEmpty { null } ?: listOf(SizeF(320f, 160f))

        private suspend fun views(context: Context, graph: Graph, face: Face, here: Here?, size: SizeF, shades: Shades): RemoteViews {
            val density = context.resources.displayMetrics.density
            val flat = size.height < 100
            val wide = size.width >= 220
            val tall = size.height >= 150
            val v = RemoteViews(context.packageName, if (flat) R.layout.widget_pill else R.layout.widget_position)
            v.setTextViewText(R.id.title, face.title)
            v.setTextViewText(R.id.under, face.under.orEmpty())
            v.setViewVisibility(R.id.under, if (face.under == null) View.GONE else View.VISIBLE)
            v.setTextViewText(R.id.figures, face.figures.orEmpty())
            v.setViewVisibility(R.id.figures, if (face.figures == null || !(tall && wide)) View.GONE else View.VISIBLE)
            v.setImageViewBitmap(R.id.mark, mark(face, shades, density))
            v.setViewVisibility(R.id.mark, if (size.width < 210 && !flat) View.GONE else View.VISIBLE)
            v.setInt(R.id.title, "setMaxLines", if (size.width < 210 && tall) 2 else 1)
            v.setImageViewBitmap(R.id.look, button(Icons.Refresh, false, shades, density))
            v.setImageViewBitmap(R.id.share, button(Icons.Live, face.sharing, shades, density))
            v.setViewVisibility(R.id.look, if (wide && face.allowed) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.share, if (wide && face.allowed) View.VISIBLE else View.GONE)
            if (!flat && here != null) map(context, graph, here, size, shades, density, if (tall && wide) 92 else 74)?.let { v.setImageViewBitmap(R.id.map, it) }
            v.setViewVisibility(R.id.credit, if (here == null) View.GONE else View.VISIBLE)
            v.setOnClickPendingIntent(android.R.id.background, open(context, LiveNotification.ACTION_HERE, 30))
            v.setOnClickPendingIntent(R.id.share, open(context, LiveNotification.ACTION_SHARE, 31))
            v.setOnClickPendingIntent(R.id.look, PositionService.look(context))
            return v
        }

        private suspend fun map(context: Context, graph: Graph, h: Here, size: SizeF, shades: Shades, density: Float, card: Int): Bitmap? {
            val look = "/${shades.palette.id}/${shades.dark}"
            val key = "${size.width}x${size.height}$look"
            val at = h.fix.position
            maps[key]?.let { (where, b) -> if (Geodesy.quick(where, at) < 45) return b }
            val fast = (h.speed ?: 0.0) > 8
            // The picture is of Mapbox's map: none in a build that does not offer it.
            val drawn = if (!graph.styles.available(BaseMap.Mapbox)) null else graph.pictures.draw(at, h.fix.accuracyM, (size.width * density).toInt(), (size.height * density).toInt(), Scene(BaseMap.Mapbox, MapView.Explore, shades, buildings = false), if (fast) 13.4 else 15.0, density, Cover(bottom = ((card + 8) * density).toInt()), if (size.height < 150) 0.75f else 1f)
            if (drawn != null) {
                maps.keys.removeAll { !it.endsWith(look) }
                maps[key] = at to drawn
            }
            return drawn ?: maps[key]?.second
        }

        /** The place it is, as everywhere in the app; else the dot, or the way they are heading. */
        private fun mark(face: Face, shades: Shades, density: Float): Bitmap {
            val (icon, ground, ink) = when (face.role) {
                Role.Home -> Triple(Icons.Home, shades.action, shades.onAction)
                Role.Work -> Triple(Icons.Work, shades.black, shades.onBlack)
                Role.Favorite -> Triple(Icons.Star, shades.go, shades.onGo)
                else -> Triple(if (face.allowed) Icons.Pin else Icons.Lock, shades.action, shades.onAction)
            }
            if (face.role == null && face.course != null) return Markers.heading(face.course.toFloat(), shades, density, 17f)
            return Markers.disc(icon, ground, ink, density, 17f, edge = 0)
        }

        private fun button(icon: ImageVector, on: Boolean, shades: Shades, density: Float): Bitmap =
            if (on) Markers.disc(icon, shades.go, shades.onGo, density, 18f, edge = 0) else Markers.disc(icon, shades.fill, shades.tint, density, 18f, edge = 0)

        private fun open(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getActivity(context, code, Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    }
}
