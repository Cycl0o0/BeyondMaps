package org.beyondmaps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.beyondmaps.R
import org.beyondmaps.core.Category
import org.beyondmaps.core.Found
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Place
import org.beyondmaps.core.Suggestion
import org.beyondmaps.core.folded
import org.beyondmaps.data.Recent
import org.beyondmaps.data.Role
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.location.Permission
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints

/** The first row of the card at rest: where to ask, and the way to one's own things. */
@Composable
fun HomeHead(model: AppModel, onVoice: () -> Unit) {
    val t = tints
    val ask = stringResource(R.string.search_hint)
    Row(Modifier.padding(start = 14.dp, end = 10.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).height(50.dp).clip(Corners.pill).background(t.fill).tap(shape = Corners.pill) { model.openSearch() }.padding(start = 16.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            Icon(Icons.Search, null, Modifier.size(21.dp), t.soft)
            Text(ask, Modifier.weight(1f), color = t.soft, style = Type.row.copy(fontWeight = Type.body.fontWeight))
            DiscButton(Icons.Mic, stringResource(R.string.speak), ground = Color.Transparent, ink = t.soft, size = 42.dp, onClick = onVoice)
        }
        val mine = stringResource(R.string.yours)
        val portrait by model.graph.portrait.picture.collectAsStateWithLifecycle()
        MeDisc(remember(portrait) { portrait?.asImageBitmap() }, Modifier.size(48.dp).tap(shape = CircleShape) { model.openSettings() }.semantics { contentDescription = mine })
    }
}

@Composable
fun HomeBody(model: AppModel, home: HomePanel, settings: org.beyondmaps.data.Settings, saved: List<SavedPlace>, recents: List<Recent>, permission: Permission, padding: PaddingValues, onAllow: () -> Unit) {
    LazyColumn(contentPadding = padding) {
        // An empty map says nothing of why it is empty.
        if (model.graph.styles.none) item("nomap") {
            Notice(stringResource(if (model.graph.styles.starts) R.string.map_no_key else R.string.map_no_token), Modifier.padding(top = 6.dp), Icons.Key, if (model.graph.ownKeys != null) stringResource(R.string.keys) else null) { model.openKeys() }
        }
        item("sharing") { SharingRow(model, Modifier.padding(top = 6.dp)) }
        if (settings.history && settings.yearHidden < yearToTell() && yearInSeason()) item("year") { YearRow(model) { model.graph.settings.change { it.copy(yearHidden = yearToTell()) } } }
        item("favorites") {
            Heading(stringResource(R.string.favorites), Modifier.padding(top = 6.dp), onClick = { model.openSavedList() })
            Favorites(model, home, saved)
        }
        if (permission == Permission.None) item("allow") {
            Notice(stringResource(R.string.allow_location), Modifier.padding(top = 18.dp), Icons.Target, stringResource(R.string.allow), onAllow)
        } else {
            item("board") { NearbyBoard(model, home) }
            item("rentals") { RentalsNearby(model, home) }
        }
        if (recents.isNotEmpty()) {
            item("recents") { Heading(stringResource(R.string.recents), Modifier.padding(top = 16.dp)) }
            items(recents.take(6), key = { "r${it.at}" }) { r -> RecentRow(model, r, Purpose.Find, Modifier.animateItem()) }
        }
    }
}

@Composable
private fun Favorites(model: AppModel, home: HomePanel, saved: List<SavedPlace>) {
    val t = tints
    val house = saved.firstOrNull { it.role == Role.Home }
    val work = saved.firstOrNull { it.role == Role.Work }
    @Composable
    fun under(p: SavedPlace): String? = home.times[p.id]?.let { if (it == 0.0) stringResource(R.string.you_are_here) else org.beyondmaps.core.Format.duration(it) }
    LazyRow(contentPadding = PaddingValues(horizontal = 10.dp)) {
        item { Favorite(Icons.Home, stringResource(R.string.home), house?.let { under(it) } ?: if (house == null) stringResource(R.string.add) else null, if (house == null) t.fill else look(Role.Home).first, if (house == null) t.tint else look(Role.Home).second) { if (house == null) model.openSearch(Purpose.Keep(Role.Home)) else model.openSaved(house) } }
        item { Favorite(Icons.Work, stringResource(R.string.work), work?.let { under(it) } ?: if (work == null) stringResource(R.string.add) else null, if (work == null) t.fill else look(Role.Work).first, if (work == null) t.tint else look(Role.Work).second) { if (work == null) model.openSearch(Purpose.Keep(Role.Work)) else model.openSaved(work) } }
        saved.firstOrNull { it.role == Role.Parked }?.let { p -> item { Favorite(Icons.Parking, stringResource(R.string.parked), under(p) ?: p.where?.substringBefore(','), tints.go, tints.onGo) { model.openSaved(p) } } }
        items(saved.filter { it.role == Role.Favorite }.sortedByDescending { it.created }.take(12), key = { it.id }) { p ->
            Favorite(if (p.kind == Kind.Place || p.kind.isAddress) Icons.Star else Icons.of(p.kind), p.name, under(p), tints.go, tints.onGo) { model.openSaved(p) }
        }
        item { Favorite(Icons.Plus, stringResource(R.string.new_favorite), null, t.fill, t.tint) { model.openSearch() } }
    }
}

