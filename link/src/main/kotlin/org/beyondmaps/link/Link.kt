package org.beyondmaps.link

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the phone and the watch say to each other, over the Data Layer of Wear OS. The phone keeps four items, which reach
 * the watch whenever it is near: the theme it wears, the way being guided, where one is on it, and the departures the
 * watch asked for. The watch sends two requests. Both apps have the same name and the same key: the Data Layer joins no
 * others.
 *
 * The phone writes everything the watch shows, in its own language and units: the watch only lays it out.
 */
object Link {
    /** Declared by the watch app: the phone sends nothing to a watch without it. */
    const val WATCH = "beyondmaps_watch"

    /** Declared by the phone app: where the watch sends its requests. */
    const val PHONE = "beyondmaps_phone"

    /** The theme chosen on the phone ([WatchLook]): the watch wears the same. */
    const val LOOK = "/beyondmaps/look"

    /** The way being guided ([WatchRoute]). Deleted when the trip ends. */
    const val ROUTE = "/beyondmaps/route"

    /** Where one is on it and what comes next ([WatchGuidance]), with the drawings of the banner. Deleted with the route. */
    const val GUIDANCE = "/beyondmaps/guidance"

    /** The next departures of the stop nearest the phone ([WatchBoard]). */
    const val BOARD = "/beyondmaps/board"

    /** The beginning of the paths of requests, watch to phone. */
    const val ASK = "/beyondmaps/ask"

    /** The departures around here, please ([Ask]). */
    const val ASK_BOARD = "$ASK/board"

    /** End the trip. */
    const val ASK_END = "$ASK/end"

    /** The keys of an item: its JSON, the drawing beside the words, and the arrow of the maneuver after. */
    const val JSON = "json"
    const val SIGN = "sign"
    const val THEN = "then"

    /** The tag of the phone's guidance notification: the watch shows its own instead. */
    const val BRIDGE_TAG = "guidance"

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun <T> write(serializer: KSerializer<T>, value: T): ByteArray = json.encodeToString(serializer, value).encodeToByteArray()

    /** Null when the bytes say nothing this version understands. */
    fun <T> read(serializer: KSerializer<T>, bytes: ByteArray?): T? =
        bytes?.let { runCatching { json.decodeFromString(serializer, it.decodeToString()) }.getOrNull() }
}

@Serializable
data class Spot(val lat: Double, val lon: Double)

@Serializable
enum class Mode { Drive, Walk, Cycle, Transit }

/** A stretch of the way, drawn in one manner: a ride in its line's color, a walk dotted, the rest in the route's own color. */
@Serializable
data class Stretch(
    /** Its line, as a polyline of 6 decimals ([Lines]). */
    val line: String,
    val walk: Boolean = false,
    /** ARGB, for a ride whose network gives one. */
    val color: Int? = null,
)

@Serializable
data class WatchRoute(
    /** When the trip began, the same for each way found on it: it tells a new trip from a way found again. */
    val trip: Long,
    val mode: Mode,
    /** Where it goes, by its name. */
    val to: String,
    val end: Spot,
    val stretches: List<Stretch>,
)

@Serializable
enum class Stage { Waiting, OnRoute, Rerouting, Lost, Arrived }

/** Which way a prompt turns: how the wrist is tapped. */
@Serializable
enum class Turn {
    Left, Right, Ahead, Arrive;

    companion object {
        /** From a maneuver in Mapbox's words: `turn` + `slight left`. A U-turn goes left, where one drives on the right. */
        fun of(type: String?, modifier: String?): Turn = when {
            type == "arrive" -> Arrive
            modifier == null -> Ahead
            modifier == "uturn" || "left" in modifier -> Left
            "right" in modifier -> Right
            else -> Ahead
        }
    }
}

/** The banner of guidance, as the phone writes it: the watch lays it out and draws [Link.SIGN] beside it. */
@Serializable
data class WatchGuidance(
    val trip: Long,
    val stage: Stage,
    val step: Int,
    /** The drawing beside the words keeps its colors (a line's badge), rather than taking the banner's (an arrow, an icon). */
    val colored: Boolean = false,
    /** The figure read first, and its unit: the distance to the maneuver, or a time. */
    val figure: String? = null,
    val unit: String? = null,
    /** In place of a figure: "Rerouting", "Arrived", "Board at 13:42"… */
    val title: String? = null,
    /** The road the maneuver leads onto, the stop, the destination. */
    val text: String,
    /** The instruction in full, for a screen reader and the notification. */
    val instruction: String,
    /** The road after, when the maneuver after follows closely; its arrow is [Link.THEN]. */
    val then: String? = null,
    /** Arrival, time left and distance left, as the trip card writes them: "13:42", "12 min", "4.3 km". */
    val arrival: String,
    val left: String,
    val distance: String,
    val toNextM: Double,
    /** The prompts given so far on this trip: one more taps the wrist, the way of [turn]. */
    val said: Int,
    val turn: Turn,
    /** The position on the way, and the direction of the way there. */
    val at: Spot? = null,
    val bearing: Double = 0.0,
    /** When the phone wrote it, in ms since 1970. */
    val made: Long,
)

@Serializable
data class WatchLine(
    val line: String,
    val color: Int? = null,
    val textColor: Int? = null,
    val towards: String,
    /** The next departures, in ms since 1970. */
    val times: List<Long>,
    /** The first time is that of the vehicle itself, not of the timetable. */
    val live: Boolean = false,
)

@Serializable
data class WatchBoard(
    /** The stop, null when there is none near enough. */
    val stop: String?,
    /** How far it is, as the phone writes it. */
    val distance: String? = null,
    val lines: List<WatchLine> = emptyList(),
    val made: Long,
)

/**
 * The theme of the phone, by the name the palettes know it under. With it, Mapbox's public token as the phone has it:
 * a watch whose own build was given none draws its map with that one.
 */
@Serializable
data class WatchLook(val palette: String, val token: String? = null)

/** What the watch asks with: where it is, when it knows. */
@Serializable
data class Ask(val at: Spot? = null)
