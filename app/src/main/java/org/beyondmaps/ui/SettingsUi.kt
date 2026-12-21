package org.beyondmaps.ui

import android.app.LocaleManager
import android.content.Intent
import android.os.LocaleList
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.beyondmaps.BuildConfig
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Incident
import org.beyondmaps.core.Units
import org.beyondmaps.data.Avoid
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Door
import org.beyondmaps.data.MapView
import org.beyondmaps.data.OwnKeys
import org.beyondmaps.data.Product
import org.beyondmaps.data.Role
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.Settings
import org.beyondmaps.data.ThemeChoice
import org.beyondmaps.data.VoiceChoice
import org.beyondmaps.map.Lack
import org.beyondmaps.map.Markers
import org.beyondmaps.palette.Palette
import org.beyondmaps.palette.Palettes
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import androidx.compose.ui.semantics.Role as Semantic

// ----- What the map shows -----

@Composable
fun MapBody(model: AppModel, s: Settings, padding: PaddingValues) {
    val t = tints
    LazyColumn(contentPadding = padding) {
        item("views") {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                for ((view, icon, label) in listOf(
                    Triple(MapView.Explore, Icons.Compass2, R.string.view_explore), Triple(MapView.Drive, Icons.Car, R.string.view_traffic),
                    Triple(MapView.Transit, Icons.Tram, R.string.view_transit), Triple(MapView.Satellite, Icons.Satellite, R.string.view_satellite),
                )) {
                    val on = s.view == view
                    Column(
                        Modifier.weight(1f).heightIn(min = 84.dp).clip(Corners.group).background(if (on) t.action else t.fill).tap(shape = Corners.group, role = Semantic.RadioButton) { model.graph.settings.change { it.copy(view = view) } }
                            .semantics { this[SemanticsProperties.Selected] = on }.padding(vertical = 12.dp, horizontal = 4.dp),
                        Arrangement.spacedBy(7.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                    ) {
                        Icon(icon, null, Modifier.size(28.dp), if (on) t.onAction else t.tint)
                        Text(stringResource(label), style = Type.label, color = if (on) t.onAction else t.text, maxLines = 1, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        // With one map there is nothing to choose.
        if (model.graph.styles.offered.size > 1) item("bases") {
            val drawn = model.graph.styles.shown(s.base)
            Heading(stringResource(R.string.base_map), Modifier.padding(top = 14.dp))
            Column(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(Corners.group).background(t.fill)) {
                model.graph.styles.offered.forEachIndexed { n, base ->
                    val i = base.ordinal
                    val lack = model.graph.styles.lack(base)
                    val can = lack == null
                    if (n > 0) Rule(start = 56.dp, end = 0.dp)
                    Row(
                        Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape, role = Semantic.RadioButton, enabled = can) { model.graph.settings.change { it.copy(base = base) } }
                            .semantics { this[SemanticsProperties.Selected] = drawn == base }.heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(26.dp, 17.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(5.dp)).background(t.stripes[i]).border(1.dp, t.line, androidx.compose.foundation.shape.RoundedCornerShape(5.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(listOf("Mapbox", "HERE", "TomTom", "Esri")[i], style = Type.row)
                            Text(if (lack == null) listOf("Standard · 3D", "Berlin", "Street", "ArcGIS Navigation")[i] else stringResource(when (lack) { Lack.Key -> R.string.failure_no_key; Lack.Token -> R.string.base_no_token; Lack.Style -> R.string.base_no_style }), style = Type.small, color = t.soft)
                        }
                        if (drawn == base) Icon(Icons.Check, null, Modifier.size(20.dp), t.tint)
                    }
                }
            }
        }
        item("3d") { Toggle(stringResource(R.string.buildings), stringResource(R.string.buildings_about), s.buildings, Modifier.padding(top = 8.dp)) { on -> model.graph.settings.change { it.copy(buildings = on) } } }
        if (model.graph.mapPlaces.possible) item("places") { Toggle(stringResource(R.string.places_other), stringResource(R.string.places_other_about), s.places) { on -> model.graph.settings.change { it.copy(places = on) } } }
        if (model.graph.weather.available) item("weather") { Toggle(stringResource(R.string.weather), stringResource(R.string.weather_shown_about), s.weather) { on -> model.graph.settings.change { it.copy(weather = on) } } }
    }
}

@Composable
fun Toggle(title: String, about: String?, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val t = tints
    Row(
        modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape, role = Semantic.Switch) { onChange(!on) }.heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.row)
            if (about != null) Text(about, style = Type.small, color = t.soft)
        }
        Switch(on, null, colors = SwitchDefaults.colors(checkedTrackColor = t.action, checkedThumbColor = t.onAction, uncheckedTrackColor = t.fill, uncheckedBorderColor = t.soft, uncheckedThumbColor = t.soft))
    }
}

/** One question with a few answers, side by side. */
@Composable
internal fun <T> Pick(title: String, options: List<Pair<T, String>>, chosen: T, about: String? = null, onPick: (T) -> Unit) {
    val t = tints
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Text(title, style = Type.row)
        if (about != null) Text(about, style = Type.small, color = t.soft)
        Row(Modifier.padding(top = 8.dp).fillMaxWidth().clip(Corners.pill).background(t.fill).padding(4.dp), Arrangement.spacedBy(4.dp)) {
            for ((value, label) in options) {
                val on = value == chosen
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(Corners.pill).background(if (on) t.action else Color.Transparent).tap(shape = Corners.pill, role = Semantic.RadioButton) { onPick(value) }.semantics { this[SemanticsProperties.Selected] = on }.padding(horizontal = 6.dp, vertical = 9.dp), Alignment.Center) {
                    Text(label, style = Type.label, color = if (on) t.onAction else t.text, maxLines = 1)
                }
            }
        }
    }
}

