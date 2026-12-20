package org.beyondmaps.car

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.graphics.drawable.IconCompat
import org.beyondmaps.Graph
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.core.Lane
import org.beyondmaps.core.Maneuver
import org.beyondmaps.core.Units
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.map.Markers
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.Palettes
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import org.beyondmaps.ui.Glyphs
import java.time.ZoneId
import kotlin.math.roundToInt
import androidx.car.app.navigation.model.Lane as CarLane
import androidx.car.app.navigation.model.Maneuver as CarManeuver

// The app's things in the words of the car, which draws its buttons, lists and turns itself.

/** The colors of the theme on the car's screen: those of its night, which guidance is drawn in by day too. */
internal var carShades: Shades = Palettes.default.night

/** The ground of guidance, dark by day too. */
internal val NIGHT = CarColor.createCustom(INK, INK)

/** The accent under what starts something. The car writes on it in white: a pale accent is taken darker. */
internal val GO: CarColor get() = carShades.palette.day.tint.let { CarColor.createCustom(it, it) }

internal fun Bitmap.icon(): CarIcon = CarIcon.Builder(IconCompat.createWithBitmap(this)).build()

/** An icon of the app; the car gives it its color where it has one of its own for it. */
internal fun icon(vector: ImageVector, color: Int = WHITE): CarIcon = Markers.glyph(vector, 96, color).icon()

/** An icon in its disc, as in the app's lists. */
internal fun disc(vector: ImageVector, look: Markers.Look): CarIcon = Markers.disc(vector, look.ground(carShades), look.ink(carShades), 4f, 22f, edge = 0).icon()

internal fun button(vector: ImageVector, onClick: () -> Unit): Action = Action.Builder().setIcon(icon(vector)).setOnClickListener(onClick).build()

/** A distance as [org.beyondmaps.core.Format] rounds them. */
internal fun road(meters: Double, units: Units): Distance {
    val m = meters.coerceAtLeast(0.0)
    if (units == Units.Imperial) {
        val miles = m / 1_609.344
        return when {
            miles < 0.1 -> Distance.create(((m / 0.3048) / 50).roundToInt() * 50.0, Distance.UNIT_FEET)
            miles < 10 -> Distance.create((miles * 10).roundToInt() / 10.0, Distance.UNIT_MILES_P1)
            else -> Distance.create(miles.roundToInt().toDouble(), Distance.UNIT_MILES)
        }
    }
    val step = if (m >= 300) 50 else 10
    return when {
        m < 995 -> Distance.create((m / step).roundToInt() * step.toDouble(), Distance.UNIT_METERS)
        m < 9_950 -> Distance.create((m / 100).roundToInt() / 10.0, Distance.UNIT_KILOMETERS_P1)
        else -> Distance.create((m / 1000).roundToInt().toDouble(), Distance.UNIT_KILOMETERS)
    }
}

/** The kind of turn, for cars that draw their own on the dashboard. */
internal fun kindOf(m: Maneuver): Int {
    val left = m.modifier?.contains("left") == true
    val right = m.modifier?.contains("right") == true
    fun by(slightLeft: Int, slightRight: Int, normalLeft: Int, normalRight: Int, sharpLeft: Int, sharpRight: Int, back: Int, straight: Int) = when (m.modifier) {
        "slight left" -> slightLeft
        "slight right" -> slightRight
        "left" -> normalLeft
        "right" -> normalRight
        "sharp left" -> sharpLeft
        "sharp right" -> sharpRight
        "uturn" -> back
        else -> straight
    }
    return when (m.type) {
        "depart" -> CarManeuver.TYPE_DEPART
        "arrive" -> if (left) CarManeuver.TYPE_DESTINATION_LEFT else if (right) CarManeuver.TYPE_DESTINATION_RIGHT else CarManeuver.TYPE_DESTINATION
        "merge" -> if (left) CarManeuver.TYPE_MERGE_LEFT else if (right) CarManeuver.TYPE_MERGE_RIGHT else CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
        "fork" -> if (left) CarManeuver.TYPE_FORK_LEFT else if (right) CarManeuver.TYPE_FORK_RIGHT else CarManeuver.TYPE_STRAIGHT
        "on ramp" -> by(
            CarManeuver.TYPE_ON_RAMP_SLIGHT_LEFT, CarManeuver.TYPE_ON_RAMP_SLIGHT_RIGHT, CarManeuver.TYPE_ON_RAMP_NORMAL_LEFT, CarManeuver.TYPE_ON_RAMP_NORMAL_RIGHT,
            CarManeuver.TYPE_ON_RAMP_SHARP_LEFT, CarManeuver.TYPE_ON_RAMP_SHARP_RIGHT, CarManeuver.TYPE_ON_RAMP_U_TURN_LEFT, CarManeuver.TYPE_STRAIGHT,
        )
        "off ramp" -> if (left) CarManeuver.TYPE_OFF_RAMP_SLIGHT_LEFT else CarManeuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
        "roundabout", "rotary" -> if (m.exit != null) CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW else CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW
        "exit roundabout", "exit rotary" -> CarManeuver.TYPE_ROUNDABOUT_EXIT_CCW
        "ferry" -> CarManeuver.TYPE_FERRY_BOAT
        "new name" -> CarManeuver.TYPE_NAME_CHANGE
        else -> by(
            CarManeuver.TYPE_TURN_SLIGHT_LEFT, CarManeuver.TYPE_TURN_SLIGHT_RIGHT, CarManeuver.TYPE_TURN_NORMAL_LEFT, CarManeuver.TYPE_TURN_NORMAL_RIGHT,
            CarManeuver.TYPE_TURN_SHARP_LEFT, CarManeuver.TYPE_TURN_SHARP_RIGHT, CarManeuver.TYPE_U_TURN_LEFT, CarManeuver.TYPE_STRAIGHT,
        )
    }
}

