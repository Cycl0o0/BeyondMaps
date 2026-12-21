package org.beyondmaps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Format
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Place
import org.beyondmaps.core.Prose
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import kotlin.math.roundToInt

// Topo, the assistant, in the card: what was asked, what it used of the app and what came of it, its answer, and the
// field to ask in. Its rows are the app's own rows, and open the app's own panels.

@Composable
fun AskHead(model: AppModel, p: AskPanel) = TitleHead(stringResource(R.string.ask_name), stringResource(R.string.ask_under), onClose = { model.back() }) {
    if (p.said.isNotEmpty()) DiscButton(Icons.Edit, stringResource(R.string.ask_new), ink = tints.tint) { model.restart(p) }
}

@Composable
fun AskBody(model: AppModel, p: AskPanel, padding: PaddingValues, onVoice: () -> Unit) {
    val list = rememberLazyListState()
    val last = p.said.lastOrNull()
    // What was just said comes to the top of what is in sight, and stays there while it is written.
    LaunchedEffect(p.said.size) { if (p.said.isNotEmpty()) list.animateScrollToItem(p.said.lastIndex) }
    LaunchedEffect((last as? Said.Answer)?.text?.length) { if (p.said.isNotEmpty() && !list.isScrollInProgress) list.scrollToItem(p.said.lastIndex) }
    val card = model.card
    val bar = padding.calculateBottomPadding()
    Column(
        Modifier.fillMaxSize().layout { measurable, constraints ->
            // The panel ends where the card is cut, so that the field to ask in stays at its edge: read while laid out, as the card moves.
            val hidden = if (card.wide) 0 else (card.full - card.height).roundToInt().coerceAtLeast(0)
            val height = (constraints.maxHeight - maxOf(hidden, bar.roundToPx())).coerceAtLeast(0)
            val placeable = measurable.measure(constraints.copy(minHeight = minOf(constraints.minHeight, height), maxHeight = height))
            layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
        },
    ) {
        LazyColumn(Modifier.weight(1f), list, contentPadding = PaddingValues(bottom = 8.dp)) {
            if (p.said.isEmpty()) item("hello") { Welcome(model, p) }
            itemsIndexed(p.said, key = { i, s -> "$i${s.javaClass.simpleName}" }) { _, s -> Saying(model, p, s) }
            item("busy") { if (p.busy && last !is Said.Answer && last !is Said.Leave) Thinking() }
            if (p.said.isNotEmpty()) item("by") { Text(stringResource(R.string.ask_by), Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = Type.small, color = tints.soft) }
        }
        PromptBar(model, p, onVoice)
    }
}

/** Before anything is asked: what it can do, what leaves the phone, and a few questions to begin with. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Welcome(model: AppModel, p: AskPanel) {
    val t = tints
    Column(Modifier.padding(horizontal = 18.dp).padding(top = 4.dp, bottom = 8.dp)) {
        Text(stringResource(R.string.ask_hello), style = Type.body)
        FlowRow(Modifier.padding(top = 14.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            for (id in listOf(R.string.ask_try_cafe, R.string.ask_try_home, R.string.ask_try_bike, R.string.ask_try_here, R.string.ask_try_year)) {
                val q = stringResource(id)
                Text(q, Modifier.clip(Corners.pill).background(t.fill).tap(shape = Corners.pill) { model.ask(p, q) }.heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 10.dp), style = Type.label, color = t.tint)
            }
        }
        Text(model.graph.site?.let { stringResource(R.string.ask_privacy_through, it.host) } ?: stringResource(R.string.ask_privacy), Modifier.padding(top = 16.dp), style = Type.small, color = t.soft)
    }
}

@Composable
private fun Saying(model: AppModel, p: AskPanel, s: Said) {
    when (s) {
        is Said.Question -> Question(s.text)
        is Said.Answer -> Answer(s.text)
        is Said.Use -> UseRow(model, s)
        is Said.Leave -> LeaveRow(model, s)
        is Said.Problem -> Notice(stringResource(R.string.ask_failed, stringResource(Words.failureText(s.failure))), Modifier.padding(vertical = 6.dp), Icons.Offline, stringResource(R.string.retry)) { model.retry(p) }
    }
}

/** What the person asked: on the right, on Fill. */
@Composable
private fun Question(text: String) = Box(Modifier.fillMaxWidth().padding(start = 56.dp, end = 14.dp, top = 10.dp, bottom = 4.dp), Alignment.CenterEnd) {
    Text(text, Modifier.clip(Corners.button).background(tints.fill).padding(horizontal = 14.dp, vertical = 10.dp), style = Type.body)
}

