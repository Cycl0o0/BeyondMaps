package org.beyondmaps

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.beyondmaps.widget.PositionWidget

/** For the lab build: the widget in all its sizes, without touching the home screen. Needs `appwidget grantbind`. */
class Widgets : Activity() {
    private val host by lazy { AppWidgetHost(this, 77) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(if (intent.getBooleanExtra("day", false)) android.app.UiModeManager.MODE_NIGHT_NO else android.app.UiModeManager.MODE_NIGHT_YES)
        val manager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, PositionWidget::class.java)
        host.appWidgetIds.forEach(host::deleteAppWidgetId)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(30, 130, 30, 60) }
        for (s in listOf(SizeF(360f, 64f), SizeF(176f, 176f), SizeF(368f, 186f), SizeF(400f, 300f))) {
            val id = host.allocateAppWidgetId()
            if (!manager.bindAppWidgetIdIfAllowed(id, provider)) { Log.w("Seed", "widget not allowed"); continue }
            val view = host.createView(this, id, manager.getAppWidgetInfo(id))
            view.updateAppWidgetSize(Bundle(), listOf(s))
            val d = resources.displayMetrics.density
            list.addView(view, LinearLayout.LayoutParams((s.width * d).toInt(), (s.height * d).toInt()).apply { topMargin = 26 })
            view.setPadding(0, 0, 0, 0)
        }
        setContentView(FrameLayout(this).apply { setBackgroundColor(0xFF6B7F99.toInt()); addView(ScrollView(this@Widgets).apply { addView(list) }) })
    }

    override fun onStart() { super.onStart(); host.startListening() }
    override fun onStop() { super.onStop(); host.stopListening() }
}
