package org.beyondmaps.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Format
import org.beyondmaps.data.Chip
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Settings
import org.beyondmaps.live.Account
import org.beyondmaps.live.Ending
import org.beyondmaps.live.Pulse
import org.beyondmaps.live.Share
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.time.Instant

/** A line to write in. [hidden]: a password. */
@Composable
fun Field(value: String, hint: String, modifier: Modifier = Modifier, hidden: Boolean = false, address: Boolean = false, done: (() -> Unit)? = null, onChange: (String) -> Unit) {
    val t = tints
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Corners.button).background(t.fill).semantics { contentDescription = hint },
        textStyle = Type.row.copy(color = t.text), singleLine = true, cursorBrush = SolidColor(t.tint),
        keyboardOptions = KeyboardOptions(
            if (hidden || address) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, !hidden && !address,
            if (hidden) KeyboardType.Password else if (address) KeyboardType.Uri else KeyboardType.Text, if (done == null && address) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { done?.invoke(); defaultKeyboardAction(ImeAction.Done) }),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, style = Type.row.copy(fontWeight = Type.body.fontWeight), color = t.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
        },
    )
}

/** The one thing to do in a block: on the accent, as wide as it. */
@Composable
internal fun Wide(text: String, busy: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val t = tints
    Box(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(Corners.button).background(if (enabled) t.action else t.fill).tap(shape = Corners.button, enabled = enabled && !busy, onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        Alignment.Center,
    ) { Text(if (busy) stringResource(R.string.one_moment) else text, style = Type.strong, color = if (enabled) t.onAction else t.soft, maxLines = 1) }
}

@Composable
fun ShareHead(model: AppModel) {
    val account by model.graph.accounts.state.collectAsStateWithLifecycle()
    TitleHead(stringResource(R.string.sharing_on), account?.let { stringResource(R.string.through, it.host) }, onClose = { model.back() })
}

@Composable
fun ShareBody(model: AppModel, p: SharePanel, s: Settings, padding: PaddingValues) {
    val account by model.graph.accounts.state.collectAsStateWithLifecycle()
    val shares by model.graph.shares.items.collectAsStateWithLifecycle()
    val pulses by model.graph.shares.pulses.collectAsStateWithLifecycle()
    val outdated by model.graph.vault.outdated.collectAsStateWithLifecycle()
    val a = account
    val running = shares.filter { it.running && !it.own }.sortedByDescending { it.since }
    LifecycleStartEffect(Unit) {
        model.graph.shares.looked = true
        onStopOrDispose { model.graph.shares.looked = false }
    }
    LazyColumn(contentPadding = padding) {
        if (a != null && outdated) item("outdated") { Notice(stringResource(R.string.password_changed, a.host), Modifier.padding(bottom = 8.dp), Icons.Key, stringResource(R.string.link_again)) { model.graph.accounts.leave() } }
        items(running, key = { it.id }) { RunningShare(model, it, pulses[it.id]) }
        if (a == null) {
            item("link") { LinkPhone(model, p) }
            return@LazyColumn
        }
        item("new") { NewShare(model, p, running.isNotEmpty()) }
        item("told") { Told(model, s, a) }
        val over = shares.filter { it.ended != null && !it.own }.sortedByDescending { it.ended }
        if (over.isNotEmpty()) {
            item("over") { Heading(stringResource(R.string.shares_over), Modifier.padding(top = 18.dp)) }
            items(over, key = { it.id }) { OverShare(model, it) }
        }
        item("account") {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.linked_to, a.host), Modifier.weight(1f), style = Type.small, color = tints.soft)
                Text(stringResource(R.string.unlink), Modifier.tap(shape = Corners.pill) { model.unlink() }.padding(horizontal = 12.dp, vertical = 15.dp), style = Type.label, color = tints.tint)
            }
        }
    }
}

