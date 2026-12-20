package org.beyondmaps.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.Graph
import org.beyondmaps.MainActivity
import org.beyondmaps.R
import org.beyondmaps.location.Permission
import org.beyondmaps.widget.PositionWidget
import java.time.ZonedDateTime

/**
 * Keeps the position known with the app closed: for the history, for the status bar and the widget, for those it is
 * shared with. One service for all, hence one notification, and it stops with the last that needs it.
 */
class PositionService : LifecycleService() {
    private lateinit var graph: Graph
    private lateinit var live: LiveNotification
    private var loops: Job? = null
    private var looking = 0

    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onCreate() {
        super.onCreate()
        graph = (application as BeyondMapsApp).graph
        live = LiveNotification(this, { graph.format }, { graph.shades })
        manager.createNotificationChannel(
            NotificationChannel(QUIET, getString(R.string.history), NotificationManager.IMPORTANCE_MIN).apply {
                description = getString(R.string.channel_history_about)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(LiveNotification.CHANNEL, getString(R.string.live_position), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.channel_live_about)
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PAUSE -> graph.settings.change { it.copy(history = false) }
            ACTION_HIDE -> graph.settings.change { it.copy(live = false) }
            ACTION_STOP_SHARES -> graph.scope.launch { graph.shares.stopAll() }
        }
        val look = intent?.action == ACTION_LOOK
        if (!look && !graph.followed || graph.location.granted() == Permission.None) return leave()
        try {
            ServiceCompat.startForeground(this, ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: RuntimeException) {
            // Without the permission for all the time, only the app in front may start it: it will.
            Log.w(TAG, "not started: ${e.javaClass.simpleName}")
            // Asked to come to the front, a service that does not ends the app: it comes for a moment, without the position.
            runCatching { ServiceCompat.startForeground(this, ID, quiet(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) }
            return leave()
        }
        // Counted before anything starts: nothing else may need the service, which would leave at once.
        if (look) looking++
        begin()
        if (look) look()
        return if (graph.followed) START_STICKY else START_NOT_STICKY
    }

    private fun leave(): Int {
        loops?.cancel()
        graph.recorder.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun begin() {
        if (loops?.isActive == true) return
        graph.recorder.start()
        loops = lifecycleScope.launch {
            launch { graph.shares.follow(graph.presence.here, { graph.settings.state.value }, { graph.conductor.state.value }) }
            // Followed as closely as the most demanding needs it, and no more.
            launch { combine(graph.settings.state, graph.shares.items, graph.shares.pulses) { s, _, _ -> graph.need() to s.historyDetail }.distinctUntilChanged().drop(1).collect { graph.recorder.refresh() } }
            launch { show() }
            launch { graph.shares.over.collect { manager.notify(it.id, OVER, live.over(it)) } }
            launch { PositionWidget.follow(this@PositionService, graph) }
            launch {
                val months = graph.settings.state.value.historyKeep
                if (months > 0) graph.history.erase(0, ZonedDateTime.now().minusMonths(months.toLong()).toInstant().toEpochMilli())
            }
            // Until nothing needs it any more.
            launch { combine(graph.settings.state, graph.shares.items) { _, _ -> graph.followed }.distinctUntilChanged().collect { if (!it && looking == 0) leave() } }
        }
    }

    /** One good look at where the phone is, for someone who asked from the widget. */
    private fun look() {
        graph.recorder.look()
        lifecycleScope.launch {
            val before = graph.location.fix.value?.elapsedMs ?: 0
            withTimeoutOrNull(26_000) { graph.location.fix.filterNotNull().first { it.elapsedMs > before && it.precise } }
            // The address comes a moment after the position.
            delay(1_500)
            PositionWidget.draw(this@PositionService, graph)
            looking--
            if (!graph.followed && looking == 0) leave()
        }
    }

    /** Keeps the notification true: the position when it is wanted in sight, or the quiet one that Android asks for. */
    private suspend fun show() {
        var shown: Any? = null
        combine(graph.presence.here, graph.shares.items, graph.shares.pulses, graph.settings.state, combine(graph.recorder.state.map { it.moving }, graph.conductor.state.map { it != null }, ::Pair)) { _, _, _, _, rest -> rest }
            .conflate().collect { (moving, guided) ->
                val face: Any = if (inSight(guided)) face() else moving to graph.shares.running.size
                if (face == shown) return@collect
                shown = face
                manager.notify(ID, notification())
                delay(1_500)
            }
    }

    /** During a trip the chip is for the next turn. */
    private fun inSight(guided: Boolean = graph.conductor.state.value != null) = !guided && (graph.settings.state.value.live || graph.shares.running.any { !it.own })

    private fun face() = live.face(graph.presence.here.value, graph.shares.items.value, graph.shares.pulses.value, graph.settings.state.value)

    private fun notification(): Notification = if (inSight()) live.build(face()) else quiet()

    private fun quiet(): Notification {
        val history = graph.settings.state.value.history
        val sharing = graph.shares.running.any { !it.own }
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java).setAction(if (sharing) LiveNotification.ACTION_SHARE else if (history) ACTION_HISTORY else LiveNotification.ACTION_HERE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, QUIET)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (sharing) R.string.sharing_on else if (history) R.string.history else R.string.live_position))
            .setContentText(getString(if (sharing) R.string.sharing_trip else if (!history) R.string.looking_position else if (graph.recorder.state.value.moving) R.string.recording_way else R.string.recording_rest))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
        if (sharing) builder.addAction(0, getString(R.string.share_stop), order(this, ACTION_STOP_SHARES, 21))
        else if (history) builder.addAction(0, getString(R.string.pause), order(this, ACTION_PAUSE, 4))
        return builder.build()
    }

    override fun onDestroy() {
        graph.recorder.stop()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Position"
        private const val QUIET = "history"
        private const val ID = 8
        private const val OVER = 9
        private const val ACTION_PAUSE = "org.beyondmaps.PAUSE_HISTORY"
        const val ACTION_HIDE = "org.beyondmaps.HIDE_LIVE"
        const val ACTION_STOP_SHARES = "org.beyondmaps.STOP_SHARES"
        const val ACTION_LOOK = "org.beyondmaps.LOOK"
        const val ACTION_HISTORY = "org.beyondmaps.HISTORY"

        /** Said to the service while it runs, from its notification. */
        fun order(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getService(context, code, Intent(context, PositionService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

        /** Starts the service for one look, from the widget. */
        fun look(context: Context): PendingIntent =
            PendingIntent.getForegroundService(context, 5, Intent(context, PositionService::class.java).setAction(ACTION_LOOK), PendingIntent.FLAG_IMMUTABLE)

        /** Starts it, or stops it, as the settings, the shares and the permissions say. */
        fun follow(context: Context) {
            val graph = (context.applicationContext as BeyondMapsApp).graph
            if (!graph.followed || graph.location.granted() == Permission.None) {
                context.stopService(Intent(context, PositionService::class.java))
                return
            }
            try {
                context.startForegroundService(Intent(context, PositionService::class.java))
            } catch (e: IllegalStateException) {
                // Android does not let an app in the background start it: the next opening does.
                Log.w(TAG, "not started: ${e.javaClass.simpleName}")
            }
        }
    }
}

/** After the phone restarts, or the app is updated, what followed the position goes on. */
class Restart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // An alarm lasts neither a restart nor an update.
        org.beyondmaps.widget.DeparturesWidget.schedule(context)
        // Without the permission for all the time it can only start with the app in front.
        if ((context.applicationContext as BeyondMapsApp).graph.let { it.followed && it.location.always }) PositionService.follow(context)
    }
}