/** Topo's words, as text: bold where it says so, lists with their marks. */
@Composable
private fun Answer(text: String) {
    val prose = remember(text) { prose(text) }
    Text(prose, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), style = Type.body)
}

private fun prose(text: String): AnnotatedString = buildAnnotatedString {
    for ((i, line) in Prose.read(text).withIndex()) {
        if (i > 0) append('\n')
        val mark = line.mark
        if (mark != null) pushStyle(ParagraphStyle(textIndent = TextIndent(restLine = 16.sp)))
        if (mark != null) append("$mark ")
        for (part in line.parts) if (part.bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part.text) } else append(part.text)
        if (mark != null) pop()
    }
}

/** While Topo writes: the shape of a line, breathing. */
@Composable
private fun Thinking() = Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
    Waiting(220.dp, 14.dp)
    Waiting(140.dp, 14.dp, Modifier.padding(top = 8.dp))
}

/** A tool of the app Topo used: its icon, what it asked, and what came of it; a touch shows the question in full. */
@Composable
private fun UseRow(model: AppModel, u: Said.Use) {
    val t = tints
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().tap(shape = androidx.compose.ui.graphics.RectangleShape) { open = !open }.heightIn(min = 40.dp).padding(horizontal = 18.dp, vertical = 6.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            Icon(iconOf(u.tool), null, Modifier.size(18.dp), if (u.failure != null) t.closed else t.tint)
            // What it did is read whole; what came of it takes the room left.
            Text(u.label, style = Type.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box(Modifier.weight(1f)) {
                when {
                    !u.done -> Waiting(48.dp, 10.dp)
                    u.failure != null -> Text(stringResource(Words.failureText(u.failure!!)), style = Type.small, color = t.closed, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    u.told != null -> Text(u.told!!, style = Type.small, color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (open && u.asked.isNotEmpty()) Text(u.asked, Modifier.padding(start = 46.dp, end = 18.dp, bottom = 6.dp), style = Type.small, color = t.soft)
        u.shown?.let { Finding(model, it) }
    }
}

private fun iconOf(tool: String) = when (tool) {
    "map_context", "show_on_map" -> Icons.Layers
    "where_am_i" -> Icons.Locate
    "address", "what_is_here" -> Icons.Pin
    "search_places", "place_details" -> Icons.Search
    "directions" -> Icons.Directions
    "departures" -> Icons.Tram
    "shared_vehicles" -> Icons.Bike
    "traffic" -> Icons.Traffic
    "reach" -> Icons.Timer
    "saved_places" -> Icons.Star
    "history_day", "year_summary" -> Icons.Past
    "weather" -> Icons.SunCloud
    else -> Icons.Info
}

/** What a tool found, as the app shows it everywhere else: a touch opens it in its own panel. */
@Composable
private fun Finding(model: AppModel, s: Finding) {
    val t = tints
    when (s) {
        is Finding.Places -> for (f in s.list.take(5)) FoundRow(model, f) { model.openFound(f) }
        is Finding.Routes -> for ((i, r) in s.list.take(3).withIndex()) {
            val f = model.graph.format
            ListRow(
                Format.duration(r.durationS),
                under = { Under(listOfNotNull(f.distance(r.distanceM).toString(), r.summary.ifEmpty { null }).joinToString(" · ")) },
                lead = { IconDisc(Icons.of(s.mode), ground = if (i == 0) t.action else t.fill, ink = if (i == 0) t.onAction else t.tint) },
                trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), t.soft) },
                onClick = {
                    val at = s.to.position
                    val from = s.from.position
                    if (at != null && from != null) model.directionsFrom(from, s.from.name, Place(s.to.name ?: model.graph.context.getString(R.string.destination), at, Kind.Place, null), s.mode)
                },
            )
        }
        is Finding.Lines -> for (l in s.board.lines.take(4)) LineRow(model, l) { model.openStop(s.board.stop, s.board.position, s.board.stopId, l.kind ?: Kind.Bus) }
        is Finding.Rentals -> for (r in s.list.take(4)) RentalRow(model, r) { model.openRental(r, System.currentTimeMillis()) }
        is Finding.Day -> ListRow(stringResource(R.string.ask_open_day), lead = { IconDisc(Icons.Past, ground = t.fill, ink = t.tint) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), t.soft) }, onClick = { model.openTimeline(s.date) })
        is Finding.Sky -> SkyRow(model, s.glance) { model.openWeather(s.at) }
        // The row opens the year's story: out of its season there is none to open.
        is Finding.Year -> if (yearInSeason()) ListRow(stringResource(R.string.year_title, s.year), lead = { IconDisc(Icons.Play, ground = t.fill, ink = t.tint) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), t.soft) }, onClick = { model.openYear(s.year) })
    }
}

