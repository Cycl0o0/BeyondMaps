package org.beyondmaps.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Service
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Settings
import org.beyondmaps.data.attempt
import org.beyondmaps.map.KeptArea
import org.beyondmaps.map.Offline
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// The map without a network: what the person keeps of it, and how.

fun AppModel.openOffline() {
    val p = OfflinePanel()
    push(p)
    look(p)
}

/** The map came to rest: what it shows is weighed, as it would be kept. */
internal fun AppModel.look(p: OfflinePanel) {
    val seen = map.visible() ?: return
    val area = graph.offline.whole(seen)
    p.seen = seen
    val fits = area?.let(graph.offline::fits) ?: Offline.Fits.TooLarge
    if (area != null && area == p.area && fits == p.fits) return
    p.job?.cancel()
    p.bytes = null
    p.fits = fits
    p.area = area ?: seen
    if (fits != Offline.Fits.Yes) return
    p.job = viewModelScope.launch {
        // Moving on asks nothing for each place passed over.
        delay(600)
        p.bytes = area?.let { graph.offline.weigh(it) }
    }
}

fun AppModel.keepArea(p: OfflinePanel) {
    val area = p.area ?: return
    if (p.fits != Offline.Fits.Yes) return
    viewModelScope.launch {
        // Called after the town in its middle.
        val address = attempt(6_000) { graph.places.addressBy(area.center, Service.Mapbox) }.getOrNull()?.address
        graph.offline.keep(address?.city ?: address?.region ?: address?.country ?: graph.context.getString(R.string.offline_unnamed), area)
    }
}

/** `24 × 18 km` */
private fun sides(model: AppModel, b: Bounds): String {
    val f = model.graph.format
    val across = f.distance(Geodesy.quick(LatLon(b.center.lat, b.west), LatLon(b.center.lat, b.east)))
    val down = f.distance(Geodesy.quick(LatLon(b.south, b.center.lon), LatLon(b.north, b.center.lon)))
    return if (across.unit == down.unit) "${across.value} × $down" else "$across × $down"
}

@Composable
private fun weight(model: AppModel, bytes: Long): String = Formatter.formatShortFileSize(model.graph.context, bytes)

@Composable
fun OfflineBody(model: AppModel, p: OfflinePanel, s: Settings, padding: PaddingValues) {
    val t = tints
    val offline = model.graph.offline
    val areas by offline.areas.collectAsStateWithLifecycle()
    val coming by offline.coming.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = padding) {
        item("keep") {
            Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 6.dp)) {
                // Read so that the button follows what is kept.
                val held = areas.isNotEmpty() && p.seen?.let(offline::holding) != null
                val ready = p.fits == Offline.Fits.Yes && p.area != null && !held
                WordButton(stringResource(if (held) R.string.offline_held else R.string.offline_keep), Modifier.fillMaxWidth(), if (held) Icons.Check else Icons.Import, ground = if (ready) t.action else t.fill, ink = if (ready) t.onAction else t.soft, enabled = ready) { model.keepArea(p) }
                val size = p.area?.let { sides(model, it) }
                Text(
                    when {
                        size == null || held -> size.orEmpty()
                        p.fits == Offline.Fits.TooLarge -> stringResource(R.string.offline_too_big, size)
                        p.fits == Offline.Fits.NoRoom -> stringResource(R.string.offline_full)
                        p.bytes == null -> size
                        else -> stringResource(R.string.offline_size, size, weight(model, p.bytes!!))
                    },
                    Modifier.padding(top = 8.dp), style = Type.figures, color = if (p.fits == Offline.Fits.Yes || held) t.soft else t.late,
                )
            }
        }
        item("areas") {
            Heading(stringResource(R.string.offline_areas), Modifier.padding(top = 10.dp))
            if (areas.isEmpty()) Text(stringResource(R.string.offline_none), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = Type.body, color = t.soft)
        }
        items(areas, key = { it.id }) { a -> AreaRow(model, a, coming[a.id], Modifier.animateItem()) }
        item("trips") {
            Toggle(stringResource(R.string.offline_trips), stringResource(R.string.offline_trips_about), s.keepTrips, Modifier.padding(top = 10.dp)) { on -> model.graph.settings.change { it.copy(keepTrips = on) } }
            Text(
                listOfNotNull(stringResource(R.string.offline_what), if (model.graph.styles.shown(s.base) != BaseMap.Mapbox) stringResource(R.string.offline_mapbox) else null).joinToString("\n\n"),
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = t.soft,
            )
        }
    }
}

/** An area: its size and its age, or how far it is. Touched, it shows on the map, and goes on when it stopped halfway. */
@Composable
private fun AreaRow(model: AppModel, a: KeptArea, share: Float?, modifier: Modifier) {
    val t = tints
    ListRow(
        a.name, modifier,
        under = {
            if (share != null) Box(Modifier.padding(top = 7.dp, bottom = 5.dp).fillMaxWidth().height(6.dp).clip(Corners.pill).background(t.line)) {
                Box(Modifier.fillMaxWidth(share.coerceIn(0.03f, 1f)).height(6.dp).clip(Corners.pill).background(t.mark))
            } else if (a.bytes == 0L) Under(stringResource(R.string.offline_part), t.late)
            else {
                val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(model.graph.locale).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(a.at))
                Under(listOf(sides(model, a.bounds), weight(model, a.bytes), day).joinToString(" · "))
            }
        },
        lead = { IconDisc(Icons.Area, ground = if (share == null && a.bytes > 0) t.action else t.fill, ink = if (share == null && a.bytes > 0) t.onAction else t.tint) },
        onClick = {
            model.map.fit(listOf(LatLon(a.bounds.south, a.bounds.west), LatLon(a.bounds.north, a.bounds.east)))
            if (a.bytes == 0L) model.graph.offline.load(a)
        },
        trailing = { DiscButton(Icons.Trash, stringResource(R.string.delete), ground = Color.Transparent, ink = t.soft) { model.graph.offline.drop(a) } },
    )
}
