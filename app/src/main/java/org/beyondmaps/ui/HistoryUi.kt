package org.beyondmaps.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.beyondmaps.R
import org.beyondmaps.core.Format
import org.beyondmaps.data.DefaultApp
import org.beyondmaps.data.Detail
import org.beyondmaps.data.Opener
import org.beyondmaps.data.Settings
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// ----- How the history is kept -----

@Composable
fun HistoryBody(model: AppModel, p: HistoryPanel, s: Settings, always: Boolean, padding: PaddingValues, onEnable: () -> Unit) {
    val recording by model.graph.recorder.state.collectAsStateWithLifecycle()
    val now = rememberNow()
    val locale = model.graph.locale
    var sure by remember { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.importHistory(p, it) } }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri -> uri?.let { model.exportHistory(p, it) } }
    LazyColumn(contentPadding = padding) {
        item("on") {
            val last = recording.last?.let { Format.duration((now.toEpochMilli() - it.time).coerceAtLeast(0) / 1000.0) }
            val state = when {
                !s.history -> stringResource(R.string.history_about)
                !recording.on -> stringResource(R.string.history_not_running)
                last == null -> stringResource(R.string.waiting_position)
                else -> stringResource(R.string.last_mark, stringResource(if (recording.moving) R.string.recording_way else R.string.recording_rest), last)
            }
            Toggle(stringResource(R.string.history_record), state, s.history) { on -> if (on) onEnable() else model.setHistory(false) }
            if (s.history && !always) Notice(stringResource(R.string.history_always), Modifier.padding(top = 4.dp), Icons.Warning, stringResource(R.string.allow), onEnable)
        }
        item("how") {
            Pick(stringResource(R.string.history_detail), listOf(Detail.Light to stringResource(R.string.detail_light), Detail.Normal to stringResource(R.string.detail_normal), Detail.Fine to stringResource(R.string.detail_fine)), s.historyDetail, stringResource(R.string.history_detail_about)) { d -> model.graph.settings.change { it.copy(historyDetail = d) }; model.graph.recorder.refresh() }
            Pick(stringResource(R.string.history_keep), listOf(0 to stringResource(R.string.keep_all), 36 to stringResource(R.string.keep_years, 3), 12 to stringResource(R.string.keep_year), 3 to stringResource(R.string.keep_months, 3)), s.historyKeep, stringResource(R.string.history_keep_about)) { m -> model.graph.settings.change { it.copy(historyKeep = m) } }
            Toggle(stringResource(R.string.history_names), stringResource(R.string.history_names_about), s.historyNames) { on -> model.graph.settings.change { it.copy(historyNames = on) } }
        }
        item("files") {
            Heading(stringResource(R.string.files), Modifier.padding(top = 14.dp))
            p.extent?.let { (first, _, count) ->
                val since = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(first))
                Text(stringResource(R.string.history_holds, String.format(locale, "%,d", count), since), Modifier.padding(horizontal = 18.dp, vertical = 2.dp), style = Type.small, color = tints.soft)
            }
            ListRow(stringResource(R.string.history_import), under = { Under(stringResource(R.string.history_import_about), lines = 3) }, lead = { IconDisc(Icons.Import, ground = tints.fill, ink = tints.tint) }, onClick = { if (!p.busy) open.launch(arrayOf("*/*")) }, trailing = if (p.busy) ({ Waiting(27.dp, 18.dp) }) else null)
            if (p.extent != null) {
                ListRow(stringResource(R.string.history_export), under = { Under(stringResource(R.string.history_export_about), lines = 2) }, lead = { IconDisc(Icons.Export, ground = tints.fill, ink = tints.tint) }, onClick = { if (!p.busy) create.launch("beyondmaps.gpx") })
                WordButton(stringResource(R.string.history_erase), Modifier.padding(horizontal = 18.dp, vertical = 14.dp), Icons.Trash, ink = tints.closed) { sure = true }
            }
        }
        item("private") { Text(stringResource(R.string.history_offer_private), Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = tints.soft) }
    }
    if (sure) Sure(stringResource(R.string.history_erase_sure), { sure = false }) { sure = false; model.eraseHistory(p) }
}

// ----- The map app of the phone -----

/** Each kind of map link, who opens it now, and the way to give it to this app. */
@Composable
fun DefaultBody(model: AppModel, padding: PaddingValues) {
    val context = LocalContext.current
    val app = remember { DefaultApp(context) }
    var now by remember { mutableStateOf(app.read()) }
    // The choice is made on the system's pages: read again when coming back.
    LifecycleResumeEffect(Unit) {
        now = app.read()
        onPauseOrDispose { }
    }
    LazyColumn(contentPadding = padding) {
        item("why") { Text(stringResource(if (now.all) R.string.default_done else R.string.default_why), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = Type.body.copy(lineHeight = Type.body.lineHeight)) }
        item("links") {
            LinkKind(Icons.Pin, stringResource(R.string.default_places), stringResource(R.string.default_places_about), now.places) { context.open(now.places.app?.let(app::page) ?: app.ask(trips = false)) }
            LinkKind(Icons.Directions, stringResource(R.string.default_trips), stringResource(R.string.default_trips_about), now.trips) { context.open(now.trips.app?.let(app::page) ?: app.ask(trips = true)) }
            // Google Maps holds on to its own links until it is told to let go.
            val holder = now.google.takeIf { it.app != null && !it.own }
            if (holder != null) LinkKind(Icons.Globe, stringResource(R.string.default_google), stringResource(R.string.default_google_about, holder.name.orEmpty()), holder, clears = false) { context.open(app.page(holder.app!!)) }
            LinkKind(Icons.Link, stringResource(R.string.default_sites), stringResource(R.string.default_sites_about), Opener(null, "${now.links} / ${now.sites.size}", now.links == now.sites.size && now.sites.isNotEmpty())) { context.open(app.page()) }
        }
        // Android may keep the app chosen once before at the top, with "Always" for it alone.
        if (model.onceOnly && !(now.places.own && now.trips.own)) item("stuck") { Notice(stringResource(R.string.default_stuck), Modifier.padding(top = 8.dp), Icons.Info) }
        item("tip") { Text(stringResource(R.string.default_tip), Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = tints.soft) }
    }
}

@Composable
private fun LinkKind(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, about: String, who: Opener, /** Another app has it, and must let go first. */ clears: Boolean = true, onChoose: () -> Unit) {
    val t = tints
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 18.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
        IconDisc(icon, ground = if (who.own) t.action else t.fill, ink = if (who.own) t.onAction else t.tint)
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.row)
            Text(about, style = Type.small, color = t.soft)
            if (!who.own) Text(if (who.app != null && clears) stringResource(R.string.default_clear, who.name.orEmpty()) else who.name ?: stringResource(R.string.default_asks), style = Type.label, color = t.late)
        }
        if (who.own) Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.CheckCircle, stringResource(R.string.default_here), Modifier.size(26.dp), t.open) }
        else WordButton(stringResource(R.string.change), onClick = onChoose)
    }
}
