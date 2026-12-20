package org.beyondmaps

import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver.TYPE_DESTINATION_RIGHT
import androidx.car.app.navigation.model.Maneuver.TYPE_FORK_LEFT
import androidx.car.app.navigation.model.Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
import androidx.car.app.navigation.model.Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
import androidx.car.app.navigation.model.Maneuver.TYPE_ON_RAMP_NORMAL_LEFT
import androidx.car.app.navigation.model.Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
import androidx.car.app.navigation.model.Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
import androidx.car.app.navigation.model.Maneuver.TYPE_STRAIGHT
import androidx.car.app.navigation.model.Maneuver.TYPE_TURN_NORMAL_LEFT
import androidx.car.app.navigation.model.Maneuver.TYPE_TURN_SLIGHT_RIGHT
import androidx.car.app.navigation.model.Maneuver.TYPE_U_TURN_LEFT
import org.beyondmaps.car.kindOf
import org.beyondmaps.car.road
import org.beyondmaps.car.whole
import org.beyondmaps.core.Format
import org.beyondmaps.core.Maneuver
import org.beyondmaps.core.Units
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** What the app says in the words of a car. */
class CarTest {
    private fun Distance.read() = displayDistance to displayUnit

    @Test
    fun distancesAreThoseOfThePhone() {
        assertEquals(0.0 to Distance.UNIT_METERS, road(3.0, Units.Metric).read())
        assertEquals(40.0 to Distance.UNIT_METERS, road(43.0, Units.Metric).read())
        assertEquals(350.0 to Distance.UNIT_METERS, road(338.0, Units.Metric).read())
        assertEquals(1.0 to Distance.UNIT_KILOMETERS_P1, road(998.0, Units.Metric).read())
        assertEquals(1.8 to Distance.UNIT_KILOMETERS_P1, road(1_760.0, Units.Metric).read())
        assertEquals(21.0 to Distance.UNIT_KILOMETERS, road(20_640.0, Units.Metric).read())
        assertEquals(0.0 to Distance.UNIT_METERS, road(-5.0, Units.Metric).read())
        assertEquals(300.0 to Distance.UNIT_FEET, road(90.0, Units.Imperial).read())
        assertEquals(0.5 to Distance.UNIT_MILES_P1, road(805.0, Units.Imperial).read())
        assertEquals(12.0 to Distance.UNIT_MILES, road(19_800.0, Units.Imperial).read())
        // As written on the phone, from near to far.
        val f = Format(Units.Metric, Locale.ENGLISH)
        for (m in listOf(12.0, 64.0, 187.0, 310.0, 740.0, 1_230.0, 8_700.0, 14_400.0)) {
            val value = road(m, Units.Metric).displayDistance
            assertEquals(f.approach(m).value, if (m in 995.0..9_950.0) "%.1f".format(Locale.ENGLISH, value) else "${value.toInt()}")
        }
    }

    /** The car writes the minutes that are complete: given seconds, it would say one less than the phone. */
    @Test
    fun timesAreThoseOfThePhone() {
        for (s in listOf(3.0, 100.0, 1_535.0, 3_590.0, 7_199.0)) assertEquals(Format.minutes(s), whole(s) / 60)
        assertEquals(26 * 60L, whole(1_535.0))
    }

    @Test
    fun turnsKeepTheirMeaning() {
        assertEquals(TYPE_TURN_NORMAL_LEFT, kindOf(Maneuver("turn", "left")))
        assertEquals(TYPE_TURN_SLIGHT_RIGHT, kindOf(Maneuver("end of road", "slight right")))
        assertEquals(TYPE_U_TURN_LEFT, kindOf(Maneuver("continue", "uturn")))
        assertEquals(TYPE_STRAIGHT, kindOf(Maneuver("continue", "straight")))
        assertEquals(TYPE_STRAIGHT, kindOf(Maneuver("something new")))
        assertEquals(TYPE_FORK_LEFT, kindOf(Maneuver("fork", "slight left")))
        assertEquals(TYPE_MERGE_SIDE_UNSPECIFIED, kindOf(Maneuver("merge")))
        assertEquals(TYPE_ON_RAMP_NORMAL_LEFT, kindOf(Maneuver("on ramp", "left")))
        assertEquals(TYPE_OFF_RAMP_SLIGHT_RIGHT, kindOf(Maneuver("off ramp", "slight right")))
        assertEquals(TYPE_DESTINATION_RIGHT, kindOf(Maneuver("arrive", "right")))
        // A car asks which exit: without one it is told only that it enters.
        assertEquals(TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, kindOf(Maneuver("roundabout", "right", 2)))
        assertEquals(TYPE_ROUNDABOUT_ENTER_CCW, kindOf(Maneuver("rotary", "right")))
    }
}
