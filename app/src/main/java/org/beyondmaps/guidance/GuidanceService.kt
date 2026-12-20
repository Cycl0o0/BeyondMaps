package org.beyondmaps.guidance

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.Graph
import org.beyondmaps.MainActivity
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.core.Maneuver
import org.beyondmaps.palette.faded
import org.beyondmaps.ui.Glyphs

/**
 * Keeps guidance running with the screen off or another app in front. Its notification is a Live Update on Android 16
 * and later: the next maneuver on the lock screen, its distance in the status bar.
 */
class GuidanceService : LifecycleService() {
    private lateinit var graph: Graph

    override fun onCreate() {
        super.onCreate()
        graph = (application as BeyondMapsApp).graph
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_guidance), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = getString(R.string.channel_guidance_about)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_END) {
            graph.conductor.end()
            return START_NOT_STICKY
        }
        val state = graph.conductor.state.value
        val location = graph.location.permission.value != org.beyondmaps.location.Permission.None
        try {
            ServiceCompat.startForeground(this, ID, build(state), if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        } catch (e: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (state == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        lifecycleScope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            // Posted again only when something it shows has changed.
            graph.conductor.state.distinctUntilChanged { a, b -> a?.let(::face) == b?.let(::face) }.collect { if (it != null) manager.notify(ID, build(it)) }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away: the trip is over.
        graph.conductor.end()
        super.onTaskRemoved(rootIntent)
    }

    private fun face(g: Guidance) = listOf(g.phase, g.progress.step, graph.format.approach(g.progress.toNextM), Format.minutes(g.progress.remainingS), graph.format.time(g.arrival))

    private fun build(g: Guidance?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val end = PendingIntent.getService(this, 1, Intent(this, GuidanceService::class.java).setAction(ACTION_END), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setColor(graph.shades.tint)
            .addAction(0, getString(R.string.end_trip), end)
            // The watch with the app shows the trip itself: this one stays on the phone.
            .extend(NotificationCompat.WearableExtender().setBridgeTag(org.beyondmaps.link.Link.BRIDGE_TAG))
        if (g == null) return builder.setContentTitle(getString(R.string.app_name)).build()
        val f = graph.format
        val next = g.next ?: g.step
        val distance = f.approach(g.progress.toNextM).toString()
        val (title, text) = when (g.phase) {
            Phase.Arrived -> getString(R.string.arrived) to g.to
            Phase.Rerouting -> getString(R.string.rerouting) to g.to
            Phase.Lost -> getString(R.string.off_route) to g.to
            Phase.Waiting -> getString(R.string.waiting_position) to g.to
            Phase.OnRoute -> if (g.leg != null) (g.step?.instruction.orEmpty()) to getString(R.string.arrival_at, f.time(g.arrival)) else distance to (next?.road ?: next?.instruction.orEmpty())
        }
        builder.setContentTitle(title).setContentText(text)
            .setSubText("${f.time(g.arrival)} · ${Format.duration(g.progress.remainingS)} · ${f.distance(g.progress.remainingM)}")
        val maneuver = if (g.phase == Phase.Arrived) Maneuver("arrive") else next?.maneuver
        val glyph = maneuver?.takeIf { it.type != "walk" && it.type != "transit" }?.let { Glyphs.bitmap(it, (48 * resources.displayMetrics.density).toInt(), graph.shades.tint, faded(graph.shades.tint, 0.4)) }
        if (glyph != null) builder.setLargeIcon(glyph)
        if (Build.VERSION.SDK_INT >= 36) {
            val total = g.route.distanceM.toInt().coerceAtLeast(1)
            val done = (total - g.progress.remainingM.toInt()).coerceIn(0, total)
            builder.setStyle(
                NotificationCompat.ProgressStyle()
                    .setProgressSegments(listOf(NotificationCompat.ProgressStyle.Segment(total).setColor(graph.shades.tint)))
                    .setProgress(done)
                    .setProgressTrackerIcon(IconCompat.createWithResource(this, R.drawable.ic_notification)),
            )
            builder.setRequestPromotedOngoing(true)
            if (g.phase == Phase.OnRoute) builder.setShortCriticalText(if (g.leg != null) f.time(g.arrival) else distance)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "guidance"
        private const val ID = 7
        const val ACTION_END = "org.beyondmaps.END"

        fun ending(context: Context): Intent = Intent(context, GuidanceService::class.java).setAction(ACTION_END)
    }
}
