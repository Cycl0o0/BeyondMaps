package org.beyondmaps.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.beyondmaps.R
import org.beyondmaps.core.Alert
import org.beyondmaps.core.Concern
import org.beyondmaps.core.Told
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

// What the networks say of their lines.

/** The messages that change the ride, now. */
val List<Told>.here: List<Told> get() = filter { it.concern == Concern.Here }

/** In one line: the first message in its network's words, and how many more there are. */
@Composable
fun AlertLine(told: List<Told>, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val first = told.firstOrNull() ?: return
    val t = tints
    Row(
        modifier.then(if (onClick != null) Modifier.tap(shape = Corners.badge, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 8.dp) else Modifier),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.WarningFill, stringResource(R.string.alerts_mark), Modifier.size(17.dp), t.late)
        Text(first.alert.title, Modifier.weight(1f, fill = false), style = Type.label, color = t.late, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (told.size > 1) Text("+${told.size - 1}", style = Type.label, color = t.late)
        if (onClick != null) Icon(Icons.Forward, null, Modifier.size(13.dp), t.late)
    }
}

@Composable
fun AlertsHead(model: AppModel, p: AlertsPanel) {
    Row(Modifier.padding(start = 18.dp, end = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        LineBadge(p.line, p.kind, p.color, p.textColor)
        Text(stringResource(R.string.alerts), Modifier.weight(1f), style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DiscButton(Icons.Close, stringResource(R.string.close), ink = tints.soft) { model.back() }
    }
}

/** Those that change the ride in full, then the others, folded to their titles. */
@Composable
fun AlertsBody(model: AppModel, p: AlertsPanel, padding: PaddingValues) {
    LazyColumn(contentPadding = padding) {
        for ((concern, head) in listOf(Concern.Here to null, Concern.Later to R.string.alerts_later, Concern.Aside to R.string.alerts_aside)) {
            val some = p.told.filter { it.concern == concern }
            if (some.isEmpty()) continue
            if (head != null) item("$concern") { Heading(stringResource(head), Modifier.padding(top = if (some === p.told) 0.dp else 12.dp)) }
            itemsIndexed(some, key = { i, _ -> "$concern$i" }) { i, told ->
                if (i > 0) Rule()
                Message(told.alert, open = concern == Concern.Here)
            }
        }
        item("by") { Text(stringResource(R.string.alerts_by), Modifier.padding(horizontal = 18.dp, vertical = 14.dp), style = Type.small, color = tints.soft) }
    }
}

@Composable
private fun Message(a: Alert, open: Boolean) {
    val t = tints
    val context = LocalContext.current
    var whole by rememberSaveable(a.title, a.text) { mutableStateOf(open) }
    val folds = !open && (a.text.isNotEmpty() || a.url != null)
    Column(Modifier.fillMaxWidth().then(if (folds) Modifier.tap(shape = RectangleShape) { whole = !whole } else Modifier).heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text(a.title, Modifier.weight(1f), style = if (open) Type.strong else Type.row)
            if (folds) Icon(if (whole) Icons.Up else Icons.Down, null, Modifier.size(14.dp), t.soft)
        }
        period(a)?.let { Text(it, style = Type.small, color = if (open) t.late else t.soft) }
        if (whole) {
            if (a.text.isNotEmpty()) Text(a.text, Modifier.padding(top = 6.dp), style = Type.body)
            a.url?.let { url -> WordButton(stringResource(R.string.alerts_site), Modifier.padding(top = 10.dp), Icons.Open) { context.open(Intent(Intent.ACTION_VIEW, url.toUri())) } }
        }
    }
}

/** When it holds: `Jusqu’au 4 juillet`, `Du 19 au 21 décembre`. Null when the network does not say. */
@Composable
private fun period(a: Alert): String? {
    val locale = LocalConfiguration.current.locales[0]
    val now = Instant.now()
    val next = a.periods.filter { it.to == null || it.to > now }.minByOrNull { it.from ?: Instant.MIN } ?: return null
    val from = next.from?.takeIf { it > now }
    // Beyond a few years it has no end.
    val to = next.to?.takeIf { it < now.plus(1_000, ChronoUnit.DAYS) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now()
    fun day(at: Instant): String {
        val date = at.atZone(zone)
        val near = ChronoUnit.DAYS.between(today, date.toLocalDate()) in 0..1
        val order = if (locale.language == "fr") "d MMMM" else "MMMM d"
        val words = DateTimeFormatter.ofPattern(if (date.year == today.year || ChronoUnit.DAYS.between(today, date.toLocalDate()) < 200) order else if (locale.language == "fr") "$order yyyy" else "$order, yyyy", locale).format(date)
        return if (near) "$words, ${DateTimeFormatter.ofPattern("HH:mm").format(date)}" else words
    }
    return when {
        from != null && to != null -> if (day(from) == day(to)) day(from) else stringResource(R.string.from_to, day(from), day(to))
        from != null -> stringResource(R.string.from_date, day(from))
        to != null && to.atZone(zone).toLocalDate() == today -> stringResource(R.string.until, DateTimeFormatter.ofPattern("HH:mm").format(to.atZone(zone))).replaceFirstChar { it.uppercase() }
        to != null -> stringResource(R.string.until_date, day(to))
        else -> null
    }
}