internal fun maneuver(m: Maneuver, color: Int = carShades.go): CarManeuver {
    val kind = kindOf(m)
    val builder = CarManeuver.Builder(kind).setIcon(Glyphs.bitmap(m, 160, color, (color and 0xFFFFFF) or 0x61000000).icon())
    if (kind == CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) builder.setRoundaboutExitNumber((m.exit ?: 1).coerceAtLeast(1))
    return builder.build()
}

private fun shape(indication: String): Int = when (indication) {
    "straight" -> LaneDirection.SHAPE_STRAIGHT
    "slight left" -> LaneDirection.SHAPE_SLIGHT_LEFT
    "slight right" -> LaneDirection.SHAPE_SLIGHT_RIGHT
    "left" -> LaneDirection.SHAPE_NORMAL_LEFT
    "right" -> LaneDirection.SHAPE_NORMAL_RIGHT
    "sharp left" -> LaneDirection.SHAPE_SHARP_LEFT
    "sharp right" -> LaneDirection.SHAPE_SHARP_RIGHT
    "uturn" -> LaneDirection.SHAPE_U_TURN_LEFT
    else -> LaneDirection.SHAPE_UNKNOWN
}

/** The lanes side by side, as on the phone: the ones to take in the color of the signal. */
private fun picture(lanes: List<Lane>): CarIcon {
    val s = 88
    val gap = 12
    val b = Bitmap.createBitmap(lanes.size * (s + gap) - gap, s, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(b)
    for (lane in lanes) {
        val ways = lane.indications.ifEmpty { listOf("straight") }
        ways.filter { it != lane.use }.forEach { Glyphs.arrow(canvas, s.toFloat(), Glyphs.angle(it), carShades.absent, s * 0.11f) }
        lane.use?.let { Glyphs.arrow(canvas, s.toFloat(), Glyphs.angle(it), carShades.go, s * 0.13f) }
        canvas.translate((s + gap).toFloat(), 0f)
    }
    return b.icon()
}

/** A step as the car writes it: where the maneuver leads, its arrow, and the lanes when it is [near]. */
internal fun step(s: org.beyondmaps.core.Step, near: Boolean = false, color: Int = carShades.go): Step {
    val builder = Step.Builder(listOfNotNull(s.road ?: s.instruction, s.sign?.takeIf { near && it != s.road }).joinToString(" · ")).setManeuver(maneuver(s.maneuver, color))
    s.road?.let(builder::setRoad)
    val lanes = s.lanes.take(8)
    if (near && lanes.size >= 2) {
        for (lane in lanes) builder.addLane(CarLane.Builder().apply { lane.indications.ifEmpty { listOf("straight") }.forEach { addDirection(LaneDirection.create(shape(it), it == lane.use)) } }.build())
        builder.setLanesImage(picture(lanes))
    }
    return builder.build()
}

/** A time in whole minutes, rounded as on the phone: the car would cut off the seconds, and say one minute less. */
internal fun whole(seconds: Double): Long = Format.minutes(seconds) * 60

/** When one is there, and how much is left. */
internal fun estimate(graph: Graph, g: Guidance): TravelEstimate =
    TravelEstimate.Builder(road(g.progress.remainingM, graph.settings.state.value.units), g.arrival.atZone(ZoneId.systemDefault()))
        .setRemainingTimeSeconds(whole(g.progress.remainingS)).build()

/** The trip, for the rest of the car: its dashboard, and the other half of its screen. */
internal fun trip(graph: Graph, g: Guidance): Trip {
    val units = graph.settings.state.value.units
    val builder = Trip.Builder().addDestination(Destination.Builder().setName(g.to.ifBlank { graph.context.getString(R.string.destination) }).build(), estimate(graph, g))
    val next = g.next ?: g.step ?: return builder.build()
    val length = g.step?.distanceM?.coerceAtLeast(1.0) ?: 1.0
    val seconds = (g.step?.durationS ?: 0.0) * (g.progress.toNextM / length).coerceIn(0.0, 1.0)
    return builder.addStep(step(next), TravelEstimate.Builder(road(g.progress.toNextM, units), java.time.ZonedDateTime.now().plusSeconds(seconds.toLong())).setRemainingTimeSeconds(seconds.toLong()).build())
        .apply { g.step?.road?.let(::setCurrentRoad) }.build()
}
