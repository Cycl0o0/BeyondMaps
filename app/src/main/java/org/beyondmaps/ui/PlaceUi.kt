package org.beyondmaps.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Agreement
import org.beyondmaps.core.DayTime
import org.beyondmaps.core.Facts
import org.beyondmaps.core.Format
import org.beyondmaps.core.Found
import org.beyondmaps.core.Kind
import org.beyondmaps.core.OpenStatus
import org.beyondmaps.core.OpeningHours
import org.beyondmaps.core.Service
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Verdict
import org.beyondmaps.data.PlaceExtras
import org.beyondmaps.data.Reply
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.format.TextStyle

/** The title of a panel with its close button, and what else goes there. */
@Composable
fun TitleHead(title: String, under: String?, onClose: () -> Unit, more: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).padding(top = 6.dp)) {
            Text(title, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (under != null) Text(under, style = Type.body, color = tints.soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        more()
        DiscButton(Icons.Close, stringResource(R.string.close), ink = tints.soft, onClick = onClose)
    }
}

// ----- Results -----

@Composable
fun ResultsHead(model: AppModel, p: ResultsPanel) {
    val title = when (val q = p.query) {
        is Query.Text -> q.text
        is Query.Of -> stringResource(q.category.label)
    }
    Column {
        TitleHead(title, null, onClose = { model.back() })
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            Choice(stringResource(R.string.open_now), p.openNow, icon = Icons.Clock) { p.openNow = !p.openNow }
        }
    }
}

@Composable
fun ResultsBody(model: AppModel, p: ResultsPanel, padding: PaddingValues) {
    val result = p.result
    if (result == null) return WaitingRows(6)
    val shown = model.visible(p)
    LazyColumn(contentPadding = padding) {
        if (shown.isEmpty()) item("none") {
            val failure = result.failure
            if (result.waiting) WaitingRows(4)
            else if (failure != null) Notice(stringResource(Words.failureText(failure)), Modifier.padding(top = 8.dp), Icons.Offline, stringResource(R.string.retry)) { model.searchHere(p) }
            else Notice(stringResource(if (p.openNow && result.places.isNotEmpty()) R.string.none_open else R.string.nothing_found), Modifier.padding(top = 8.dp), Icons.Search, if (p.openNow && result.places.isNotEmpty()) stringResource(R.string.show_all) else null) { p.openNow = false }
        }
        items(shown, key = { "${it.best.position.latLon()}${it.best.name}" }) { f -> FoundRow(model, f, modifier = Modifier.animateItem()) { model.openFound(f, p.purpose) } }
        if (shown.isNotEmpty() && !result.waiting) item("sources") { Asked(result.replies) }
    }
}

/** Which services answered a search, and which did not. */
@Composable
private fun Asked(replies: Map<Service, Reply>) {
    val failed = replies.entries.mapNotNull { (s, r) -> (r as? Reply.Failed)?.let { "${s.label} : ${stringResource(Words.failureText(it.failure))}" } }
    Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Stripes(replies.filterValues { it is Reply.Gave }.keys, described = false)
        Text(
            (listOf(stringResource(R.string.answered_by, replies.filterValues { it is Reply.Gave }.keys.joinToString { it.label })) + failed).joinToString("\n"),
            style = Type.small, color = tints.soft,
        )
    }
}

/** A found place in a list: what it is, how far, whether it is open, and who knows it. */
@Composable
fun FoundRow(model: AppModel, found: Found, modifier: Modifier = Modifier, marked: Boolean = true, onClick: () -> Unit) {
    val place = found.best
    val t = tints
    val away = model.graph.location.distanceTo(place.position)?.let { model.graph.format.distance(it).toString() }
    val what = if (place.kind.isAddress) (if (place.kind == Kind.Area) place.fullAddress?.removePrefix("${place.name}, ") else place.address.town) else place.category ?: place.where
    ListRow(
        place.name, modifier,
        under = {
            Under(listOfNotNull(away, what?.replaceFirstChar { it.uppercase() }).joinToString(" · "))
            place.hours?.let { h -> HoursLine(h) }
        },
        lead = { IconDisc(Icons.of(place.kind), ground = if (place.kind.isAddress) t.fill else t.action, ink = if (place.kind.isAddress) t.tint else t.onAction) },
        onClick = onClick,
        trailing = if (marked && found.by.isNotEmpty()) ({ Stripes(found.services) }) else null,
    )
}

