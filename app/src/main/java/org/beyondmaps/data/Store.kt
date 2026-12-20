package org.beyondmaps.data

import android.content.SharedPreferences
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Units
import org.beyondmaps.core.Waypoint
import org.beyondmaps.palette.Palettes
import java.io.File
import java.io.IOException
import java.util.UUID

enum class Role { Home, Work, Favorite, /** Where the car or the bike was left. */ Parked }

/** A place the person keeps: the name they gave it, where it is and what it is. */
@Serializable
data class SavedPlace(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val position: LatLon,
    val kind: Kind = Kind.Place,
    val role: Role = Role.Favorite,
    val where: String? = null,
    /** Seconds since 1970, as in the file of favorites (Exchange). */
    val created: Long = System.currentTimeMillis() / 1000,
    /** When it was last changed, in milliseconds: the latest wins when the phone and the web both did. */
    val updatedAt: Long = created * 1000,
    /** Removed, and remembered as such for a while: the web has to hear of it. */
    val deleted: Boolean = false,
)

/** Something looked for or looked at lately: a text, or a place. */
@Serializable
data class Recent(
    val text: String,
    val position: LatLon? = null,
    val kind: Kind? = null,
    val where: String? = null,
    val at: Long = System.currentTimeMillis(),
)

/** A list kept in a file of the app, written whole at each change. */
class ListFile<T>(private val file: File, item: KSerializer<T>, private val scope: CoroutineScope) {
    private val serializer = ListSerializer(item)
    private val _items = MutableStateFlow(read())
    val items: StateFlow<List<T>> = _items.asStateFlow()

    private fun read(): List<T> = try {
        JSON.decodeFromString(serializer, AtomicFile(file).readFully().decodeToString())
    } catch (e: IOException) {
        emptyList()
    } catch (e: IllegalArgumentException) {
        // A file that cannot be read is set aside, not overwritten.
        file.renameTo(File(file.path + ".unreadable"))
        emptyList()
    }

    fun change(transform: (List<T>) -> List<T>) {
        _items.update(transform)
        scope.launch(Dispatchers.IO) { write() }
    }

    @Synchronized
    private fun write() {
        val target = AtomicFile(file)
        val out = target.startWrite()
        try {
            out.write(JSON.encodeToString(serializer, _items.value).encodeToByteArray())
            target.finishWrite(out)
        } catch (e: IOException) {
            target.failWrite(out)
        }
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}

class SavedPlaces(dir: File, scope: CoroutineScope) {
    private val file = ListFile(File(dir, "saved.json"), SavedPlace.serializer(), scope)

    /** Those removed lately included. */
    val all get() = file.items
    private val _items = MutableStateFlow(shown(file.items.value))
    val items: StateFlow<List<SavedPlace>> = _items.asStateFlow()

    private fun shown(list: List<SavedPlace>) = list.filterNot { it.deleted }

    private fun change(transform: (List<SavedPlace>) -> List<SavedPlace>) {
        file.change(transform)
        _items.value = shown(file.items.value)
    }

    /** Takes the places as they are after those of the web were merged in. */
    fun take(merged: List<SavedPlace>) {
        if (merged != file.items.value) change { merged }
    }

    fun at(position: LatLon): SavedPlace? = items.value.filter { Geodesy.quick(it.position, position) < 25 }.minByOrNull { Geodesy.quick(it.position, position) }

    fun save(place: SavedPlace) = change { list ->
        val now = System.currentTimeMillis()
        // One home, one work: a new one replaces the old.
        list.filterNot { it.id == place.id }.map { if (!it.deleted && place.role != Role.Favorite && it.role == place.role) it.copy(deleted = true, updatedAt = now) else it } + place.copy(updatedAt = now)
    }

    fun remove(id: String) = change { list -> list.map { if (it.id == id) it.copy(deleted = true, updatedAt = System.currentTimeMillis()) else it } }

