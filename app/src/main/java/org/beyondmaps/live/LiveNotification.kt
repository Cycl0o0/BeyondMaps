package org.beyondmaps.live

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import org.beyondmaps.MainActivity
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.data.Chip
import org.beyondmaps.data.Settings
import org.beyondmaps.palette.Shades
import java.time.Instant
import kotlin.math.roundToInt

/** All that the notification of the position shows. Posted again when one of these changes, and only then. */
data class LiveFace(
    val title: String,
    val under: String?,
    /** Kilometers or miles per hour, when they move. */
    val speed: Int?,
    val height: Int?,
    val accuracy: Int?,
    val still: Long?,
    /** People the position is handed to: how many shares, how many look, until when (null: until it is stopped). */
    val shares: Int,
    val viewers: Int,
    val until: Long?,
    val goal: String?,
    /** Nothing has got through for a while. */
    val silent: Boolean,
    val chip: Chip,
)

/**
 * The position in sight with the app closed: a Live Update, on the lock screen, at the top of the notifications and as
 * a chip in the status bar. From Android 17 it shows three figures as they change, and the system runs the clocks
 * itself: nothing is posted for a minute that passes.
 */
class LiveNotification(private val context: Context, private val format: () -> Format, private val shades: () -> Shades) {
    private fun say(id: Int, vararg args: Any) = context.getString(id, *args)
    private val meter get() = format().elevation(1.0).unit
    private val pace get() = format().speed(1.0).unit

    fun face(here: Here?, shares: List<Share>, pulses: Map<String, Pulse>, settings: Settings): LiveFace {
        val f = format()
        val running = shares.filter { it.running && !it.own }
        val now = System.currentTimeMillis()
        // The height trembles by a few meters: at rest it is told by steps of five.
        val step = if (here?.still != null) 5 else 1
        return LiveFace(
            title = here?.title ?: say(R.string.waiting_position), under = here?.under,
            speed = here?.speed?.let { f.speed(it).value.toIntOrNull() }?.takeIf { it > 0 },
            height = here?.fix?.altitudeM?.let { a -> f.elevation(a).value.toIntOrNull()?.let { (it / step.toDouble()).roundToInt() * step } },
            accuracy = here?.fix?.accuracyM?.let { f.elevation(it).value.toIntOrNull() }?.coerceAtLeast(1),
            still = here?.still, shares = running.size, viewers = running.sumOf { pulses[it.id]?.viewers ?: 0 },
            until = running.mapNotNull { it.until.takeIf { _ -> it.goal == null } }.maxOrNull()?.takeIf { running.all { s -> s.until != null && s.goal == null } },
            goal = running.firstOrNull { it.goal != null }?.goal?.name,
            silent = running.any { s -> pulses[s.id].let { it?.trouble != null && now - (it.sentAt ?: s.since) > 120_000 } },
            chip = settings.chip,
        )
    }

    fun build(face: LiveFace): Notification {
        val sharing = face.shares > 0
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(shades().tint)
            .setContentTitle(face.title)
            .setContentText(listOfNotNull(sharingLine(face), face.under).joinToString(" · ").ifEmpty { null })
            .setSubText(if (sharing) sharingLine(face) else face.under)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
            .setContentIntent(open(ACTION_HERE, 20))
            .setCategory(if (sharing) NotificationCompat.CATEGORY_LOCATION_SHARING else NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            // On a locked phone that hides what is private, only that it is on.
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(shades().tint).setContentTitle(say(if (sharing) R.string.sharing_on else R.string.live_position)).build())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setRequestPromotedOngoing(true)
        if (sharing) builder.addAction(0, say(R.string.share_stop), PositionService.order(context, PositionService.ACTION_STOP_SHARES, 21)).addAction(0, say(R.string.share_see), open(ACTION_SHARE, 22))
        else builder.addAction(0, say(R.string.share_live), open(ACTION_SHARE, 22)).addAction(0, say(R.string.hide), PositionService.order(context, PositionService.ACTION_HIDE, 23))
        if (Build.VERSION.SDK_INT >= 37) return measured(builder.build(), face)
        chip(face)?.let(builder::setShortCriticalText)
        return builder.setStyle(NotificationCompat.BigTextStyle().bigText(lines(face))).build()
    }

    private fun sharingLine(face: LiveFace): String? = when {
        face.shares == 0 -> null
        face.silent -> say(R.string.sharing_silent)
        face.goal != null -> say(R.string.sharing_until_there, face.goal) + watching(face)
        else -> say(R.string.sharing_on) + watching(face)
    }