// ----- Settings -----

@Composable
fun SettingsBody(model: AppModel, s: Settings, saved: List<SavedPlace>, padding: PaddingValues) {
    val context = LocalContext.current
    val locales = context.getSystemService(LocaleManager::class.java)
    val browsers by model.graph.pairings.items.collectAsStateWithLifecycle()
    val linked = browsers.mapNotNull { it.browser }
    LazyColumn(contentPadding = padding) {
        item("saved") {
            ListRow(stringResource(R.string.saved_places), under = { Under("${saved.size}") }, lead = { RoleDisc(Role.Favorite, org.beyondmaps.core.Kind.Place) }, onClick = { model.openSavedList() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
            val recording by model.graph.recorder.state.collectAsStateWithLifecycle()
            ListRow(stringResource(R.string.history), under = { Under(stringResource(if (!s.history) R.string.off else if (recording.moving) R.string.recording_way else if (recording.on) R.string.recording_rest else R.string.history_not_running)) }, lead = { IconDisc(Icons.Past) }, onClick = { model.openTimeline() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
            if (s.history && yearInSeason()) ListRow(stringResource(R.string.year_title, yearToTell()), under = { Under(stringResource(R.string.year_about)) }, lead = { IconDisc(Icons.Play) }, onClick = { model.openYear() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
            if (model.graph.offline.possible) {
                val areas by model.graph.offline.areas.collectAsStateWithLifecycle()
                val about = if (areas.isEmpty()) stringResource(if (s.keepTrips) R.string.offline_about else R.string.offline_about_off) else areas.joinToString { it.name }
                ListRow(stringResource(R.string.offline), under = { Under(about) }, lead = { IconDisc(Icons.Offline) }, onClick = { model.openOffline() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
            }
            ListRow(stringResource(R.string.default_app), under = { Under(stringResource(R.string.default_app_about)) }, lead = { IconDisc(Icons.Link, ground = look(Role.Work).first, ink = look(Role.Work).second) }, onClick = { model.openDefaults() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
            val unnamed = stringResource(R.string.pair_browser_unnamed)
            ListRow(
                stringResource(R.string.pair_browser), under = { Under(if (linked.isEmpty()) stringResource(R.string.pair_browser_about) else linked.joinToString { it.ifEmpty { unnamed } }) },
                lead = { IconDisc(Icons.Globe) }, onClick = { model.openPairings() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) },
            )
            ListRow(stringResource(R.string.services), under = { Under(stringResource(R.string.services_about)) }, lead = { StripesDisc(Modifier.size(42.dp)) }, onClick = { model.openUsage() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
        }
        item("live") { LiveSettings(model, s) }
        item("guidance") {
            Heading(stringResource(R.string.guidance), Modifier.padding(top = 14.dp))
            Pick(stringResource(R.string.voice), listOf(VoiceChoice.Full to stringResource(R.string.voice_full), VoiceChoice.Alerts to stringResource(R.string.voice_only_alerts), VoiceChoice.Off to stringResource(R.string.voice_none)), s.voice) { v -> model.graph.settings.change { it.copy(voice = v) } }
            for (a in Avoid.entries) Toggle(stringResource(avoidSetting(a)), null, a in s.avoid) { on -> model.setAvoid(null, if (on) s.avoid + a else s.avoid - a) }
        }
        item("look") {
            Heading(stringResource(R.string.display), Modifier.padding(top = 14.dp))
            Pick(stringResource(R.string.theme), listOf(ThemeChoice.System to stringResource(R.string.theme_system), ThemeChoice.Light to stringResource(R.string.theme_light), ThemeChoice.Dark to stringResource(R.string.theme_dark)), s.theme) { v -> model.graph.settings.change { it.copy(theme = v) } }
            Colors(Palettes.of(s.palette)) { p -> model.graph.settings.change { it.copy(palette = p.id) } }
            OwnPicture(model)
            Pick(stringResource(R.string.units), listOf(Units.Metric to "km", Units.Imperial to "mi"), s.units) { v -> model.graph.settings.change { it.copy(units = v) } }
            if (locales != null) {
                val own = locales.applicationLocales
                Pick(stringResource(R.string.language), listOf("" to stringResource(R.string.language_phone), "fr" to "Français", "en" to "English"), if (own.isEmpty) "" else own[0].language, stringResource(R.string.language_about)) { tag ->
                    locales.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                }
            }
            Toggle(stringResource(R.string.technical), stringResource(R.string.technical_about), s.technical) { on -> model.graph.settings.change { it.copy(technical = on) } }
        }
        item("private") {
            val cleared = stringResource(R.string.recents_cleared)
            Heading(stringResource(R.string.privacy), Modifier.padding(top = 14.dp))
            Text(model.graph.site?.let { stringResource(R.string.privacy_about_through, it.host) } ?: stringResource(R.string.privacy_about), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = Type.small, color = tints.soft)
            if (linked.isNotEmpty()) Text(stringResource(R.string.privacy_paired), Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = Type.small, color = tints.soft)
            WordButton(stringResource(R.string.clear_recents), Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) { model.graph.recents.clear(); model.message = cleared }
        }
        item("about") { About() }
    }
}

/**
 * What this build is, and the two addresses it may be given (gradle.properties): where its code can be read, and where
 * those who use it can help pay for the keys it runs on.
 */
@Composable
fun About() {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 20.dp), Arrangement.spacedBy(12.dp)) {
        Text("BeyondMaps ${BuildConfig.VERSION_NAME}\n${stringResource(R.string.license)}", style = Type.small, color = tints.soft)
        if (BuildConfig.SOURCE_URL.isNotEmpty()) WordButton(stringResource(R.string.source_code), icon = Icons.Open) { context.open(Intent(Intent.ACTION_VIEW, BuildConfig.SOURCE_URL.toUri())) }
        if (BuildConfig.FUNDING_URL.isNotEmpty()) WordButton(stringResource(R.string.support_app), icon = Icons.Open) { context.open(Intent(Intent.ACTION_VIEW, BuildConfig.FUNDING_URL.toUri())) }
        Text(stringResource(R.string.credits), style = Type.small, color = tints.soft)
    }
}

/** The themes to choose from: the plain ones, then the flags. */
@Composable
private fun Colors(chosen: Palette, onPick: (Palette) -> Unit) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.colors), style = Type.row)
        Swatches(Palettes.all.filter { it.plain }, chosen, onPick)
        Text(stringResource(R.string.flags), Modifier.padding(top = 12.dp), style = Type.small, color = tints.soft)
        Swatches(Palettes.all.filterNot { it.plain }, chosen, onPick)
    }
}

@Composable
private fun Swatches(palettes: List<Palette>, chosen: Palette, onPick: (Palette) -> Unit) {
    BoxWithConstraints(Modifier.padding(top = 8.dp).fillMaxWidth()) {
        val columns = (maxWidth / 100.dp).toInt().coerceIn(3, 6)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in palettes.chunked(columns)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                for (p in row) Swatch(p, p == chosen, Modifier.weight(1f)) { onPick(p) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A theme as it is picked: a flag as it is flown, or the two colors of a plain one. The one in use is framed. */
@Composable
private fun Swatch(palette: Palette, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val t = tints
    val shape = RoundedCornerShape(6.dp)
    Column(
        modifier.clip(Corners.button).background(if (on) t.fill else Color.Transparent).then(if (on) Modifier.border(2.dp, t.tint, Corners.button) else Modifier)
            .tap(role = Semantic.RadioButton, onClick = onClick).semantics(mergeDescendants = true) { this[SemanticsProperties.Selected] = on }.padding(horizontal = 4.dp, vertical = 11.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterHorizontally,
    ) {
        if (palette.plain) Canvas(Modifier.size(52.dp, 36.dp)) {
            drawCircle(Color(palette.accent), 16.dp.toPx(), Offset(22.dp.toPx(), center.y))
            drawCircle(t.card, 10.dp.toPx(), Offset(39.dp.toPx(), 25.dp.toPx()))
            drawCircle(Color(palette.signal), 8.dp.toPx(), Offset(39.dp.toPx(), 25.dp.toPx()))
        } else Canvas(Modifier.size(52.dp, 36.dp).clip(shape).border(1.dp, t.line, shape)) {
            val high = size.height / palette.flag.size
            palette.flag.forEachIndexed { i, stripe -> drawRect(Color(stripe), Offset(0f, i * high), Size(size.width, high + 1f)) }
            palette.ring?.let { drawCircle(Color(it), size.height * 0.27f, style = Stroke(size.height * 0.1f)) }
        }
        Text(stringResource(paletteName(palette)), style = if (on) Type.label else Type.small, color = if (on) t.text else t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun paletteName(p: Palette): Int = when (p) {
    Palettes.Teal -> R.string.palette_teal
    Palettes.Plum -> R.string.palette_plum
    Palettes.Graphite -> R.string.palette_graphite
    Palettes.Rainbow -> R.string.palette_rainbow
    Palettes.Lesbian -> R.string.palette_lesbian
    Palettes.Gay -> R.string.palette_gay
    Palettes.Bisexual -> R.string.palette_bisexual
    Palettes.Transgender -> R.string.palette_transgender
    Palettes.Genderqueer -> R.string.palette_genderqueer
    Palettes.Intersex -> R.string.palette_intersex
    Palettes.Asexual -> R.string.palette_asexual
    Palettes.Aromantic -> R.string.palette_aromantic
    Palettes.Agender -> R.string.palette_agender
    Palettes.Pansexual -> R.string.palette_pansexual
    Palettes.NonBinary -> R.string.palette_nonbinary
    Palettes.Genderfluid -> R.string.palette_genderfluid
    else -> R.string.palette_blue
}

/** The picture on the button to one's own things: chosen among those of the phone, and kept on it. */
@Composable
private fun OwnPicture(model: AppModel) {
    val portrait = model.graph.portrait
    val picture by portrait.picture.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.portrait_failed)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) scope.launch { if (!portrait.take(uri)) model.message = failed } }
    ListRow(
        stringResource(R.string.portrait), under = { Under(stringResource(R.string.portrait_about)) }, lead = { MeDisc(remember(picture) { picture?.asImageBitmap() }, Modifier.size(42.dp)) },
        onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        trailing = { if (picture != null) DiscButton(Icons.Trash, stringResource(R.string.portrait_remove), onClick = portrait::forget) },
    )
}

private fun avoidSetting(a: Avoid): Int = when (a) {
    Avoid.Tolls -> R.string.avoid_tolls_setting
    Avoid.Motorways -> R.string.avoid_motorways_setting
    Avoid.Ferries -> R.string.avoid_ferries_setting
}

// ----- Services and their allowances -----

/** What was taken of a product, and of how much: by the phone's count, or by the site's. */
private class Count(val product: Product, val n: Int, val free: Int?)

@Composable
fun UsageBody(model: AppModel, panel: UsagePanel, s: Settings, used: Map<Product, Int>, padding: PaddingValues) {
    val t = tints
    val site = model.graph.site
    val taken = panel.taken
    val counts = if (site == null) Product.entries.map { Count(it, used[it] ?: 0, it.free) } else taken.value.orEmpty().map { Count(it.product, it.used, it.cap) }
    LazyColumn(contentPadding = padding) {
        if (site == null) {
            item("free") { Toggle(stringResource(R.string.stay_free), stringResource(R.string.stay_free_about), s.stayFree) { on -> model.graph.settings.change { it.copy(stayFree = on) } } }
            if (model.graph.ownKeys != null) item("keys") {
                ListRow(stringResource(R.string.keys), under = { Under(stringResource(R.string.keys_about)) }, lead = { IconDisc(Icons.Key) }, onClick = { model.openKeys() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) })
            }
        } else {
            // The site counts, and stops by itself: there is nothing to set here.
            item("site") { Text(stringResource(R.string.services_through, site.host), Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = Type.small.copy(lineHeight = Type.body.lineHeight), color = t.soft) }
            when (taken) {
                is Load.Failed -> item("failed") { Notice(stringResource(Words.failureText(taken.failure)), Modifier.padding(top = 8.dp), Icons.Offline) }
                is Load.Ready -> Unit
                else -> item("wait") { WaitingRows(6) }
            }
        }
        for ((source, products) in counts.groupBy { it.product.source }) {
            // A service and one of its products may bear the same name: Transitous, Valhalla.
            item("source:$source") {
                val door = Door.entries.firstOrNull { it.label == source }
                Heading(source, Modifier.padding(top = 14.dp)) { if (door != null && !model.graph.has(door)) Text(stringResource(R.string.failure_no_key), style = Type.small, color = t.closed) }
            }
            items(products, key = { "product:${it.product.name}" }) { count ->
                val p = count.product
                val n = count.n
                val share = count.free?.takeIf { it > 0 }?.let { n.toFloat() / it }
                Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                        Text(stringResource(productName(p)) + if (p.once) " · ${stringResource(R.string.in_all)}" else "", style = Type.body)
                        Text(if (count.free != null) String.format(model.graph.locale, "%,d / %,d", n, count.free) else String.format(model.graph.locale, "%,d", n), style = Type.figures, color = if ((share ?: 0f) > 0.8f) t.late else t.soft)
                    }
                    if (share != null) Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(4.dp).clip(Corners.pill).background(t.fill)) {
                        if (n > 0) Box(Modifier.fillMaxWidth(share.coerceIn(0.012f, 1f)).height(4.dp).clip(Corners.pill).background(if (share > 0.8f) t.late else t.mark))
                    }
                }
            }
        }
    }
}

private fun productName(p: Product): Int = when (p) {
    Product.MapboxSearch, Product.HereSearch, Product.TomTomSearch -> R.string.use_search
    Product.MapboxGeocoding, Product.HereGeocoding, Product.TomTomGeocoding -> R.string.use_addresses
    Product.EsriGeocoding -> R.string.use_search_addresses
    Product.MapboxDetails -> R.string.use_details
    Product.MapboxRatings -> R.string.use_ratings
    Product.MapboxDirections, Product.TomTomRoutes, Product.EsriRoutes, Product.Valhalla, Product.HereRoutes, Product.HereRoutesNoTraffic -> R.string.use_routes
    Product.MapboxIsochrone -> R.string.use_reach
    Product.MapboxAround -> R.string.use_around
    Product.HereSuggest -> R.string.use_suggestions
    Product.HereImport -> R.string.use_tolls
    Product.MapboxTiles, Product.HereTiles, Product.TomTomTiles, Product.EsriTiles -> R.string.use_tiles
    Product.TomTomIncidents -> R.string.use_incidents
    Product.TomTomTraffic -> R.string.use_traffic
    Product.EsriElevation -> R.string.use_elevation
    Product.Transitous, Product.HereTransit -> R.string.use_transit
    Product.TripadvisorContent, Product.YelpReviews -> R.string.reviews
    Product.Grok -> R.string.use_assistant
    Product.Overpass -> R.string.use_indoor
    Product.AccuWeather -> R.string.weather
}

// ----- The person's own keys -----

@Composable
fun KeysBody(model: AppModel, panel: KeysPanel, padding: PaddingValues) {
    val t = tints
    val wrong = Door.entries.associateWith { OwnKeys.wrong(it, panel.typed[it].orEmpty()) }
    val can = wrong.values.all { it == null } && panel.typed.filterValues { it.isNotEmpty() } != panel.kept
    LazyColumn(contentPadding = padding) {
        item("about") { Text(stringResource(R.string.keys_kept), Modifier.padding(horizontal = 18.dp, vertical = 8.dp), style = Type.small.copy(lineHeight = Type.body.lineHeight), color = t.soft) }
        items(Door.entries, key = { it.id }) { door ->
            val typed = panel.typed[door].orEmpty()
            Heading(door.label, Modifier.padding(top = 8.dp)) {
                if (typed.isNotEmpty()) Text(stringResource(R.string.remove), Modifier.tap(shape = Corners.pill) { panel.typed[door] = "" }.padding(horizontal = 12.dp, vertical = 14.dp), color = t.tint, style = Type.label)
            }
            Field(typed, stringResource(if (door == Door.Mapbox) R.string.key_hint_mapbox else R.string.key_hint, door.label), Modifier.padding(horizontal = 14.dp), hidden = true) { panel.typed[door] = it.trim() }
            val said = when (wrong[door]) {
                OwnKeys.Wrong.Secret -> R.string.key_secret
                OwnKeys.Wrong.Shape -> R.string.key_shape
                null -> keyUse(door)
            }
            Text(stringResource(said), Modifier.padding(horizontal = 18.dp, vertical = 6.dp), style = Type.small, color = if (wrong[door] != null) t.closed else t.soft)
        }
        item("keep") {
            WordButton(stringResource(R.string.keys_save), Modifier.padding(horizontal = 14.dp, vertical = 16.dp).fillMaxWidth(), ground = if (can) t.action else t.fill, ink = if (can) t.onAction else t.soft, enabled = can) { model.keepKeys(panel) }
        }
    }
}

/** What a service gives the app, in a few words. */
private fun keyUse(door: Door): Int = when (door) {
    Door.Mapbox -> R.string.key_use_mapbox
    Door.Here -> R.string.key_use_here
    Door.TomTom -> R.string.key_use_tomtom
    Door.Esri -> R.string.key_use_esri
    Door.Yelp -> R.string.key_use_yelp
    Door.Tripadvisor -> R.string.key_use_tripadvisor
    Door.AccuWeather -> R.string.key_use_accuweather
    Door.Grok -> R.string.key_use_grok
}

// ----- Saved places -----

@Composable
fun SavedHead(model: AppModel) {
    var menu by remember { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::import) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> uri?.let(model::export) }
    TitleHead(stringResource(R.string.saved_places), null, onClose = { model.back() }) {
        Box {
            DiscButton(Icons.More, stringResource(R.string.more), ink = tints.soft) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = Corners.button, containerColor = tints.card) {
                DropdownMenuItem({ Text(stringResource(R.string.import_file)) }, { menu = false; open.launch(arrayOf("*/*")) }, leadingIcon = { Icon(Icons.Import, null, Modifier.size(19.dp)) })
                DropdownMenuItem({ Text(stringResource(R.string.export_json)) }, { menu = false; create.launch("favorites.json") }, leadingIcon = { Icon(Icons.Export, null, Modifier.size(19.dp)) })
                DropdownMenuItem({ Text(stringResource(R.string.export_gpx)) }, { menu = false; create.launch("favorites.gpx") }, leadingIcon = { Icon(Icons.Export, null, Modifier.size(19.dp)) })
                DropdownMenuItem({ Text(stringResource(R.string.export_geojson)) }, { menu = false; create.launch("favorites.geojson") }, leadingIcon = { Icon(Icons.Export, null, Modifier.size(19.dp)) })
            }
        }
    }
}

@Composable
fun SavedBody(model: AppModel, saved: List<SavedPlace>, padding: PaddingValues) {
    var editing by remember { mutableStateOf<SavedPlace?>(null) }
    if (saved.isEmpty()) return Notice(stringResource(R.string.no_saved), Modifier.padding(top = 6.dp), Icons.Star)
    LazyColumn(contentPadding = padding) {
        items(saved.sortedWith(compareBy({ it.role }, { -it.created })), key = { it.id }) { p ->
            val away = model.graph.location.distanceTo(p.position)?.let { model.graph.format.distance(it).toString() }
            ListRow(
                p.name, Modifier.animateItem(),
                under = { Under(listOfNotNull(away, p.where).joinToString(" · ")) },
                lead = { RoleDisc(p.role, p.kind) },
                onClick = { model.openSaved(p) },
                trailing = { DiscButton(Icons.Edit, stringResource(R.string.edit), ground = Color.Transparent, ink = tints.soft) { editing = p } },
            )
        }
    }
    editing?.let { p ->
        var name by remember(p) { mutableStateOf(p.name) }
        val t = tints
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.edit), style = Type.heading) },
            text = {
                BasicTextField(name, { name = it }, Modifier.fillMaxWidth().clip(Corners.button).background(t.fill).padding(16.dp), textStyle = Type.row.copy(color = t.text), singleLine = true, cursorBrush = SolidColor(t.tint))
            },
            confirmButton = { TextButton({ if (name.isNotBlank()) model.graph.saved.save(p.copy(name = name.trim())); editing = null }) { Text(stringResource(R.string.done), color = t.tint) } },
            dismissButton = { TextButton({ model.graph.saved.remove(p.id); editing = null }) { Text(stringResource(R.string.delete), color = t.closed) } },
            containerColor = t.card,
        )
    }
}

