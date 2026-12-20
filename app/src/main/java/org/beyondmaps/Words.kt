package org.beyondmaps

import android.content.Context
import org.beyondmaps.core.Format
import org.beyondmaps.core.GuideWords
import org.beyondmaps.core.Units
import org.beyondmaps.data.Failure
import org.beyondmaps.data.TransitWords

/** The sentences made outside the screens, in the language of the app. */
class Words(private val context: Context) : GuideWords, TransitWords {
    private fun say(id: Int, vararg args: Any?) = context.getString(id, *args)

    override fun inDistance(meters: Double, instruction: String): String {
        val d = Format(Units.Metric, context.resources.configuration.locales[0]).distance(meters)
        val unit = if (d.unit == "km") say(R.string.spoken_kilometers) else say(R.string.spoken_meters)
        return say(R.string.spoken_in_distance, "${d.value} $unit", instruction.replaceFirstChar { it.lowercase() })
    }

    override fun getOffSoon(stop: String) = say(R.string.spoken_get_off, stop)
    override val arrived get() = say(R.string.spoken_arrived)
    override fun walkTo(place: String) = say(R.string.walk_to, place)
    override fun take(line: String, towards: String?, from: String) = if (towards == null) say(R.string.take_line, line, from) else say(R.string.take_line_towards, line, towards, from)
    override fun arriveAt(place: String) = say(R.string.arrive_at, place)
    override val start get() = say(R.string.start_point)
    override val destination get() = say(R.string.destination)

    fun failure(f: Failure): String = say(failureText(f))

    companion object {
        fun failureText(f: Failure): Int = when (f) {
            Failure.NoKey -> R.string.failure_no_key
            Failure.KeyRefused -> R.string.failure_key
            Failure.Forbidden -> R.string.failure_forbidden
            Failure.NotFound -> R.string.failure_not_found
            Failure.RateLimited -> R.string.failure_rate
            Failure.OverAllowance -> R.string.failure_allowance
            Failure.OverDay -> R.string.failure_day
            Failure.BadRequest, Failure.BadAnswer -> R.string.failure_answer
            Failure.ServerError -> R.string.failure_server
            Failure.Timeout -> R.string.failure_timeout
            Failure.Offline -> R.string.failure_offline
        }
    }
}