    private fun watching(face: LiveFace) = if (face.viewers == 0) "" else " · " + context.resources.getQuantityString(R.plurals.watching, face.viewers, face.viewers)

    @RequiresApi(37)
    private fun measured(plain: Notification, face: LiveFace): Notification {
        val style = Notification.MetricStyle()
        val shown = ArrayList<String>()
        fun add(key: String, value: Notification.Metric.MetricValue, label: Int) {
            if (shown.size == 3) return
            style.addMetric(Notification.Metric(value, say(label)))
            shown += key
        }
        val clock = Notification.Metric.TimeDifference.FORMAT_ADAPTIVE
        if (face.shares > 0) {
            face.until?.let { add("end", Notification.Metric.TimeDifference.forTimer(Instant.ofEpochMilli(it), clock), R.string.metric_left) }
            if (face.viewers > 0) add("viewers", Notification.Metric.FixedInt(face.viewers), R.string.metric_viewers)
        }
        if (face.speed != null) add("speed", Notification.Metric.FixedInt(face.speed, pace), R.string.speed)
        else if (face.still != null) add("still", Notification.Metric.TimeDifference.forStopwatch(Instant.ofEpochMilli(face.still), clock), R.string.metric_still)
        if (face.height != null) add("height", Notification.Metric.FixedInt(face.height, meter), R.string.metric_height)
        if (face.accuracy != null) add("accuracy", Notification.Metric.FixedText("±${face.accuracy}", meter), R.string.accuracy)
        if (shown.isEmpty()) return plain
        // The chip: what was chosen, or what matters most now.
        val first = when (face.chip) { Chip.Speed -> "speed"; Chip.Altitude -> "height"; Chip.Accuracy -> "accuracy"; Chip.Auto -> if ("end" in shown) "end" else if ("speed" in shown) "speed" else "accuracy" }
        style.setCriticalMetric(shown.indexOf(first).takeIf { it >= 0 } ?: shown.indexOf("accuracy").takeIf { it >= 0 } ?: 0)
        return Notification.Builder.recoverBuilder(context, plain).setStyle(style).build()
    }

    private fun chip(face: LiveFace): String? {
        val speed = face.speed?.let { "$it\u00A0$pace" }
        val accuracy = face.accuracy?.let { "±$it\u00A0$meter" }
        return when (face.chip) { Chip.Speed -> speed ?: accuracy; Chip.Altitude -> face.height?.let { "$it\u00A0$meter" }; Chip.Accuracy -> accuracy; Chip.Auto -> speed ?: accuracy }
    }

    /** Before Android 17, the same figures as text. */
    private fun lines(face: LiveFace): String = listOfNotNull(
        listOfNotNull(sharingLine(face), face.until?.let { say(R.string.until_time, format().time(Instant.ofEpochMilli(it))) }).joinToString(" · ").ifEmpty { null },
        face.under,
        listOfNotNull(
            face.speed?.let { "$it\u00A0$pace" }, face.still?.let { say(R.string.here_since, format().time(Instant.ofEpochMilli(it))) },
            face.height?.let { "$it\u00A0$meter" }, face.accuracy?.let { "±$it\u00A0$meter" },
        ).joinToString(" · ").ifEmpty { null },
    ).joinToString("\n")

    /** Said once, when a share ends without being stopped by hand. */
    fun over(s: Share): Notification = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification).setColor(shades().tint)
        .setContentTitle(if (s.why == Ending.Arrived) say(R.string.share_over_arrived, s.goal?.name.orEmpty()) else say(R.string.share_over))
        .setContentText(when (s.why) { Ending.Refused -> say(R.string.share_over_refused); Ending.Expired -> say(R.string.share_over_time); else -> say(R.string.share_over_about) })
        .setAutoCancel(true).setSilent(true).setTimeoutAfter(6 * 3_600_000)
        .setContentIntent(open(ACTION_SHARE, 24))
        .build()

    private fun open(action: String, code: Int): PendingIntent =
        PendingIntent.getActivity(context, code, Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        const val CHANNEL = "live"

        /** Opens the card of one's own position, or that of the shares. */
        const val ACTION_HERE = "org.beyondmaps.HERE"
        const val ACTION_SHARE = "org.beyondmaps.SHARE"
    }
}