/** The phone has nobody to share through yet. */
@Composable
private fun LinkPhone(model: AppModel, p: SharePanel) {
    val t = tints
    var site by rememberSaveable { mutableStateOf(model.graph.accounts.site.substringAfter("://")) }
    var password by remember { mutableStateOf("") }
    val go = { model.linkSite(p, site, password) }
    Column(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.share_about), style = Type.body)
        Text(stringResource(R.string.site_about), style = Type.small, color = t.soft)
        Field(site, stringResource(R.string.site_address), Modifier.padding(top = 4.dp), address = true) { site = it }
        Field(password, stringResource(R.string.site_password), hidden = true, done = go) { password = it }
        p.failure?.let {
            val said = when (it) {
                Failure.KeyRefused -> R.string.wrong_password
                Failure.RateLimited -> R.string.too_many_tries
                Failure.NotFound, Failure.BadAnswer, Failure.BadRequest -> R.string.site_unknown
                else -> Words.failureText(it)
            }
            Text(stringResource(said), style = Type.small, color = t.closed)
        }
        Wide(stringResource(R.string.link_phone), p.busy, site.isNotBlank() && password.isNotEmpty(), go)
        Text(stringResource(R.string.password_stays), style = Type.small, color = t.soft)
        WordButton(stringResource(R.string.paste_invitation), icon = Icons.Link) { model.pasteInvitation(p) }
    }
}

/** How long, for whom, and go: the link is handed over by whatever app the person likes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewShare(model: AppModel, p: SharePanel, another: Boolean) {
    val context = LocalContext.current
    val goals = remember(p) { model.goals() }
    var span by remember(p) { mutableStateOf<Span>(goals.firstOrNull()?.let { Span.Until(it) } ?: Span.For(60)) }
    var label by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(top = if (another) 10.dp else 0.dp)) {
        Heading(stringResource(if (another) R.string.share_again else R.string.share_how_long))
        FlowRow(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp)) {
            for (g in goals) Choice(stringResource(R.string.until_place, g.name), (span as? Span.Until)?.goal == g) { span = Span.Until(g) }
            for ((minutes, text) in listOf(15 to "15\u00A0min", 60 to "1\u00A0h", 480 to "8\u00A0h")) Choice(text, span == Span.For(minutes)) { span = Span.For(minutes) }
            Choice(stringResource(R.string.until_stopped), span == Span.Open) { span = Span.Open }
        }
        Column(Modifier.padding(horizontal = 14.dp).padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
            Field(label, stringResource(R.string.share_whom)) { label = it.take(40) }
            p.failure?.let { Text(stringResource(if (it == Failure.KeyRefused) R.string.link_refused else if (it == Failure.RateLimited) R.string.too_many_shares else Words.failureText(it)), Modifier.padding(horizontal = 4.dp), style = Type.small, color = tints.closed) }
            Wide(stringResource(R.string.share_live), p.busy) {
                model.share(p, span, label) { s ->
                    label = ""
                    context.open(model.invite(s))
                }
            }
        }
    }
}

/** One that runs: for whom, who looks, how much is left, and the way to end it. */
@Composable
private fun RunningShare(model: AppModel, s: Share, pulse: Pulse?) {
    val t = tints
    val context = LocalContext.current
    val now = rememberNow().toEpochMilli()
    val viewers = pulse?.viewers ?: 0
    val copied = stringResource(R.string.copied)
    Column(Modifier.padding(horizontal = 14.dp, vertical = 5.dp).fillMaxWidth().clip(Corners.group).background(t.fill).padding(top = 14.dp, bottom = 10.dp)) {
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
            IconDisc(Icons.Live, ground = tints.go, ink = tints.onGo)
            Column(Modifier.weight(1f)) {
                Text(s.label ?: stringResource(R.string.link_of, model.graph.format.time(Instant.ofEpochMilli(s.since))), style = Type.row, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sent = pulse?.sentAt?.let { age(it) }
                Under(
                    when {
                        pulse?.trouble != null -> stringResource(R.string.not_sent, stringResource(Words.failureText(pulse.trouble)).replaceFirstChar { it.lowercase() })
                        sent == null -> stringResource(R.string.sending)
                        else -> (if (viewers == 0) stringResource(R.string.nobody_watching) else pluralStringResource(R.plurals.watching, viewers, viewers)) + " · " + sent
                    },
                    if (pulse?.trouble != null) t.late else t.soft, lines = 2,
                )
            }
        }
        // What is left of it, to scale.
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            if (s.goal == null && s.until != null) {
                val gone = ((now - s.since).toDouble() / (s.until - s.since)).coerceIn(0.0, 1.0)
                Box(Modifier.fillMaxWidth().heightIn(min = 6.dp, max = 6.dp).clip(Corners.pill).background(t.line)) { Box(Modifier.fillMaxWidth((1 - gone).toFloat().coerceAtLeast(0.01f)).heightIn(min = 6.dp, max = 6.dp).clip(Corners.pill).background(t.mark)) }
            }
            Text(
                when {
                    s.goal != null -> stringResource(R.string.until_place, s.goal.name) + (model.graph.location.distanceTo(s.goal.at)?.let { " · ${model.graph.format.distance(it)}" } ?: "")
                    s.until != null -> stringResource(R.string.time_left, Format.duration((s.until - now).coerceAtLeast(0) / 1000.0), model.graph.format.time(Instant.ofEpochMilli(s.until)))
                    else -> stringResource(R.string.until_stopped)
                },
                Modifier.padding(top = 6.dp), style = Type.figures,
            )
        }
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp), Arrangement.spacedBy(8.dp)) {
            for ((text, run) in listOf<Pair<String, () -> Unit>>(
                stringResource(R.string.send_link) to { context.open(model.invite(s)) },
                stringResource(R.string.copy) to { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("BeyondMaps", s.link.orEmpty())); model.message = copied },
                stringResource(R.string.stop) to { model.stopShare(s) },
            )) Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(Corners.button).background(t.card).tap(shape = Corners.button, onClick = run).padding(horizontal = 6.dp), Alignment.Center) { Text(text, style = Type.label, color = t.tint, maxLines = 1) }
        }
    }
}

