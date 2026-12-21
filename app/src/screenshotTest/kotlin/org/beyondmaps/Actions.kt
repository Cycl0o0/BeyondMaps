package org.beyondmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import org.beyondmaps.palette.Palettes
import org.beyondmaps.ui.ActionButton
import org.beyondmaps.ui.Icons
import org.beyondmaps.ui.theme.BeyondTheme
import org.beyondmaps.ui.theme.tints

// The actions under a visit, in French, as wide as the panel beside the map on a large screen: every label is read whole,
// the longest a little smaller than the others.

private const val PANEL = "spec:width=400dp,height=80dp,dpi=320"

@PreviewTest
@Preview(device = PANEL)
@Composable
fun LongLabelInPanel() = BeyondTheme(Palettes.default, dark = false) {
    Row(Modifier.fillMaxSize().background(tints.card).padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
        ActionButton(Icons.Directions, "Itinéraire", primary = true, weight = 1.35f) { }
        ActionButton(Icons.Pin, "Fiche") { }
        ActionButton(Icons.Edit, "Renommer") { }
        ActionButton(Icons.Trash, "Effacer") { }
    }
}