/** `Open · closes at 19:30`, in the color of the state. */
@Composable
fun HoursLine(hours: OpeningHours, style: androidx.compose.ui.text.TextStyle = Type.small) {
    val t = tints
    val (state, rest, color) = statusWords(hours)
    Row {
        Text(state, style = style.copy(fontWeight = Type.label.fontWeight), color = color, maxLines = 1)
        if (rest != null) Text(" · $rest", style = style, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun statusWords(hours: OpeningHours): Triple<String, String?, Color> {
    val t = tints
    return when (val s = hours.status(ZonedDateTime.now())) {
        OpenStatus.Always -> Triple(stringResource(R.string.open), stringResource(R.string.always_open), t.open)
        is OpenStatus.Open -> if (s.minutesLeft <= 45) Triple(stringResource(R.string.closes_soon), stringResource(R.string.until, s.at.text), t.late) else Triple(stringResource(R.string.open), stringResource(R.string.until, s.at.text), t.open)
        is OpenStatus.Closed -> Triple(stringResource(R.string.closed), s.at?.let { at -> if (s.inDays == 0) stringResource(R.string.opens_at, at.text) else stringResource(R.string.opens_on, dayName(at), at.text) }, t.closed)
    }
}

@Composable
private fun dayName(at: DayTime): String = DayOfWeek.of(at.day).getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0])

// ----- A place -----

@Composable
fun PlaceHead(model: AppModel, p: PlacePanel) {
    val place = p.found.best
    val context = LocalContext.current
    val under = when {
        p.pinned || place.kind.isAddress -> place.address.town ?: place.fullAddress
        else -> listOfNotNull(place.category?.replaceFirstChar { it.uppercase() }, place.address.area).joinToString(" · ").ifEmpty { null }
    }
    TitleHead(place.name, under, onClose = { model.back() }) {
        DiscButton(Icons.Share, stringResource(R.string.share), ink = tints.soft) { model.sharePlace(p.found) { context.startActivity(it) } }
    }
}

@Composable
fun PlaceBody(model: AppModel, p: PlacePanel, saved: SavedPlace?, technical: Boolean, mode: TravelMode, padding: PaddingValues) {
    val place = p.found.best
    val context = LocalContext.current
    val facts = remember(p.found) { if (p.found.by.isEmpty()) null else Facts(p.found.by) }
    val asked = model.graph.places.asked
    val gone = p.extras?.closedForGood == true || p.opinions.values.any { it.value?.closed == true }
    val photos = p.extras?.photos.orEmpty().ifEmpty { p.opinions.values.flatMap { it.value?.photos.orEmpty() } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // The actions, the figures and the details come before the reviews, and what else there is.
    val reviewsAt = 3 + listOf(gone, photos.isNotEmpty(), facts?.hours != null).count { it }
    LazyColumn(state = list, contentPadding = padding) {
        item("actions") {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                val eta = p.eta
                ActionButton(Icons.of(eta?.first ?: mode), eta?.let { Format.duration(it.second) } ?: stringResource(R.string.directions), primary = true, weight = 1.35f, described = eta?.let { "${stringResource(R.string.directions)}, ${Format.duration(it.second)}" }) { model.directionsTo(place, if (eta?.first == TravelMode.Walk) TravelMode.Walk else mode) }
                place.phone?.let { phone -> ActionButton(Icons.Phone, stringResource(R.string.call)) { context.open(Intent(Intent.ACTION_DIAL, "tel:${phone.filter { it.isDigit() || it == '+' }}".toUri())) } }
                place.website?.let { site -> ActionButton(Icons.Globe, stringResource(R.string.website)) { context.open(Intent(Intent.ACTION_VIEW, site.web())) } }
                ActionButton(if (saved != null) Icons.Star else Icons.Plus, stringResource(if (saved != null) R.string.saved else R.string.save)) { model.toggleSaved(p) }
            }
        }
        if (gone) item("gone") { Notice(stringResource(R.string.closed_for_good), Modifier.padding(top = 10.dp), Icons.Warning) }
        item("glance") { Glance(model, p, facts) { scope.launch { list.animateScrollToItem(reviewsAt) } } }
        if (photos.isNotEmpty()) item("photos") { Photos(model, photos) }
        if (facts?.hours != null) item("hours") { Hours(facts.hours, asked) }
        item("topo") {
            val name = place.name
            TopoAsk(model, if (p.pinned) listOf(stringResource(R.string.ask_q_point, name), stringResource(R.string.ask_q_way, name))
                // The hours shown just above need no question.
                else listOf(stringResource(if (facts?.hours != null) R.string.ask_q_similar else R.string.ask_q_hours, name), stringResource(R.string.ask_q_way, name), stringResource(R.string.ask_q_around, name)), Modifier.padding(top = 4.dp))
        }
        if (p.pinned || place.kind.isAddress) {
            item("tools") { PointTools(model, place.position, place.name) }
            item("address") { if (p.found.by.isEmpty() && p.checking) WaitingRows(2, Modifier.padding(top = 14.dp)) else AddressFacts(model, p.found, place.position) }
            if (p.found.by.isNotEmpty()) item("compare") { Compare(model, p) }
            item("around") { AroundFacts(model, p.info) }
            item("coordinates") { CoordinateFacts(model, place.position, mine = false) }
        } else item("details") { Details(model, p, facts, asked, technical) }
        if (p.opinions.isNotEmpty()) item("reviews") { ReviewsBlock(model, p) }
        p.extras?.busy?.get(ZonedDateTime.now().dayOfWeek.value)?.let { item("busy") { Crowds(it) } }
        p.extras?.let { x -> if (x.attributes.isNotEmpty()) item("attributes") { Attributes(x) } }
        if (!p.checking && p.found.by.isEmpty() && p.failure != null) item("failure") { Notice(stringResource(Words.failureText(p.failure!!)), Modifier.padding(top = 12.dp), Icons.Offline) }
    }
}

/** The country the phone is set to, whatever language the app speaks; empty when it is set to none. */
internal fun homeCountry(): String = android.content.res.Resources.getSystem().configuration.locales[0].country

/** An address without its country, when that is the one the phone is set to. */
internal fun String.homely(country: String?, code: String?): String =
    if (country != null && code == homeCountry()) removeSuffix(", $country") else this

/** A number as it is dialled where the phone is: `01 99 00 12 34` rather than `+33 1 99 00 12 34` in France. */
internal fun String.dialled(): String {
    val digits = filter { it.isDigit() || it == '+' }
    if (homeCountry() == "FR" && digits.startsWith("+33") && digits.length == 12) return ("0" + digits.drop(3)).chunked(2).joinToString(" ")
    return android.telephony.PhoneNumberUtils.formatNumber(this, homeCountry()) ?: this
}

internal fun String.web() = (if (startsWith("http://") || startsWith("https://")) this else "https://$this").toUri()

internal fun Context.open(intent: Intent) {
    try {
        startActivity(intent)
    } catch (e: android.content.ActivityNotFoundException) {
        // No app for it on this phone: nothing to do.
    }
}

/** The facts read at a glance, side by side: hours, rating, price, distance, and who stands behind the place. */
@Composable
private fun Glance(model: AppModel, p: PlacePanel, facts: Facts?, onReviews: () -> Unit) {
    val place = p.found.best
    val t = tints
    val rated = p.rating
    val rating = rated?.first ?: p.extras?.rating ?: place.rating
    val cells = buildList<Pair<String, @Composable () -> Unit>> {
        place.hours?.let { h ->
            add(stringResource(R.string.hours) to { statusWords(h).let { (state, _, color) -> Text(state, style = Type.strong, color = color, maxLines = 1) } })
        }
        rating?.let { r ->
            add(stringResource(R.string.rating) to {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Star, null, Modifier.padding(end = 4.dp).size(16.dp), t.text)
                    Text(String.format(model.graph.locale, "%.1f", r), style = Type.strong)
                    if (rated != null) Text(String.format(model.graph.locale, " (%,d)", rated.second), style = Type.small, color = t.soft)
                }
            })
        }
        place.price?.let { add(stringResource(R.string.price) to { Text(it.replace('$', '€'), style = Type.strong) }) }
        model.graph.location.distanceTo(place.position)?.let { d -> add(stringResource(R.string.distance) to { Text(model.graph.format.distance(d).toString(), style = Type.strong, maxLines = 1) }) }
        if (p.checking || p.found.by.isNotEmpty()) add(stringResource(R.string.sources) to {
            LiveStripes(p.heard, facts?.position?.agree ?: p.found.services, if (p.checking) emptySet() else facts?.position?.differ?.keys.orEmpty(), p.checking)
        })
    }
    val links = buildMap<String, () -> Unit> {
        if (!p.checking) put(stringResource(R.string.sources)) { model.openSources(p) }
        if (rated != null) put(stringResource(R.string.rating), onReviews)
    }
    Cells(cells, links)
}