/** What those who look can learn, and where else the position is in sight. */
@Composable
private fun Told(model: AppModel, s: Settings, a: Account) {
    var name by remember { mutableStateOf(s.shareName) }
    Column(Modifier.padding(top = 18.dp)) {
        Heading(stringResource(R.string.share_told))
        Field(name, stringResource(R.string.share_name), Modifier.padding(horizontal = 14.dp)) { n ->
            name = n.take(40)
            model.graph.settings.change { it.copy(shareName = name.trim()) }
        }
        if (a.own) Toggle(stringResource(R.string.share_picture), stringResource(R.string.share_picture_about), s.sharePicture, Modifier.padding(top = 4.dp)) { on -> model.graph.settings.change { it.copy(sharePicture = on) } }
        Toggle(stringResource(R.string.address), stringResource(R.string.share_address_about), s.shareAddress) { on -> model.graph.settings.change { it.copy(shareAddress = on) } }
        Toggle(stringResource(R.string.battery), null, s.shareBattery) { on -> model.graph.settings.change { it.copy(shareBattery = on) } }
        if (a.own && !model.graph.vault.outdated.collectAsStateWithLifecycle().value) Toggle(stringResource(R.string.on_web), stringResource(R.string.on_web_about, a.host), s.onWeb) { on -> model.showOnWeb(on) }
    }
}

@Composable
private fun OverShare(model: AppModel, s: Share) {
    val over = stringResource(when (s.why) { Ending.Arrived -> R.string.over_arrived; Ending.Expired -> R.string.over_expired; Ending.Refused -> R.string.over_refused; else -> R.string.over_stopped }, model.graph.format.time(Instant.ofEpochMilli(s.ended ?: 0)))
    ListRow(
        s.label ?: stringResource(R.string.link_of, model.graph.format.time(Instant.ofEpochMilli(s.since))), under = { Under(over) }, lead = { IconDisc(Icons.Live, ground = tints.fill, ink = tints.soft) },
        trailing = { DiscButton(Icons.Close, stringResource(R.string.remove), ink = tints.soft, size = 28.dp) { model.graph.shares.forget(s.id) } },
    )
}

