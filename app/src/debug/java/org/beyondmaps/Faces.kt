package org.beyondmaps

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.launch

/** For the lab build: the notifications of the app alone, drawn as the system draws them, away from everyone else's. */
@SuppressLint("NewApi")
class Faces : Activity() {
    override fun onResume() {
        super.onResume()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 160, 40, 40) }
        for (n in getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }) {
            val b = Notification.Builder.recoverBuilder(this, n)
            list.addView(TextView(this).apply { text = "${n.channelId} promoted=${n.flags and Notification.FLAG_PROMOTED_ONGOING != 0} can=${n.hasPromotableCharacteristics()} short=${n.shortCriticalText}"; setPadding(0, 30, 0, 10) })
            val dp = resources.displayMetrics.density
            for ((views, tall) in listOf(b.createContentView() to 92, b.createBigContentView() to 260)) if (views != null) list.addView(views.apply(this, list).apply { setBackgroundColor(0xFF2B2A30.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (tall * dp).toInt()).apply { topMargin = 24 })
        }
        setContentView(ScrollView(this).apply { addView(list); setBackgroundColor(0xFF1B1A1F.toInt()) })
        // The widget of departures, at its sizes.
        val graph = (application as BeyondMapsApp).graph
        graph.scope.launch {
            val faces = org.beyondmaps.widget.DeparturesWidget.lab(this@Faces, graph)
            runOnUiThread {
                val dp = resources.displayMetrics.density
                for ((views, tall) in faces) list.addView(views.apply(this@Faces, list), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (tall * dp).toInt()).apply { topMargin = 30 })
            }
        }
    }
}