/** A few figures side by side, each under its name. [links]: those that lead somewhere. */
@Composable
internal fun Cells(cells: List<Pair<String, @Composable () -> Unit>>, links: Map<String, () -> Unit> = emptyMap()) {
    if (cells.isEmpty()) return
    val t = tints
    Row(Modifier.padding(top = 12.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        cells.forEachIndexed { i, (label, value) ->
            if (i > 0) Box(Modifier.padding(horizontal = 14.dp).width(1.dp).fillMaxHeight(0.7f).background(t.line))
            Column(links[label]?.let { Modifier.tap(shape = Corners.badge, onClick = it) } ?: Modifier) {
                Text(label, style = Type.small, color = t.soft, maxLines = 1)
                Box(Modifier.heightIn(min = 24.dp), Alignment.CenterStart) { value() }
            }
        }
    }
}

@Composable
private fun Photos(model: AppModel, urls: List<String>) {
    var missing by remember(urls) { mutableStateOf(emptySet<String>()) }
    val size = with(LocalDensity.current) { 176.dp.roundToPx() }
    val shown = urls.filter { it !in missing }.take(12)
    if (shown.isEmpty()) return
    LazyRow(Modifier.padding(top = 14.dp), contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(shown, key = { it }) { url ->
            val image by produceState(model.graph.images.cached(url), url) {
                if (value == null) {
                    value = model.graph.images.load(url, size)
                    if (value == null) missing = missing + url
                }
            }
            val bitmap = image
            Box(Modifier.size(150.dp, 176.dp).clip(Corners.group).background(tints.fill)) {
                if (bitmap != null) Image(bitmap.asImageBitmap(), stringResource(R.string.photo), Modifier.fillMaxWidth().fillMaxHeight(), contentScale = ContentScale.Crop)
            }
        }
    }
}

/** A group of lines on a quiet ground. */
@Composable
private fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Column(modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp).fillMaxWidth().clip(Corners.group).background(tints.fill)) { content() }