/** Said at the top of the home card while a position is handed over: it is not to be forgotten. */
@Composable
fun SharingRow(model: AppModel, modifier: Modifier = Modifier) {
    val shares by model.graph.shares.items.collectAsStateWithLifecycle()
    val pulses by model.graph.shares.pulses.collectAsStateWithLifecycle()
    val running = shares.filter { it.running && !it.own }
    if (running.isEmpty()) return
    val t = tints
    val viewers = running.sumOf { pulses[it.id]?.viewers ?: 0 }
    val now = rememberNow().toEpochMilli()
    val first = running.minByOrNull { it.until ?: Long.MAX_VALUE }!!
    Row(
        modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(Corners.group).background(t.fill).tap(shape = Corners.group) { model.openShares() }.heightIn(min = 60.dp).padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        IconDisc(Icons.Live, size = 38.dp, ground = tints.go, ink = tints.onGo)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.sharing_on), style = Type.row)
            Under(listOfNotNull(
                if (viewers == 0) stringResource(R.string.nobody_watching) else pluralStringResource(R.plurals.watching, viewers, viewers),
                first.goal?.let { stringResource(R.string.until_place, it.name) } ?: first.until?.let { stringResource(R.string.left, Format.duration((it - now).coerceAtLeast(0) / 1000.0)) },
            ).joinToString(" · "))
        }
        Icon(Icons.Forward, null, Modifier.size(16.dp), t.soft)
    }
}

/** On the card of one's own position: to hand it over, or to keep it in sight. */
@Composable
fun LiveRows(model: AppModel, s: Settings) {
    val shares by model.graph.shares.items.collectAsStateWithLifecycle()
    val running = shares.count { it.running && !it.own }
    Column(Modifier.padding(top = 10.dp)) {
        ListRow(
            stringResource(R.string.share_live), under = { Under(if (running == 0) stringResource(R.string.share_live_about) else pluralStringResource(R.plurals.shares_running, running, running)) },
            lead = { if (running > 0) IconDisc(Icons.Live, ground = tints.go, ink = tints.onGo) else IconDisc(Icons.Live) }, onClick = { model.openShares() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) },
        )
        Toggle(stringResource(R.string.in_status_bar), stringResource(R.string.in_status_bar_about), s.live) { on -> model.setLive(on) }
    }
}

/** Among the person's own things: the live position, the status bar and the widget. */
@Composable
fun LiveSettings(model: AppModel, s: Settings) {
    val account by model.graph.accounts.state.collectAsStateWithLifecycle()
    Column {
        Heading(stringResource(R.string.live_position), Modifier.padding(top = 14.dp))
        ListRow(
            stringResource(R.string.sharing_on), under = { Under(account?.let { stringResource(R.string.linked_to, it.host) } ?: stringResource(R.string.not_linked)) },
            lead = { IconDisc(Icons.Live) }, onClick = { model.openShares() }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), tints.soft) },
        )
        Toggle(stringResource(R.string.in_status_bar), stringResource(R.string.in_status_bar_about), s.live) { on -> model.setLive(on) }
        if (s.live) Pick(
            stringResource(R.string.chip), listOf(Chip.Auto to stringResource(R.string.chip_auto), Chip.Speed to stringResource(R.string.speed), Chip.Altitude to stringResource(R.string.metric_height), Chip.Accuracy to stringResource(R.string.accuracy)), s.chip,
            about = stringResource(R.string.chip_about),
        ) { v -> model.graph.settings.change { it.copy(chip = v) } }
        val no = stringResource(R.string.widget_no)
        ListRow(stringResource(R.string.widget_row), under = { Under(stringResource(R.string.widget_about), lines = 2) }, lead = { IconDisc(Icons.Pin) }, onClick = { if (!model.addWidget()) model.message = no }, trailing = { Icon(Icons.Plus, null, Modifier.size(18.dp), tints.soft) })
    }
}
