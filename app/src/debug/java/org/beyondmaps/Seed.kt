package org.beyondmaps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TimelineFile
import org.beyondmaps.data.Critic
import org.beyondmaps.data.Product
import java.io.File

/**
 * For the lab build, over adb: puts a made-up history in. The file goes in the app's folder on the shared storage.
 *
 * `am broadcast -a org.beyondmaps.SEED -n org.beyondmaps.lab/org.beyondmaps.Seed --es file seed.json`
 * imports it; with `--ez replay true` it goes through the recorder, as if the phone were moving.
 */
class Seed : BroadcastReceiver() {
    companion object {
        private var walking: kotlinx.coroutines.Job? = null

        /** `--es walk "lat,lon,accuracy,speed;…" --ei every 2000`: the phone goes there, one point after the other, then stays. */
        fun walk(graph: Graph, text: String, every: Long) {
            val way = text.split(';').map { p -> p.split(',').map { it.toDouble() } }
            graph.location.sift = { it.provider == "lab" }
            walking?.cancel()
            walking = graph.scope.launch {
                var i = 0
                while (true) {
                    val p = way[minOf(i, way.lastIndex)]
                    val next = way.getOrNull(i + 1)
                    val still = i >= way.lastIndex
                    graph.location.accept(android.location.Location("lab").apply {
                        latitude = p[0]; longitude = p[1]; accuracy = (p.getOrNull(2) ?: 5.0).toFloat(); speed = if (still) 0f else (p.getOrNull(3) ?: 1.4).toFloat(); altitude = 8.0
                        if (next != null) bearing = org.beyondmaps.core.Geodesy.bearing(LatLon(p[0], p[1]), LatLon(next[0], next[1])).toFloat()
                        time = System.currentTimeMillis(); elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                    })
                    i++
                    delay(if (still) 10_000 else every)
                }
            }
        }
    }

    /** Writes what becomes of the network and of the map kept for it. */
    private fun watch(graph: Graph) {
        graph.scope.launch { graph.network.online.collect { Log.i("Seed", "online $it") } }
        graph.scope.launch { graph.network.gone.collect { Log.i("Seed", "gone $it") } }
        graph.scope.launch { graph.offline.trip.collect { Log.i("Seed", "trip $it") } }
        graph.scope.launch { graph.offline.coming.collect { Log.i("Seed", "coming ${it.values}") } }
        graph.scope.launch { graph.offline.areas.collect { l -> Log.i("Seed", "areas ${l.map { "${it.name} ${it.bytes / 1000} kB" }}") } }
    }