@Composable
private fun Hours(verdict: Verdict<OpeningHours>, asked: Set<Service>) {
    var open by remember { mutableStateOf(false) }
    val t = tints
    val hours = verdict.value
    Group {
        Column(Modifier.tap(shape = Corners.group) { open = !open }.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.hours), style = Type.small, color = t.soft)
                    HoursLine(hours, Type.row)
                }
                Stripes(verdict.agree, differ = verdict.differ.keys)
                Icon(if (open) Icons.Up else Icons.Down, stringResource(if (open) R.string.less else R.string.more), Modifier.padding(start = 10.dp).size(18.dp), t.soft)
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(top = 10.dp)) {
                    val today = ZonedDateTime.now().dayOfWeek
                    for (day in DayOfWeek.entries) Week(day, hours, today == day)
                    for ((service, other) in verdict.differ) {
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.says_otherwise, service.label), style = Type.small, color = t.late)
                            Text(other.ranges(today).joinToString("\n").ifEmpty { if (other.always) stringResource(R.string.always_open) else stringResource(R.string.closed) }, style = Type.figures, color = t.late)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Week(day: DayOfWeek, hours: OpeningHours, today: Boolean) {
    val name = day.getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0]).replaceFirstChar { it.uppercase() }
    val weight = if (today) Type.strong.fontWeight else Type.figures.fontWeight
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), Arrangement.SpaceBetween) {
        Text(name, style = Type.figures.copy(fontWeight = weight))
        Text(if (hours.always) stringResource(R.string.always_open) else hours.ranges(day).joinToString("\n").ifEmpty { stringResource(R.string.closed) }, style = Type.figures.copy(fontWeight = weight))
    }
}

