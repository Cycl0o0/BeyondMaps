package org.beyondmaps.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.LineSign
import org.beyondmaps.core.Mark
import org.beyondmaps.core.Remark
import org.beyondmaps.core.Travel
import kotlin.math.roundToInt

/** The name found for a spot, kept so that it is asked for once. */
data class Known(val at: LatLon, val name: String, val where: String?, val kind: Kind)

/**
 * The recorded positions, in a database of the app: on this phone only, and left out of backups. What the person says
 * of them (the name of a place, the way of a trip) is kept apart from what was measured.
 */
class History(context: Context) {
    private val helper = object : SQLiteOpenHelper(context, "history.db", null, 1) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.enableWriteAheadLogging()
            // What is erased is overwritten, not only forgotten.
            db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
        }

        override fun onCreate(db: SQLiteDatabase) {
            // Positions in ten-millionths of a degree (about 1 cm), the rest in tenths.
            db.execSQL("CREATE TABLE mark (time INTEGER PRIMARY KEY, lat INTEGER NOT NULL, lon INTEGER NOT NULL, accuracy INTEGER, altitude INTEGER, speed INTEGER)")
            db.execSQL("CREATE TABLE remark (id INTEGER PRIMARY KEY, start INTEGER NOT NULL, stop INTEGER NOT NULL, lat INTEGER, lon INTEGER, name TEXT, place TEXT, kind TEXT, travel TEXT, line TEXT, color INTEGER, ink INTEGER, own INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX remark_time ON remark (start, stop)")
            db.execSQL("CREATE TABLE known (lat INTEGER NOT NULL, lon INTEGER NOT NULL, name TEXT NOT NULL, place TEXT, kind TEXT NOT NULL, PRIMARY KEY (lat, lon))")
        }

        override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit
    }

    private val _changes = MutableStateFlow(0L)

    /** Moves each time something is written or erased. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    /** Moves when something is said of the positions, or some are erased: what was told of them before no longer holds. */
    @Volatile
    var said = 0L
        private set

    private suspend fun <T> read(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) { block(helper.readableDatabase) }

    private suspend fun <T> write(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        val db = helper.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            block(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }.also { _changes.update { it + 1 } }

    private fun Double.e7() = Math.round(this * 1e7)
    private fun Cursor.point(lat: Int, lon: Int): LatLon? = if (isNull(lat) || isNull(lon)) null else LatLon(getLong(lat) / 1e7, getLong(lon) / 1e7)
    private fun Cursor.tenths(i: Int): Float? = if (isNull(i)) null else getInt(i) / 10f
    private fun Cursor.textOrNull(i: Int): String? = if (isNull(i)) null else getString(i)

    // ----- Positions -----

    suspend fun add(marks: List<Mark>) = write { db ->
        db.compileStatement("INSERT OR REPLACE INTO mark (time, lat, lon, accuracy, altitude, speed) VALUES (?, ?, ?, ?, ?, ?)").use { s ->
            for (m in marks) {
                s.bindLong(1, m.time)
                s.bindLong(2, m.at.lat.e7())
                s.bindLong(3, m.at.lon.e7())
                listOf(m.accuracyM, m.altitudeM, m.speed).forEachIndexed { i, v -> if (v == null || !v.isFinite()) s.bindNull(4 + i) else s.bindLong(4 + i, (v * 10).roundToInt().toLong()) }
                s.executeInsert()
            }
        }
    }

    suspend fun marks(from: Long, to: Long): List<Mark> = read { db ->
        db.rawQuery("SELECT time, lat, lon, accuracy, altitude, speed FROM mark WHERE time BETWEEN ? AND ? ORDER BY time", arrayOf("$from", "$to")).use { c ->
            ArrayList<Mark>(c.count).apply { while (c.moveToNext()) add(Mark(c.getLong(0), c.point(1, 2)!!, c.tenths(3), c.tenths(4), c.tenths(5))) }
        }
    }

    /** The first and the last position kept, and how many there are. */
    suspend fun extent(): Triple<Long, Long, Long>? = read { db ->
        db.rawQuery("SELECT MIN(time), MAX(time), COUNT(*) FROM mark", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) Triple(c.getLong(0), c.getLong(1), c.getLong(2)) else null }
    }

    /** Erases a stretch of time: its positions, and what was said of it. */
    suspend fun erase(from: Long, to: Long) = write { db ->
        db.delete("mark", "time BETWEEN ? AND ?", arrayOf("$from", "$to"))
        db.delete("remark", "start >= ? AND stop <= ?", arrayOf("$from", "$to"))
        said++
    }

    suspend fun eraseAll() {
        write { db -> for (t in listOf("mark", "remark", "known")) db.delete(t, null, null) }
        said++
        withContext(Dispatchers.IO) { helper.writableDatabase.execSQL("VACUUM") }
    }

    // ----- What is said of them -----

    /** [own]: said by the person in the app, which then also names the same spot on other days. */
    suspend fun remark(remarks: List<Remark>, own: Boolean) = write { db ->
        said++
        for (r in remarks) {
            // A new word on the same time replaces the one before.
            val what = if (r.travel != null) "travel" else "name"
            // Looked for among the days around: a file may bring thousands of them.
            db.delete("remark", "$what IS NOT NULL AND start > ? AND start < ? AND stop > ? AND own <= ?", arrayOf("${r.from - 8 * 86_400_000L}", "${r.to - 1}", "${r.from + 1}", if (own) "1" else "0"))
            db.insert("remark", null, ContentValues().apply {
                put("start", r.from)
                put("stop", r.to)
                r.at?.let { put("lat", it.lat.e7()); put("lon", it.lon.e7()) }
                put("name", r.name)
                put("place", r.where)
                put("kind", r.kind?.name)
                put("travel", r.travel?.name)
                put("line", r.line?.name)
                put("color", r.line?.color)
                put("ink", r.line?.ink)
                put("own", if (own) 1 else 0)
            })
        }
    }

    private fun Cursor.remark() = Remark(getLong(0), getLong(1), point(2, 3), textOrNull(4), textOrNull(5), textOrNull(6)?.let { k -> Kind.entries.firstOrNull { it.name == k } }, textOrNull(7)?.let { t -> Travel.entries.firstOrNull { it.name == t } }, textOrNull(8)?.let { LineSign(it, if (isNull(9)) null else getInt(9), if (isNull(10)) null else getInt(10)) })

    suspend fun remarks(from: Long, to: Long): List<Remark> = read { db ->
        db.rawQuery("SELECT start, stop, lat, lon, name, place, kind, travel, line, color, ink FROM remark WHERE start < ? AND stop > ? ORDER BY start", arrayOf("$to", "$from")).use { c -> buildList { while (c.moveToNext()) add(c.remark()) } }
    }

    /** What the person called the spot on another day. */
    suspend fun called(at: LatLon): Remark? = read { db ->
        val (a, b) = LatLon(at.lat - 0.0008, at.lon - 0.0012) to LatLon(at.lat + 0.0008, at.lon + 0.0012)
        db.rawQuery(
            "SELECT start, stop, lat, lon, name, place, kind, travel, line, color, ink FROM remark WHERE own = 1 AND name IS NOT NULL AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? ORDER BY start DESC LIMIT 40",
            arrayOf("${a.lat.e7()}", "${b.lat.e7()}", "${a.lon.e7()}", "${b.lon.e7()}"),
        ).use { c -> buildList { while (c.moveToNext()) add(c.remark()) } }.filter { it.at != null && Geodesy.quick(it.at, at) < 60 }.minByOrNull { Geodesy.quick(it.at!!, at) }
    }

    /** A trip the person said how it was made: where it began and ended, and what they said. */
    private class Habit(val from: LatLon, val to: LatLon, val said: Remark)

    /** Read once, until something else is said: a year asks for them a thousand times, from several months at once. */
    @Volatile
    private var habits: Pair<Long, List<Habit>>? = null

    private suspend fun habits(): List<Habit> {
        val at = said
        habits?.takeIf { it.first == at }?.let { return it.second }
        return read { db ->
            db.rawQuery("SELECT start, stop, lat, lon, name, place, kind, travel, line, color, ink FROM remark WHERE own = 1 AND travel IS NOT NULL ORDER BY start DESC LIMIT 200", null).use { c -> buildList { while (c.moveToNext()) add(c.remark()) } }
                .mapNotNull { r ->
                    db.rawQuery("SELECT lat, lon FROM mark WHERE time BETWEEN ? AND ? ORDER BY time", arrayOf("${r.from}", "${r.to}")).use { c ->
                        if (!c.moveToFirst()) null else c.point(0, 1)!!.let { a -> c.moveToLast(); Habit(a, c.point(0, 1)!!, r) }
                    }
                }
        }.also { habits = at to it }
    }

    /** The trips like this one, between the same two ends, that the person said how they were made. */
    suspend fun habit(from: LatLon, to: LatLon): Remark? {
        fun close(a: LatLon, b: LatLon) = Geodesy.quick(a, b) < 250
        return habits().firstOrNull { h -> close(h.from, from) && close(h.to, to) || close(h.from, to) && close(h.to, from) }?.said
    }

    // ----- Names found -----

    suspend fun known(at: LatLon): Known? = read { db ->
        db.rawQuery("SELECT lat, lon, name, place, kind FROM known WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?", arrayOf("${(at.lat - 0.0005).e7()}", "${(at.lat + 0.0005).e7()}", "${(at.lon - 0.0008).e7()}", "${(at.lon + 0.0008).e7()}"))
            .use { c -> buildList { while (c.moveToNext()) add(Known(c.point(0, 1)!!, c.getString(2), c.textOrNull(3), Kind.entries.firstOrNull { it.name == c.getString(4) } ?: Kind.Address)) } }
    }.filter { Geodesy.quick(it.at, at) < 35 }.minByOrNull { Geodesy.quick(it.at, at) }

    suspend fun learn(k: Known) = withContext(Dispatchers.IO) {
        helper.writableDatabase.insertWithOnConflict("known", null, ContentValues().apply {
            put("lat", k.at.lat.e7())
            put("lon", k.at.lon.e7())
            put("name", k.name)
            put("place", k.where)
            put("kind", k.kind.name)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }
}