@Composable
private fun Favorite(icon: ImageVector, name: String, under: String?, ground: Color, ink: Color, onClick: () -> Unit) {
    Column(Modifier.width(88.dp).tap(onClick = onClick).padding(vertical = 8.dp, horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(62.dp).background(ground, CircleShape), Alignment.Center) { Icon(icon, null, Modifier.size(29.dp), ink) }
        Text(name, Modifier.padding(top = 7.dp), style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(under ?: "", style = Type.small, color = tints.soft, maxLines = 1)
    }
}

/** The next departures of the nearest stop. */
@Composable
private fun NearbyBoard(model: AppModel, home: HomePanel) {
    when (val load = home.board) {
        null -> Unit
        Load.Busy -> Column(Modifier.padding(top = 18.dp)) {
            Waiting(180.dp, 20.dp, Modifier.padding(horizontal = 18.dp))
            Spacer(Modifier.height(8.dp))
            WaitingRows(3)
        }
        is Load.Failed -> Notice(stringResource(R.string.departures_failed, stringResource(org.beyondmaps.Words.failureText(load.failure))), Modifier.padding(top = 18.dp), Icons.Tram)
        is Load.Ready -> load.value?.let { board ->
            Column(Modifier.padding(top = 16.dp)) {
                Heading(board.stop, onClick = { model.openStop(board.stop, board.position, board.stopId, board.lines.firstOrNull()?.kind ?: Kind.Bus) }) {
                    Text(listOfNotNull(model.graph.location.distanceTo(board.position)?.let { model.graph.format.distance(it).toString() }, home.asked?.let { age(it) }).joinToString(" · "), style = Type.small, color = tints.soft)
                }
                // The lines that leave first.
                val now = rememberNow()
                val soon = board.lines.filter { l -> l.next.any { it.time >= now } }.sortedBy { l -> l.next.first { it.time >= now }.time }.take(4)
                soon.forEachIndexed { i, l ->
                    LineRow(model, l) { model.openStop(board.stop, board.position, board.stopId, l.kind ?: Kind.Bus) }
                    if (i < soon.lastIndex) Rule(start = 70.dp)
                }
            }
        }
    }
}

@Composable
fun RecentRow(model: AppModel, r: Recent, purpose: Purpose, modifier: Modifier = Modifier) {
    val t = tints
    ListRow(
        r.text, modifier,
        under = r.where?.let { w -> { Under(w) } },
        lead = { IconDisc(r.kind?.let(Icons::of) ?: Icons.Search, ground = t.fill, ink = t.tint) },
        onLongClick = { model.graph.recents.remove(r) },
        onClick = { model.openRecent(r, purpose) },
    )
}

// ----- Search -----

@Composable
fun SearchHead(model: AppModel, p: SearchPanel, onVoice: () -> Unit) {
    val t = tints
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(p) { focus.requestFocus() }
    val hint = stringResource(
        when (val purpose = p.purpose) {
            Purpose.Find -> R.string.search_hint
            is Purpose.Keep -> if (purpose.role == Role.Home) R.string.where_home else R.string.where_work
            is Purpose.Stop -> if (purpose.index == 0) R.string.where_from else if (purpose.index == purpose.directions.stops.lastIndex) R.string.where_to else R.string.where_stop
        },
    )
    Row(Modifier.padding(start = 14.dp, end = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(50.dp).clip(Corners.pill).background(t.fill).padding(start = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(Icons.Search, null, Modifier.size(21.dp), t.soft)
            BasicTextField(
                p.text, { model.type(p, it) }, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = hint },
                textStyle = Type.row.copy(color = t.text), singleLine = true, cursorBrush = SolidColor(t.tint),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); model.submit(p.text, p.purpose) }),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (p.text.isEmpty()) Text(hint, style = Type.row.copy(fontWeight = Type.body.fontWeight), color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                },
            )
            if (p.text.isEmpty()) DiscButton(Icons.Mic, stringResource(R.string.speak), ground = Color.Transparent, ink = t.soft, size = 42.dp, onClick = onVoice)
            else DiscButton(Icons.Close, stringResource(R.string.clear), ground = t.line, ink = t.soft, size = 24.dp) { model.type(p, "") }
        }
        Text(stringResource(R.string.cancel), Modifier.tap(shape = Corners.pill) { keyboard?.hide(); model.back() }.padding(horizontal = 12.dp, vertical = 15.dp), color = t.tint, style = Type.label.copy(fontSize = Type.body.fontSize))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchBody(model: AppModel, p: SearchPanel, saved: List<SavedPlace>, recents: List<Recent>, padding: PaddingValues) {
    val t = tints
    val keyboard = LocalSoftwareKeyboardController.current
    val typed = p.text.trim()
    val mine by remember(saved, recents) {
        derivedStateOf {
            val q = p.text.trim().folded()
            if (q.length < 2) emptyList()
            else saved.filter { s -> s.name.folded().split(' ').any { it.startsWith(q) } || s.name.folded().startsWith(q) }.take(3)
        }
    }
    var all by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = padding) {
        if (p.purpose is Purpose.Stop) item("here") {
            ListRow(stringResource(R.string.my_position), lead = { IconDisc(Icons.Locate, ground = t.action) }, onClick = {
                keyboard?.hide()
                model.back()
                model.setStop(p.purpose.directions, p.purpose.index, RouteStop(null, null))
            })
        }
        val topo = p.purpose == Purpose.Find && model.graph.grok.available
        if (typed.length < 2) {
            if (topo) item("topo") {
                ListRow(stringResource(R.string.ask_entry), under = { Under(stringResource(R.string.ask_entry_about)) }, lead = { IconDisc(Icons.Chat) }, onClick = { keyboard?.hide(); model.openAsk() })
            }
            if (p.purpose == Purpose.Find) item("categories") {
                Heading(stringResource(R.string.nearby), Modifier.padding(top = 4.dp)) {
                    Text(stringResource(if (all) R.string.less else R.string.more), Modifier.tap(shape = Corners.pill) { all = !all }.padding(10.dp), color = t.tint, style = Type.label)
                }
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), maxItemsInEachRow = 4) {
                    Category.entries.take(if (all) 16 else 8).forEach { c ->
                        Column(Modifier.weight(1f).tap { keyboard?.hide(); model.openCategory(c) }.padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            IconDisc(Icons.of(c.kind), size = 54.dp, ground = t.fill, ink = t.tint)
                            Text(stringResource(c.label), Modifier.padding(top = 6.dp), style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (recents.isNotEmpty()) {
                item("recents") {
                    Heading(stringResource(R.string.recents), Modifier.padding(top = 10.dp)) {
                        Text(stringResource(R.string.clear), Modifier.tap(shape = Corners.pill) { model.graph.recents.clear() }.padding(10.dp), color = t.tint, style = Type.label)
                    }
                }
                items(recents, key = { "r${it.at}" }) { r -> RecentRow(model, r, p.purpose, Modifier.animateItem()) }
            }
            return@LazyColumn
        }
        // A question goes to Topo first; any other text may still be asked of it, at the end.
        val question = topo && org.beyondmaps.core.Questions.like(typed)
        if (question) item("topo") {
            ListRow(stringResource(R.string.ask_entry), under = { Under("« $typed »") }, lead = { IconDisc(Icons.Chat) }, onClick = { keyboard?.hide(); model.openAsk(typed) })
        }
        items(mine, key = { "s${it.id}" }) { s ->
            ListRow(s.name, under = s.where?.let { w -> { Under(w) } }, lead = { RoleDisc(s.role, s.kind) }, onClick = {
                keyboard?.hide()
                model.openFound(Found(Place(s.name, s.position, s.kind, null, fullAddress = s.where), emptyMap()), p.purpose)
            })
        }
        if (p.purpose == Purpose.Find) items(model.categoriesLike(typed), key = { "c$it" }) { c ->
            ListRow(stringResource(c.label), under = { Under(stringResource(R.string.nearby)) }, lead = { IconDisc(Icons.of(c.kind), ground = t.fill, ink = t.tint) }, onClick = { keyboard?.hide(); model.openCategory(c, p.purpose) })
        }
        if (p.suggestions.isEmpty() && p.busy) item("busy") { WaitingRows(4) }
        items(p.suggestions) { s ->
            when (s) {
                is Suggestion.OfPlace -> FoundRow(model, s.found, marked = false) { keyboard?.hide(); model.choose(s, p.purpose) }
                is Suggestion.OfCategory -> Unit
                is Suggestion.OfText -> ListRow(s.title, under = { Under(stringResource(R.string.search_for)) }, lead = { IconDisc(Icons.Search, ground = t.fill, ink = t.tint) }, onClick = { keyboard?.hide(); model.choose(s, p.purpose) })
            }
        }
        p.failure?.let { f -> item("failure") { Notice(stringResource(org.beyondmaps.Words.failureText(f)), Modifier.padding(top = 8.dp), Icons.Offline) } }
        if (!p.busy) item("all") {
            ListRow(stringResource(R.string.search_all, typed), lead = { IconDisc(Icons.Search, ground = t.action) }, onClick = { keyboard?.hide(); model.submit(typed, p.purpose) })
        }
        if (topo && !question) item("topo") {
            ListRow(stringResource(R.string.ask_entry), under = { Under("« $typed »") }, lead = { IconDisc(Icons.Chat, ground = t.fill, ink = t.tint) }, onClick = { keyboard?.hide(); model.openAsk(typed) })
        }
    }
}
