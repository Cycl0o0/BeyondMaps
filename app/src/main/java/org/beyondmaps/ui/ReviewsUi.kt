package org.beyondmaps.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.data.Critic
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Review
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Five stars, filled up to [rating]. */
@Composable
fun Stars(rating: Double, size: Dp = 15.dp, modifier: Modifier = Modifier) {
    val t = tints
    val full = if (t.dark) t.go else t.text
    Box(modifier.clearAndSetSemantics { contentDescription = "$rating / 5" }) {
        Row(
            Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                // The ink runs to the exact fraction of the row.
                val x = this.size.width * (rating / 5).toFloat()
                drawRect(full, Offset.Zero, Size(x, this.size.height), blendMode = BlendMode.SrcIn)
                drawRect(t.line, Offset(x, 0f), Size(this.size.width - x, this.size.height), blendMode = BlendMode.SrcIn)
            },
        ) { repeat(5) { Icon(Icons.Star, null, Modifier.size(size), full) } }
    }
}

/** What visitors think, whatever site they wrote on: one rating, how it is made up, then their words. */
@Composable
fun ReviewsBlock(model: AppModel, p: PlacePanel) {
    val context = LocalContext.current
    val t = tints
    val opinions = Critic.entries.mapNotNull { p.opinions[it].value }
    val rating = p.rating
    val busy = p.opinions.values.any { it is Load.Busy }
    if (rating == null && !busy && p.unread.isEmpty()) return
    var all by remember { mutableStateOf(false) }
    Column {
        Heading(stringResource(R.string.reviews), Modifier.padding(top = 18.dp))
        Column(Modifier.padding(horizontal = 14.dp).padding(top = 2.dp).fillMaxWidth().clip(Corners.group).background(t.fill)) {
            if (rating == null && busy) Row(Modifier.padding(16.dp), Arrangement.spacedBy(20.dp)) {
                Waiting(74.dp, 62.dp)
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) { repeat(3) { Waiting(190.dp, 12.dp) } }
            } else if (rating != null) {
                val stars = opinions.flatMap { it.stars.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
                Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(22.dp), Alignment.CenterVertically) {
                    Column {
                        Text(String.format(model.graph.locale, "%.1f", rating.first), style = Type.number)
                        Stars(rating.first, 16.dp)
                        Text(pluralStringResource(R.plurals.reviews_count, rating.second, String.format(model.graph.locale, "%,d", rating.second)), Modifier.padding(top = 4.dp), style = Type.small, color = t.soft)
                    }
                    if (stars.isNotEmpty()) Breakdown(model, stars, Modifier.weight(1f))
                }
                val parts = opinions.flatMap { it.parts }
                if (parts.isNotEmpty()) Text(parts.joinToString(" · ") { (name, r) -> "$name\u00A0${String.format(model.graph.locale, "%.1f", r)}" }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), style = Type.small, color = t.soft)
                Rule(start = 16.dp, end = 0.dp)
                // Who says so, and the way to their pages.
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    opinions.forEachIndexed { i, o ->
                        if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 12.dp).background(t.line))
                        Row(Modifier.weight(1f).tap(shape = RectangleShape) { o.url?.let { context.open(Intent(Intent.ACTION_VIEW, it.toUri())) } }.heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${o.critic.label} ${o.rating?.let { String.format(model.graph.locale, "%.1f", it) }.orEmpty()}", Modifier.weight(1f), style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Open, stringResource(R.string.open_site, o.critic.label), Modifier.size(15.dp), t.soft)
                        }
                    }
                }
            }
            if (!busy && p.unread.isNotEmpty()) {
                if (rating != null) Rule(start = 16.dp, end = 0.dp)
                Unread(p) { model.askAgain(p) }
            }
        }
        val written = p.reviews.values.flatten().sortedByDescending { it.date }
        (if (all) written else written.take(3)).forEachIndexed { i, r ->
            if (i > 0) Rule()
            ReviewRow(model, r) { r.url?.let { context.open(Intent(Intent.ACTION_VIEW, it.toUri())) } }
        }
        if (written.size > 3) Box(Modifier.fillMaxWidth().tap(shape = RectangleShape) { all = !all }.heightIn(min = 48.dp), Alignment.Center) {
            Text(if (all) stringResource(R.string.less) else stringResource(R.string.see_all, written.size), style = Type.label, color = t.tint)
        }
    }
}

/** The sites that gave no answer, and why: without it, a fault would look like a place nobody wrote about. */
@Composable
private fun Unread(p: PlacePanel, onRetry: () -> Unit) {
    val t = tints
    val again = p.unread.values.any { it != Failure.OverAllowance && it != Failure.OverDay }
    Row(Modifier.fillMaxWidth().then(if (again) Modifier.tap(shape = RectangleShape, onClick = onRetry) else Modifier).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            for ((critic, why) in p.unread) {
                val text = if (why == Failure.OverAllowance) stringResource(R.string.critic_spent, critic.label)
                else stringResource(R.string.critic_failed, critic.label, stringResource(Words.failureText(why)).replaceFirstChar { it.lowercase() })
                Text(text, style = Type.small, color = t.soft)
            }
        }
        if (again) Text(stringResource(R.string.retry), style = Type.label, color = t.tint)
    }
}

/** How many gave each number of stars. */
@Composable
private fun Breakdown(model: AppModel, stars: Map<Int, Int>, modifier: Modifier) {
    val t = tints
    val most = stars.values.max().coerceAtLeast(1)
    Column(modifier, Arrangement.spacedBy(2.dp)) {
        for (n in 5 downTo 1) {
            val count = stars[n] ?: 0
            Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$n / 5 : $count" }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text("$n", Modifier.width(10.dp), style = Type.small, color = t.soft)
                Box(Modifier.weight(1f)) { Box(Modifier.fillMaxWidth((count / most.toFloat()).coerceAtLeast(0.012f)).height(6.dp).clip(Corners.pill).background(t.mark)) }
                Text(String.format(model.graph.locale, "%,d", count), Modifier.width(42.dp), style = Type.small, color = t.soft, textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun ReviewRow(model: AppModel, r: Review, onClick: () -> Unit) {
    val t = tints
    val date = r.date?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(model.graph.locale).format(it) }
    Column(Modifier.fillMaxWidth().tap(shape = RectangleShape, onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(r.author ?: r.critic.label, Modifier.weight(1f), style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Stars(r.rating, 13.dp)
        }
        Text(listOfNotNull(date, r.critic.label).joinToString(" · "), style = Type.small, color = t.soft)
        r.title?.let { Text(it, Modifier.padding(top = 5.dp), style = Type.row) }
        Text(r.text, Modifier.padding(top = 4.dp), style = Type.body)
    }
}