@Composable
private fun Details(model: AppModel, p: PlacePanel, facts: Facts?, asked: Set<Service>, technical: Boolean) {
    val place = p.found.best
    val context = LocalContext.current
    val copy = rememberCopy(model)
    Group {
        val rows = buildList<@Composable () -> Unit> {
            place.where?.homely(place.address.country, place.address.countryCode)?.let { where -> add { Detail(stringResource(R.string.address), where, facts?.address?.let { { Stripes(it.agree, differ = it.differ.keys) } }) { copy(where) } } }
            place.phone?.let { phone -> add { Detail(stringResource(R.string.phone), phone.dialled(), facts?.phone?.let { { Stripes(it.agree, differ = it.differ.keys) } }) { context.open(Intent(Intent.ACTION_DIAL, "tel:${phone.filter { it.isDigit() || it == '+' }}".toUri())) } } }
            place.website?.let { site -> add { Detail(stringResource(R.string.website), Agreement.host(site) ?: site, facts?.website?.let { { Stripes(it.agree, differ = it.differ.keys) } }) { context.open(Intent(Intent.ACTION_VIEW, site.web())) } } }
            if (technical) {
                add { Detail(stringResource(R.string.coordinates), place.position.decimal(), null) { copy(place.position.decimal()) } }
                p.elevation?.let { e -> add { Detail(stringResource(R.string.elevation), model.graph.format.elevation(e).toString(), null, null) } }
                add { Detail(stringResource(R.string.about_point), stringResource(R.string.about_point_more), { Icon(Icons.Forward, null, Modifier.size(14.dp), tints.soft) }) { model.dropPin(place.position, null) } }
            }
        }
        rows.forEachIndexed { i, row ->
            if (i > 0) Rule(start = 16.dp, end = 0.dp)
            row()
        }
    }
    if (p.found.by.isNotEmpty() || p.checking) Compare(model, p)
}

/** The way to what each service says. */
@Composable
private fun Compare(model: AppModel, p: PlacePanel) {
    Row(
        Modifier.padding(start = 18.dp, end = 10.dp, top = 4.dp).fillMaxWidth().tap(shape = Corners.badge, enabled = !p.checking) { model.openSources(p) }.heightIn(min = 48.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Text(stringResource(if (p.checking) R.string.checking else R.string.compare_sources), Modifier.weight(1f), style = Type.small, color = if (p.checking) tints.soft else tints.tint)
        if (!p.checking) Icon(Icons.Forward, null, Modifier.size(14.dp), tints.soft)
    }
}

@Composable
private fun Detail(label: String, value: String, mark: (@Composable () -> Unit)?, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.tap(shape = androidx.compose.ui.graphics.RectangleShape, onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = Type.small, color = tints.soft)
            Text(value, style = Type.row)
        }
        mark?.invoke()
    }
}

/** Puts a text on the clipboard, and says so where the system does not. */
@Composable
fun rememberCopy(model: AppModel): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return { text -> scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(text, text))) } }
}

@Composable
private fun Crowds(hours: List<Int>) {
    val words = listOf(stringResource(R.string.crowd_quiet), stringResource(R.string.crowd_some), stringResource(R.string.crowd_busy), stringResource(R.string.crowd_very))
    Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp)) {
        Text(stringResource(R.string.crowds), style = Type.heading)
        CrowdChart(hours, ZonedDateTime.now().hour, { words[(it / 26).coerceIn(0, 3)] }, Modifier.padding(top = 4.dp))
    }
}