    /** Adds the points that are not already there; returns how many. */
    fun import(points: List<Waypoint>): Int {
        var added = 0
        change { list ->
            added = 0
            val out = list.toMutableList()
            for (p in points) {
                if (out.any { !it.deleted && it.name == p.name && Geodesy.quick(it.position, p.position) < 5 }) continue
                out += SavedPlace(name = p.name, position = p.position, created = p.created ?: (System.currentTimeMillis() / 1000))
                added++
            }
            out
        }
        return added
    }

    fun export(): List<Waypoint> = items.value.filter { it.role != Role.Parked }.map { Waypoint(it.name, it.position, it.created) }

    companion object {
        private const val REMEMBERED_MS = 90L * 24 * 3_600_000

        /** Two lists of the same places, changed apart: of each place, its latest state. */
        fun merge(here: List<SavedPlace>, there: List<SavedPlace>, now: Long = System.currentTimeMillis()): List<SavedPlace> {
            val latest = LinkedHashMap<String, SavedPlace>()
            for (p in here + there) latest[p.id].let { if (it == null || p.updatedAt > it.updatedAt) latest[p.id] = p }
            // Home set on both sides: the last one set is home.
            for (role in listOf(Role.Home, Role.Work, Role.Parked)) latest.values.filter { !it.deleted && it.role == role }.sortedByDescending { it.updatedAt }.drop(1).forEach { latest[it.id] = it.copy(deleted = true) }
            return latest.values.filterNot { it.deleted && now - it.updatedAt > REMEMBERED_MS }
        }
    }
}

class Recents(dir: File, scope: CoroutineScope) {
    private val file = ListFile(File(dir, "recents.json"), Recent.serializer(), scope)
    val items get() = file.items

    fun add(recent: Recent) = file.change { list ->
        (listOf(recent) + list.filterNot { r ->
            val here = r.position
            val there = recent.position
            if (here != null && there != null) Geodesy.quick(here, there) < 30 && r.text == recent.text else here == null && there == null && r.text.equals(recent.text, ignoreCase = true)
        }).take(40)
    }