// ----- An incident -----

@Composable
fun IncidentHead(model: AppModel, i: Incident) = TitleHead(stringResource(incidentName(i.kind)), i.road, onClose = { model.back() })

@Composable
fun IncidentBody(model: AppModel, i: Incident, padding: PaddingValues) {
    val f = model.graph.format
    LazyColumn(contentPadding = padding) {
        item {
            Column(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(6.dp)) {
                if (i.text.isNotEmpty()) Text(i.text, style = Type.body)
                i.delayS?.takeIf { it >= 60 }?.let { Text(stringResource(R.string.delay_of, org.beyondmaps.core.Format.duration(it)), style = Type.strong, color = tints.late) }
                i.until?.let { Text(stringResource(R.string.until_date, java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT).withLocale(f.locale).withZone(java.time.ZoneId.systemDefault()).format(it)), style = Type.body, color = tints.soft) }
                Text("TomTom", style = Type.small, color = tints.soft)
            }
        }
    }
}

private fun incidentName(kind: String): Int = when (kind) {
    "accident" -> R.string.incident_accident
    "roadWorks", "construction" -> R.string.incident_works
    "roadClosed", "road_closure" -> R.string.incident_closed
    "laneClosed", "lane_restriction" -> R.string.incident_lane
    "jam", "congestion" -> R.string.incident_jam
    "brokenDownVehicle", "disabled_vehicle" -> R.string.incident_breakdown
    "fog", "rain", "ice", "wind", "flooding", "weather" -> R.string.incident_weather
    else -> R.string.incident_other
}