/** What Mapbox's records say is true of a place, those worth knowing before going. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Attributes(x: PlaceExtras) {
    val known: List<Triple<String, ImageVector, Int>> = listOf(
        Triple("lgbtq_friendly", Icons.Rainbow, R.string.attr_lgbtq),
        Triple("accommodation_wheelchair_accessible_entrance", Icons.Wheelchair, R.string.attr_wheelchair),
        Triple("feature_outdoor_seating", Icons.Outdoor, R.string.attr_outdoor),
        Triple("offering_vegan_options", Icons.Vegetable, R.string.attr_vegan),
        Triple("offering_vegetarian_options", Icons.Vegetable, R.string.attr_vegetarian),
        Triple("feature_wi_fi", Icons.Wifi, R.string.attr_wifi),
        Triple("service_takeout", Icons.Takeaway, R.string.attr_takeaway),
        Triple("dog_friendly", Icons.Dog, R.string.attr_dogs),
        Triple("environment_quiet", Icons.Calm, R.string.attr_quiet),
        Triple("feature_unisex_restroom", Icons.Family, R.string.attr_unisex),
        Triple("payment_type_mobile_nfc", Icons.Money, R.string.attr_contactless),
    )
    val shown = known.filter { it.first in x.attributes }
    if (shown.isEmpty()) return
    FlowRow(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp), Arrangement.spacedBy(14.dp), Arrangement.spacedBy(10.dp)) {
        for ((_, icon, label) in shown) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.padding(end = 6.dp).size(18.dp), tints.tint)
            Text(stringResource(label), style = Type.small)
        }
    }
}

// ----- Who says what -----

@Composable
fun SourcesBody(model: AppModel, p: SourcesPanel, padding: PaddingValues) {
    val found = p.place.found
    val facts = remember(found) { Facts(found.by) }
    val t = tints
    val asked = model.graph.places.asked
    val today = ZonedDateTime.now().dayOfWeek
    LazyColumn(contentPadding = padding) {
        item("how") {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Stripes(Service.entries.toSet(), width = 34.dp, height = 27.dp, described = false)
                Text(stringResource(R.string.stripes_explained), style = Type.small, color = t.soft)
            }
        }
        facts.address?.let { item { Said(stringResource(R.string.address), it, asked) { v -> v } } }
        facts.position?.let { v ->
            item {
                Said(stringResource(R.string.position), v, asked) { at -> at.decimal() }
                if (found.by.size > 1) Text(stringResource(R.string.spread, Agreement.spread(found.by.values.map { it.position })), Modifier.padding(horizontal = 18.dp), style = Type.small, color = t.soft)
            }
        }
        facts.hours?.let { item { Said(stringResource(R.string.hours_today), it, asked) { h -> if (h.always) stringResource(R.string.always_open) else h.ranges(today).joinToString(", ").ifEmpty { stringResource(R.string.closed) } } } }
        facts.phone?.let { item { Said(stringResource(R.string.phone), it, asked) { v -> v.dialled() } } }
        facts.website?.let { item { Said(stringResource(R.string.website), it, asked) { v -> Agreement.host(v) ?: v } } }
        item("names") {
            Heading(stringResource(R.string.name), Modifier.padding(top = 14.dp))
            for (s in Service.entries) if (s in asked) Saying(s, found.by[s]?.name, null)
        }
    }
}

@Composable
private fun <T> Said(title: String, verdict: Verdict<T>, asked: Set<Service>, words: @Composable (T) -> String) {
    Heading(title, Modifier.padding(top = 14.dp)) { Stripes(verdict.agree, differ = verdict.differ.keys) }
    val kept = words(verdict.value)
    for (s in Service.entries) if (s in asked) Saying(s, if (s in verdict.agree) kept else verdict.differ[s]?.let { words(it) }, s in verdict.agree)
}

@Composable
private fun Saying(service: Service, text: String?, agrees: Boolean?) {
    val t = tints
    Row(Modifier.padding(horizontal = 18.dp, vertical = 5.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Stripes(if (text != null) setOf(service) else emptySet(), described = false)
        Text(service.label, Modifier.width(70.dp), style = Type.label)
        Text(text ?: stringResource(R.string.no_answer), Modifier.weight(1f), style = Type.small, color = if (text == null) t.soft else if (agrees == false) t.late else t.text)
    }
}