    private fun ride(graph: Graph, speed: Double, from: Double) {
        walking?.cancel()
        graph.location.sift = { it.provider == "lab" }
        walking = graph.scope.launch {
            val line = graph.conductor.state.value?.route?.geometry ?: return@launch
            var along = from
            while (true) {
                var left = along
                var i = 1
                while (i < line.lastIndex) {
                    val d = org.beyondmaps.core.Geodesy.quick(line[i - 1], line[i])
                    if (left <= d) break
                    left -= d
                    i++
                }
                val (a, b) = line[i - 1] to line[i]
                val d = org.beyondmaps.core.Geodesy.quick(a, b)
                val p = org.beyondmaps.core.Geodesy.between(a, b, if (d > 0) (left / d).coerceIn(0.0, 1.0) else 0.0)
                graph.location.accept(android.location.Location("lab").apply {
                    latitude = p.lat; longitude = p.lon; accuracy = 4f; this.speed = speed.toFloat(); altitude = 8.0
                    bearing = org.beyondmaps.core.Geodesy.bearing(a, b).toFloat()
                    time = System.currentTimeMillis(); elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                })
                along += speed
                delay(1_000)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as BeyondMapsApp).graph
        intent.getStringExtra("reviews")?.let { names -> return tryReviews(graph, names.split(';'), intent.getStringExtra("near")) }
        if (intent.getBooleanExtra("watch", false)) return watch(graph)
        // `--es lines lines.json`: the lines the made-up rides were taken on.
        intent.getStringExtra("lines")?.let { name ->
            graph.scope.launch {
                val all = kotlinx.serialization.json.Json.parseToJsonElement(File(context.getExternalFilesDir(null), name).readText()) as kotlinx.serialization.json.JsonArray
                fun color(t: String) = t.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
                graph.history.remark(all.map { r ->
                    fun s(k: String) = ((r as kotlinx.serialization.json.JsonObject)[k] as kotlinx.serialization.json.JsonPrimitive).content
                    org.beyondmaps.core.Remark(s("start").toLong(), s("stop").toLong(), travel = org.beyondmaps.core.Travel.Transit, line = org.beyondmaps.core.LineSign(s("line"), color(s("color")), color(s("ink"))))
                }, own = false)
                Log.i("Seed", "${all.size} lines")
            }
            return
        }
        // `--ef ride 14`: along the trip under way, at so many meters per second, from `--ei from` meters on.
        if (intent.hasExtra("ride")) return ride(graph, intent.getFloatExtra("ride", 14f).toDouble(), intent.getIntExtra("from", 0).toDouble())
        intent.getStringExtra("offline")?.let { ends -> return TryOffline.run(graph, ends, intent.getIntExtra("min", 0), intent.getIntExtra("max", 16), intent.getStringExtra("id") ?: "try", intent.getStringExtra("only")) }
        intent.getStringExtra("invite")?.let { text -> graph.scope.launch { Log.i("Seed", runCatching { "linked to ${graph.accounts.accept(org.beyondmaps.live.Invitation.parse(text)!!).host}" }.getOrElse { it.toString() }) }; return }
        intent.getStringExtra("site")?.let { s -> graph.scope.launch { Log.i("Seed", runCatching { "linked to ${graph.accounts.link(s, intent.getStringExtra("password").orEmpty()).host}" }.getOrElse { it.toString() }) }; return }
        // `--ef tale 1.2`: the pages of the year are held at that many seconds, to be looked at; under 0 they go by again.
        if (intent.hasExtra("tale")) return intent.getFloatExtra("tale", -1f).let { org.beyondmaps.ui.taleHeld = it.takeIf { t -> t >= 0f } }
        intent.getStringExtra("theme")?.let { v -> graph.settings.change { it.copy(theme = org.beyondmaps.data.ThemeChoice.valueOf(v)) }; return }
        intent.getStringExtra("units")?.let { v -> graph.settings.change { it.copy(units = org.beyondmaps.core.Units.valueOf(v)) }; return }
        intent.getStringExtra("view")?.let { v -> graph.settings.change { it.copy(view = org.beyondmaps.data.MapView.valueOf(v)) }; return }
        intent.getStringExtra("home")?.let { p -> val (lat, lon) = p.split(',').map { it.toDouble() }; graph.saved.save(org.beyondmaps.data.SavedPlace(name = "Home", position = LatLon(lat, lon), kind = org.beyondmaps.core.Kind.Address, role = org.beyondmaps.data.Role.Home)); return }
        // `--es keep "Home|51.5074,-0.1278|Home|9 High Street…;…"`: places kept.
        intent.getStringExtra("keep")?.let { list ->
            for (p in list.split(';')) {
                val (name, at, role, where) = p.split('|')
                val (lat, lon) = at.split(',').map { it.toDouble() }
                graph.saved.save(org.beyondmaps.data.SavedPlace(name = name, position = LatLon(lat, lon), kind = if (role == "Favorite") org.beyondmaps.core.Kind.Food else org.beyondmaps.core.Kind.Address, role = org.beyondmaps.data.Role.valueOf(role), where = where))
            }
            return
        }
        intent.getStringExtra("walk")?.let { way ->
            val every = intent.getIntExtra("every", 2000)
            // Kept for the next start too: the lab never shows where the phone really is.
            context.getSharedPreferences("seed", Context.MODE_PRIVATE).edit().putString("walk", way).putInt("every", every).commit()
            return walk(graph, way, every.toLong())
        }
        val file = File(context.getExternalFilesDir(null), intent.getStringExtra("file") ?: "seed.json")
        val replay = intent.getBooleanExtra("replay", false)
        graph.scope.launch {
            val done = runCatching {
                if (!replay) graph.days.import(file.inputStream())
                else {
                    val marks = ArrayList<org.beyondmaps.core.Mark>()
                    TimelineFile.read(file.reader()) { marks += it.marks }
                    graph.recorder.start()
                    marks.sortedBy { it.time }.onEach { graph.recorder.accept(it) }.size
                }
            }
            Log.i("Seed", "$done")
        }
    }

    /** `--es reviews "name;name" --es near "lat,lon"`: asks the review sites about places around a point, as opening their card does. */
    private fun tryReviews(graph: Graph, names: List<String>, around: String?) {
        val near = around?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.takeIf { it.size == 2 }?.let { LatLon.of(it[0], it[1]) }
        if (near == null) {
            Log.w("Seed", "reviews: --es near \"lat,lon\" is missing")
            return
        }
        graph.scope.launch {
            for (name in names) {
                val found = graph.places.search(name, near).first { !it.waiting }.places.firstOrNull() ?: continue
                val place = graph.places.describe(found).best
                val said = Critic.entries.map { c -> c.label to runCatching { if (graph.reviews.covers(c, place.kind)) graph.reviews.about(c, place)?.let { "${it.rating} (${it.count})" } else "not asked" }.getOrElse { it.toString() } }
                Log.i("Seed", "${place.kind} ${place.name} | ${place.address.line} ${place.address.postcode} | $said | left ${graph.quota.left(Product.TripadvisorContent)}")
                delay(1_500)
            }
            Log.i("Seed", "reviews done")
        }
    }
}

/** The made-up position is there from the first moment, however the lab was started: by a car, by its widget… */
class SeedStart : android.content.ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context ?: return false
        val prefs = context.getSharedPreferences("seed", Context.MODE_PRIVATE)
        val way = prefs.getString("walk", null) ?: return true
        // After the app itself has begun, before anything else it was started for.
        android.os.Handler(android.os.Looper.getMainLooper()).postAtFrontOfQueue { Seed.walk((context.applicationContext as BeyondMapsApp).graph, way, prefs.getInt("every", 4_000).toLong()) }
        return true
    }

    override fun query(uri: android.net.Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
    override fun getType(uri: android.net.Uri) = null
    override fun insert(uri: android.net.Uri, values: android.content.ContentValues?) = null
    override fun delete(uri: android.net.Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, args: Array<String>?) = 0
}
