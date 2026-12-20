package org.beyondmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import org.beyondmaps.core.Reading
import org.beyondmaps.core.Sky
import org.beyondmaps.core.WeatherNow
import org.beyondmaps.core.WeatherPlace
import org.beyondmaps.palette.Palettes
import org.beyondmaps.ui.Glance
import org.beyondmaps.ui.HeadMark
import org.beyondmaps.ui.IconDisc
import org.beyondmaps.ui.Icons
import org.beyondmaps.ui.ListRow
import org.beyondmaps.ui.Load
import org.beyondmaps.ui.RowMark
import org.beyondmaps.ui.Rule
import org.beyondmaps.ui.SkyChip
import org.beyondmaps.ui.TitleHead
import org.beyondmaps.ui.Under
import org.beyondmaps.ui.theme.BeyondTheme
import org.beyondmaps.ui.theme.tints
import java.time.Instant

// AccuWeather's logo in the three places the app has it, by day and by night: what to look at after touching one of
// them. Its guidelines say how wide it is and what room it is left (licenses/accuweather.txt).

private const val PHONE = "spec:width=360dp,height=410dp,dpi=480"

/** A screen too narrow for the logo in a line beside a title. */
private const val NARROW = "spec:width=320dp,height=410dp,dpi=480"

private val showers = WeatherNow(
    at = Instant.parse("2026-12-17T07:21:00Z"), text = "Showers", icon = 12, daylight = true, temperature = Reading(7.2, "C"), feels = null, humidity = null,
    wind = null, gust = null, uv = null, uvText = null, visibility = null, cloud = null, pressure = null, link = null,
)
private val there = WeatherPlace("0", "Sainte-Lune", null, null, null, null)

@Composable
private fun Marks(dark: Boolean) = BeyondTheme(Palettes.default, dark) {
    val t = tints
    Column(Modifier.fillMaxSize().background(t.card).padding(top = 12.dp)) {
        TitleHead("Weather", "Sainte-Lune", onClose = { }) { HeadMark() }
        ListRow("7° · Showers", under = { Under("Sainte-Lune · observed at 08:21", lines = 2) }, lead = { IconDisc(Icons.of(Sky.of(12)), ground = t.fill, ink = t.tint) }, trailing = { RowMark() }, onClick = { })
        Rule(start = 73.dp)
        ListRow("3° / 9° · Mostly cloudy", under = { Under("On arrival, Saturday") }, lead = { IconDisc(Icons.of(Sky.of(6)), ground = t.fill, ink = t.tint) }, trailing = { RowMark() }, onClick = { })
        // On the map, whose colors are not the card's.
        Box(Modifier.fillMaxWidth().padding(top = 8.dp).background(t.fill).padding(14.dp), Alignment.CenterEnd) { SkyChip(Load.Ready(Glance(there, showers)), "") { } }
    }
}

@PreviewTest
@Preview(device = PHONE)
@Composable
fun MarksByDay() = Marks(dark = false)

@PreviewTest
@Preview(device = PHONE)
@Composable
fun MarksByNight() = Marks(dark = true)

@PreviewTest
@Preview(device = NARROW)
@Composable
fun MarksOnNarrowScreen() = Marks(dark = false)
