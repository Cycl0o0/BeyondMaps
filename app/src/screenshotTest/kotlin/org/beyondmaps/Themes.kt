package org.beyondmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Service
import org.beyondmaps.data.Role
import org.beyondmaps.palette.Palette
import org.beyondmaps.palette.Palettes
import org.beyondmaps.ui.ActionButton
import org.beyondmaps.ui.Choice
import org.beyondmaps.ui.Heading
import org.beyondmaps.ui.Icons
import org.beyondmaps.ui.LineBadge
import org.beyondmaps.ui.ListRow
import org.beyondmaps.ui.Notice
import org.beyondmaps.ui.RoleDisc
import org.beyondmaps.ui.Rule
import org.beyondmaps.ui.Stripes
import org.beyondmaps.ui.Under
import org.beyondmaps.ui.WordButton
import org.beyondmaps.ui.theme.BeyondTheme
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints

// Every theme on the parts the screens are made of, by day and by night: what to look at after adding or changing one.
// A picture bears the name of its theme, the pictures being told apart by their number alone.

/** A phone's width at a low density: the pictures are for looking at colors, and are kept with the code. */
private const val SHEET = "spec:width=360dp,height=570dp,dpi=240"

class Themes : PreviewParameterProvider<Palette> {
    override val values = Palettes.all.asSequence()
}

@Composable
private fun Sheet(palette: Palette, dark: Boolean) = BeyondTheme(palette, dark) {
    val t = tints
    Column(Modifier.fillMaxSize().background(t.card).padding(vertical = 10.dp)) {
        Heading("${palette.id}, by ${if (dark) "night" else "day"}") { Stripes(setOf(Service.Mapbox, Service.Here, Service.TomTom), differ = setOf(Service.Esri)) }
        ListRow("Home", under = { Under("12 min by bike") }, lead = { RoleDisc(Role.Home, Kind.Place) }, trailing = { Stripes(Service.entries.toSet()) })
        Rule(start = 73.dp)
        ListRow("Work", under = { Text("Open until 19:00", color = t.open, style = Type.small) }, lead = { RoleDisc(Role.Work, Kind.Place) }, trailing = { Stripes(setOf(Service.Mapbox)) })
        Rule(start = 73.dp)
        ListRow("Bakery", under = { Text("Closed, opens at 7:00", color = t.closed, style = Type.small) }, lead = { RoleDisc(Role.Favorite, Kind.Bakery) })
        Rule(start = 73.dp)
        ListRow(
            "Riverside", under = { Text("4 min late", color = t.late, style = Type.small) },
            lead = { LineBadge("A", Kind.Tram, null, null) }, trailing = { Text("7 min", color = t.tint, style = Type.minutes) },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            ActionButton(Icons.Directions, "Directions", primary = true) { }
            ActionButton(Icons.Star, "Save") { }
            ActionButton(Icons.Share, "Share") { }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Choice("Car", on = true, icon = Icons.Car) { }
            Choice("Bike", on = false, icon = Icons.Bike) { }
            LineBadge("12", Kind.Bus, 0xFF00A0E1.toInt(), null)
        }
        WordButton("Start", Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), icon = Icons.Play, ground = t.go, ink = t.onGo) { }
        Notice("No connection.", action = "Try again")
    }
}

@PreviewTest
@Preview(device = SHEET)
@Composable
fun ByDay(@PreviewParameter(Themes::class) palette: Palette) = Sheet(palette, dark = false)

@PreviewTest
@Preview(device = SHEET)
@Composable
fun ByNight(@PreviewParameter(Themes::class) palette: Palette) = Sheet(palette, dark = true)
