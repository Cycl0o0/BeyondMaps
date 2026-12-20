package org.beyondmaps.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.Graph
import org.beyondmaps.MainActivity
import org.beyondmaps.R
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.data.attempt
import org.beyondmaps.map.Markers
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import org.beyondmaps.ui.Board
import org.beyondmaps.ui.Boards
import org.beyondmaps.ui.Icons
import org.beyondmaps.ui.LineBoard
import java.time.Instant

/**
 * The next departures of the nearest stop, on the home screen. The stop is the one nearest the last position the app
 * knows; the board comes from Transitous, a little more often while the phone is in use, never waking it up. The times
 * are those of the clock, which stay true until they pass.
 */
class DeparturesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = refresh(context)

    override fun onEnabled(context: Context) {
        schedule(context)
        refresh(context)
    }

    override fun onDisabled(context: Context) = alarms(context).cancel(again(context))

    private fun refresh(context: Context) {
        val graph = (context.applicationContext as BeyondMapsApp).graph
        val done = goAsync()
        graph.scope.launch {
            try {
                load(context.applicationContext, graph)
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val ACTION_STOP = "org.beyondmaps.STOP"

        private val one = Mutex()
        private var last: Pair<Board, LatLon>? = null
        private var lastAt = 0L

        private fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, DeparturesWidget::class.java))

        private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

        /** Every quarter of an hour while the phone is awake anyway: the alarm does not wake it. Only with a widget placed. */
        fun schedule(context: Context) {
            if (ids(context).isEmpty()) return
            alarms(context).setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES, AlarmManager.INTERVAL_FIFTEEN_MINUTES, again(context))
        }

        private fun again(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 41, Intent(context, DeparturesWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids(context)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Asks for the board around the last known position, and shows it. */
        suspend fun load(context: Context, graph: Graph) {
            if (ids(context).isEmpty()) return
            if (graph.presence.here.value == null) graph.location.recall()
            graph.presence.refresh()
            val here = graph.presence.here.value?.fix?.position
            if (here == null) return draw(context, graph, null, null)
            attempt(12_000) { graph.transit.departures(here, 450, 40) }
                .onSuccess { list -> draw(context, graph, Boards.near(list, here), here) }
                // Without an answer, what was shown stays.
                .onFailure { if (last == null) draw(context, graph, null, here) }
        }

        /** For the lab build: the widget at two sizes, as the launcher draws it, with the board of now. */
        internal suspend fun lab(context: Context, graph: Graph): List<Pair<RemoteViews, Int>> {
            val here = graph.presence.here.value?.fix?.position
            val board = here?.let { h -> attempt(12_000) { graph.transit.departures(h, 450, 40) }.getOrNull()?.let { Boards.near(it, h) } }
            if (board != null && here != null) {
                last = board to here
                lastAt = System.currentTimeMillis()
            }
            return listOf(170, 110).map { tall -> views(context, graph, board, here, SizeF(320f, tall.toFloat())) to tall }
        }

        /** The home card has just been answered: the widget shows the same board. */
        fun show(context: Context, graph: Graph, board: Board, here: LatLon) {
            if (ids(context).isEmpty()) return
            graph.scope.launch { draw(context, graph, board, here) }
        }

        private suspend fun draw(context: Context, graph: Graph, board: Board?, here: LatLon?) = one.withLock {
            if (board != null && here != null) {
                last = board to here
                lastAt = System.currentTimeMillis()
            }
            val manager = AppWidgetManager.getInstance(context)
            for (id in ids(context)) {
                val sizes = sizes(manager.getAppWidgetOptions(id))
                manager.updateAppWidget(id, RemoteViews(sizes.associateWith { size -> views(context, graph, board ?: last?.first, here ?: last?.second, size) }))
            }
        }

        @Suppress("DEPRECATION")
        private fun sizes(options: Bundle): List<SizeF> =
            options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)?.filter { it.width > 0 && it.height > 0 }?.distinct()?.take(4)?.ifEmpty { null } ?: listOf(SizeF(320f, 160f))

        private val ROWS = listOf(Triple(R.id.row1, R.id.badge1, R.id.towards1) to R.id.times1, Triple(R.id.row2, R.id.badge2, R.id.towards2) to R.id.times2, Triple(R.id.row3, R.id.badge3, R.id.towards3) to R.id.times3)

        private fun views(context: Context, graph: Graph, board: Board?, here: LatLon?, size: SizeF): RemoteViews {
            val density = context.resources.displayMetrics.density
            val shades = graph.shades
            val f = graph.format
            val v = RemoteViews(context.packageName, R.layout.widget_departures)
            val now = Instant.now()
            // What can still be taken: two times a line, the line that leaves first at the top.
            val lines = board?.lines.orEmpty().map { it to it.next.filter { d -> d.time.isAfter(now.minusSeconds(30)) && !d.cancelled }.take(2) }.filter { it.second.isNotEmpty() }.sortedBy { it.second.first().time }
            // The head takes some 62 dp, a line 30.
            val room = ((size.height - 62) / 30).toInt().coerceIn(1, 3)
            v.setTextViewText(R.id.title, board?.stop ?: context.getString(R.string.widget_departures_name))
            val under = when {
                here == null -> context.getString(R.string.widget_departures_unknown)
                board == null -> context.getString(R.string.widget_departures_none)
                else -> context.getString(R.string.widget_departures_under, f.distance(Geodesy.distance(here, board.position)).toString(), f.time(Instant.ofEpochMilli(lastAt.takeIf { it > 0 } ?: System.currentTimeMillis())))
            }
            v.setTextViewText(R.id.under, under)
            val kind = lines.firstOrNull()?.first?.kind ?: Kind.Bus
            v.setImageViewBitmap(R.id.mark, Markers.disc(Icons.of(kind), shades.action, shades.onAction, density, 15f, edge = 0))
            v.setImageViewBitmap(R.id.refresh, Markers.disc(Icons.Refresh, shades.fill, shades.tint, density, 15f, edge = 0))
            v.setViewVisibility(R.id.empty, if (board != null && lines.isEmpty()) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.empty, context.getString(R.string.widget_departures_none))
            ROWS.forEachIndexed { i, (ids, times) ->
                val (row, badge, towards) = ids
                val shown = lines.getOrNull(i)?.takeIf { i < room }
                v.setViewVisibility(row, if (shown == null) View.GONE else View.VISIBLE)
                if (shown != null) {
                    val (line, next) = shown
                    v.setImageViewBitmap(badge, badge(line, shades, density))
                    v.setTextViewText(towards, line.headsign ?: line.line.orEmpty())
                    v.setTextViewText(times, next.joinToString(" · ") { f.time(it.time) })
                }
            }
            v.setOnClickPendingIntent(R.id.refresh, again(context))
            if (board != null) {
                val open = Intent(context, MainActivity::class.java).setAction(ACTION_STOP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("name", board.stop).putExtra("lat", board.position.lat).putExtra("lon", board.position.lon).putExtra("stop", board.stopId).putExtra("kind", kind.name)
                v.setOnClickPendingIntent(R.id.card, PendingIntent.getActivity(context, 40, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            return v
        }

        /** The line as on the boards of the app: its name on its own color. */
        /** A line without a color of its own takes the accent of the theme. */
        private fun badge(line: LineBoard, shades: Shades, density: Float): Bitmap =
            Markers.badge(line.line ?: "•", line.color ?: shades.action, line.textColor ?: if (line.color == null) shades.onAction else WHITE, density)
    }
}
