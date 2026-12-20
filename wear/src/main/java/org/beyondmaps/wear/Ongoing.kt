package org.beyondmaps.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

/** The trip under way, on the watch face and in the list of what is going on: a touch comes back to the map. */
object Ongoing {
    private const val CHANNEL = "guidance"
    private const val ID = 7

    @SuppressLint("MissingPermission")
    fun show(context: Context, shown: Phone.Shown, to: String?) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = NotificationManagerCompat.from(context)
        // Quiet: the wrist is tapped by the prompts themselves.
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.channel_guidance)).setVibrationEnabled(false).setSound(null, null).build(),
        )
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val g = shown.g
        val head = g.figure?.let { "$it ${g.unit.orEmpty()}".trim() } ?: g.title.orEmpty()
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(head)
            .setContentText(g.text)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        OngoingActivity.Builder(context, ID, builder)
            .setStaticIcon(R.drawable.ic_notification)
            .setTouchIntent(open)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setStatus(Status.Builder().addTemplate(listOf(head, g.text).filter { it.isNotBlank() }.joinToString(" · ")).build())
            .apply { to?.let { setTitle(context.getString(R.string.trip_to, it)) } }
            .build()
            .apply(context)
        manager.notify(ID, builder.build())
    }

    fun end(context: Context) = NotificationManagerCompat.from(context).cancel(ID)
}