    fun remove(recent: Recent) = file.change { it - recent }
    fun clear() = file.change { emptyList() }
}

enum class ThemeChoice { System, Light, Dark }
enum class VoiceChoice { Full, Alerts, Off }

/** How closely trips are recorded: a position every so many milliseconds, handed over at most this late. */
enum class Detail(val everyMs: Long, val delayMs: Long) { Light(30_000, 120_000), Normal(10_000, 30_000), Fine(3_000, 0) }

/** Whose map is drawn. */
enum class BaseMap { Mapbox, Here, TomTom, Esri }

/** What the map is for at the moment. */
enum class MapView { Explore, Drive, Transit, Satellite }

/** What the status bar says of the position. */
enum class Chip { /** The speed on the way, the accuracy at rest. */ Auto, Speed, Altitude, Accuracy }

data class Settings(
    val theme: ThemeChoice = ThemeChoice.System,
    /** The colors of the app, by the name of their theme. */
    val palette: String = Palettes.default.id,
    val units: Units = Units.Metric,
    val voice: VoiceChoice = VoiceChoice.Full,
    val avoid: Set<Avoid> = emptySet(),
    val base: BaseMap = BaseMap.Mapbox,
    val view: MapView = MapView.Explore,
    val buildings: Boolean = true,
    val mode: TravelMode = TravelMode.Drive,
    val stayFree: Boolean = true,
    val technical: Boolean = true,
    /** Positions are recorded for the history. */
    val history: Boolean = false,
    val historyDetail: Detail = Detail.Normal,
    /** Months kept; 0: all. */
    val historyKeep: Int = 0,
    /** The addresses of the places of the history are asked for. */
    val historyNames: Boolean = true,
    /** The position stays in sight with the app closed: on the lock screen and in the status bar. */
    val live: Boolean = false,
    val chip: Chip = Chip.Auto,
    /** What the people it is shared with learn besides the position. */
    val shareName: String = "",
    val shareAddress: Boolean = true,
    val shareBattery: Boolean = true,
    /** Their picture, on the page their friends open: nowhere else does it stand for the position. */
    val sharePicture: Boolean = true,
    /** The person's own page on the web shows where this phone is. */
    val onWeb: Boolean = false,
    /** The map along a trip is fetched when it begins, for where there is no network. */
    val keepTrips: Boolean = true,
    /** The last year that was not to be offered on the home card any more. */
    val yearHidden: Int = 0,
    /** What their car runs on, for the CO₂ of a drive. */
    val car: org.beyondmaps.core.Emissions.Car = org.beyondmaps.core.Emissions.Car.Combustion,
    /** Up close, the map shows the places of HERE, TomTom and Esri that Mapbox does not know. */
    val places: Boolean = true,
    /** The weather nobody asked for, on the map and where a way ends: AccuWeather is told those places, by squares of some five kilometers. */
    val weather: Boolean = true,
)

class SettingsStore(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<Settings> = _state.asStateFlow()

    private inline fun <reified E : Enum<E>> choice(key: String, default: E): E =
        prefs.getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    private fun load(): Settings {
        val d = Settings()
        return Settings(
            theme = choice("theme", d.theme),
            palette = prefs.getString("palette", null) ?: d.palette,
            units = choice("units", d.units),
            voice = choice("voice", d.voice),
            avoid = prefs.getStringSet("avoid", emptySet()).orEmpty().mapNotNull { n -> Avoid.entries.firstOrNull { it.name == n } }.toSet(),
            base = choice("base", d.base),
            view = choice("view", d.view),
            buildings = prefs.getBoolean("buildings", d.buildings),
            places = prefs.getBoolean("places", d.places),
            weather = prefs.getBoolean("weather", d.weather),
            mode = choice("mode", d.mode),
            stayFree = prefs.getBoolean("stayFree", d.stayFree),
            technical = prefs.getBoolean("technical", d.technical),
            history = prefs.getBoolean("history", d.history),
            historyDetail = choice("historyDetail", d.historyDetail),
            historyKeep = prefs.getInt("historyKeep", d.historyKeep),
            historyNames = prefs.getBoolean("historyNames", d.historyNames),
            live = prefs.getBoolean("live", d.live),
            chip = choice("chip", d.chip),
            sharePicture = prefs.getBoolean("sharePicture", d.sharePicture),
            shareName = prefs.getString("shareName", d.shareName).orEmpty(),
            shareAddress = prefs.getBoolean("shareAddress", d.shareAddress),
            shareBattery = prefs.getBoolean("shareBattery", d.shareBattery),
            onWeb = prefs.getBoolean("onWeb", d.onWeb),
            keepTrips = prefs.getBoolean("keepTrips", d.keepTrips),
            yearHidden = prefs.getInt("yearHidden", d.yearHidden),
            car = choice("car", d.car),
        )
    }

    fun change(transform: (Settings) -> Settings) {
        _state.update(transform)
        val s = _state.value
        prefs.edit()
            .putString("theme", s.theme.name).putString("palette", s.palette).putString("units", s.units.name).putString("voice", s.voice.name)
            .putStringSet("avoid", s.avoid.map { it.name }.toSet())
            .putString("base", s.base.name).putString("view", s.view.name).putBoolean("buildings", s.buildings).putBoolean("places", s.places).putBoolean("weather", s.weather)
            .putString("mode", s.mode.name).putBoolean("stayFree", s.stayFree).putBoolean("technical", s.technical)
            .putBoolean("history", s.history).putString("historyDetail", s.historyDetail.name).putInt("historyKeep", s.historyKeep).putBoolean("historyNames", s.historyNames)
            .putBoolean("live", s.live).putString("chip", s.chip.name).putBoolean("sharePicture", s.sharePicture)
            .putString("shareName", s.shareName).putBoolean("shareAddress", s.shareAddress).putBoolean("shareBattery", s.shareBattery).putBoolean("onWeb", s.onWeb).putBoolean("keepTrips", s.keepTrips).putInt("yearHidden", s.yearHidden)
            .putString("car", s.car.name)
            .apply()
    }
}