/** Topo would read the history: the person decides, once for the conversation. */
@Composable
private fun LeaveRow(model: AppModel, l: Said.Leave) {
    val t = tints
    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().clip(Corners.group).background(t.fill).padding(16.dp)) {
        Text(stringResource(R.string.ask_leave, l.label), style = Type.body)
        when (l.given) {
            null -> Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
                WordButton(stringResource(R.string.ask_allow), Modifier.weight(1f), ground = t.action, ink = t.onAction) { model.answer(l, true) }
                WordButton(stringResource(R.string.ask_refuse), Modifier.weight(1f), ground = t.card, ink = t.tint) { model.answer(l, false) }
            }
            true -> Text(stringResource(R.string.ask_allowed), Modifier.padding(top = 8.dp), style = Type.small, color = t.soft)
            false -> Text(stringResource(R.string.ask_refused), Modifier.padding(top = 8.dp), style = Type.small, color = t.soft)
        }
    }
}

/** Where to ask: a field as the search's, the voice, and the disc that sends; a square while Topo writes. */
@Composable
private fun PromptBar(model: AppModel, p: AskPanel, onVoice: () -> Unit) {
    val t = tints
    val keyboard = LocalSoftwareKeyboardController.current
    val hint = stringResource(R.string.ask_hint)
    fun send() {
        keyboard?.hide()
        model.ask(p, p.text)
    }
    Row(Modifier.padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 50.dp).clip(Corners.pill).background(t.fill).padding(start = 16.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            BasicTextField(
                p.text, { p.text = it }, Modifier.weight(1f).padding(vertical = 13.dp).semantics { contentDescription = hint },
                // One line: the key of the keyboard sends, as the disc does.
                textStyle = Type.row.copy(color = t.text, fontWeight = Type.body.fontWeight), singleLine = true, cursorBrush = SolidColor(t.tint),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (p.text.isEmpty()) Text(hint, style = Type.row.copy(fontWeight = Type.body.fontWeight), color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                },
            )
            if (p.text.isEmpty() && !p.busy) DiscButton(Icons.Mic, stringResource(R.string.speak), ground = Color.Transparent, ink = t.soft, size = 42.dp, onClick = onVoice)
        }
        when {
            p.busy -> DiscButton(Icons.Stop, stringResource(R.string.ask_stop), ground = t.fill, ink = t.text, size = 42.dp) { model.stop(p) }
            else -> DiscButton(Icons.Send, stringResource(R.string.ask_send), ground = if (p.text.isBlank()) t.fill else t.action, ink = if (p.text.isBlank()) t.soft else t.onAction, size = 42.dp) { if (p.text.isNotBlank()) send() }
        }
    }
}

/**
 * Topo, where one already is: a quiet row of two or three questions about what the panel shows, after what matters most
 * in it. A touch asks Topo, which reads the panel underneath (map_context). Nothing without a key for xAI.
 */
@Composable
fun TopoAsk(model: AppModel, questions: List<String>, modifier: Modifier = Modifier) {
    if (!model.graph.grok.available || questions.isEmpty()) return
    val t = tints
    val name = stringResource(R.string.ask_entry)
    androidx.compose.foundation.lazy.LazyRow(
        modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { contentDescription = name },
        contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        item { Icon(Icons.Chat, null, Modifier.padding(end = 2.dp).size(20.dp), t.tint) }
        items(questions.size) { i ->
            val q = questions[i]
            Text(q, Modifier.clip(Corners.pill).background(t.fill).tap(shape = Corners.pill) { model.openAsk(q) }.heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 10.dp), style = Type.label, color = t.tint, maxLines = 1)
        }
    }
}
