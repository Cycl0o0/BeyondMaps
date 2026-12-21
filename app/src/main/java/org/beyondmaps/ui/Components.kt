package org.beyondmaps.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.beyondmaps.R
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Service
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Ink
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import org.beyondmaps.data.Role as Owned
import kotlin.math.max

/**
 * Four stripes as a meter, in the colors the theme gives the services. Each service has its stripe: full when it stands
 * behind the answer, out of line when it says something else, dashed when it has nothing to say.
 */
@Composable
fun Stripes(agree: Set<Service>, modifier: Modifier = Modifier, differ: Set<Service> = emptySet(), width: Dp = 22.dp, height: Dp = 18.dp, described: Boolean = true) =
    Stripes({ if (it in agree || it in differ) 1f else 0f }, { if (it in differ) 1f else 0f }, agree, differ, modifier, width, height, described)

/** The stripes while the services are being asked: each one runs out as its service answers, then falls in or out of line. */
@Composable
fun LiveStripes(heard: Set<Service>, agree: Set<Service>, differ: Set<Service>, checking: Boolean, modifier: Modifier = Modifier) {
    val full = Service.entries.map { animateFloatAsState(if (it in heard || it in agree || it in differ) 1f else 0f, tween(280), label = "stripe") }
    val out = Service.entries.map { animateFloatAsState(if (it in differ) 1f else 0f, tween(220), label = "line") }
    Stripes({ full[it.ordinal].value }, { out[it.ordinal].value }, if (checking) heard else agree, differ, modifier, 22.dp, 18.dp, described = !checking)
}

@Composable
private fun Stripes(full: (Service) -> Float, out: (Service) -> Float, agree: Set<Service>, differ: Set<Service>, modifier: Modifier, width: Dp, height: Dp, described: Boolean) {
    val edge = tints.soft
    val night = tints.dark
    val stripes = tints.stripes
    val card = tints.card
    val words = when {
        !described -> null
        differ.isEmpty() -> stringResource(R.string.stripes_agree, agree.joinToString { it.label })
        else -> stringResource(R.string.stripes_differ, agree.joinToString { it.label }, differ.joinToString { it.label })
    }
    val shift = 5.dp
    val ink = tints.text.copy(alpha = if (night) 0.75f else 0.55f)
    Canvas(
        modifier.size(width + shift, height).clearAndSetSemantics { if (words != null) contentDescription = words },
    ) {
        val bar = size.height / 4
        val long = size.width - shift.toPx()
        val thin = 1.dp.toPx()
        Service.entries.forEachIndexed { i, service ->
            val top = i * bar + thin / 2
            val tall = bar - thin
            val length = full(service)
            if (length < 1f) {
                val y = top + tall / 2
                drawLine(edge, Offset(thin, y), Offset(long - thin, y), thin, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(), 2.dp.toPx())))
            }
            if (length > 0.02f) {
                val x = shift.toPx() * out(service)
                val box = Size((long - thin) * length, tall)
                // A stripe close to the card's own color needs its edge: a dark one at night, a white or a pale one by day.
                val stripe = stripes[service.ordinal]
                val faint = contrast(stripe, card) < 2f
                drawRoundRect(stripe, Offset(x + thin / 2, top), box, CornerRadius(1.2.dp.toPx()))
                drawRoundRect(if (faint) ink else edge, Offset(x + thin / 2, top), box, CornerRadius(1.2.dp.toPx()), style = Stroke((if (faint) 1.dp else 0.5.dp).toPx()))
            }
        }
    }
}

/** The button to one's own things: the picture the person chose for themselves, or a figure when they chose none. */
@Composable
fun MeDisc(picture: ImageBitmap?, modifier: Modifier = Modifier) {
    val edge = tints.line
    val ring = Modifier.drawWithContent {
        drawContent()
        drawCircle(edge, size.minDimension / 2 - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
    }
    if (picture != null) Image(picture, null, modifier.clip(CircleShape).background(tints.fill).then(ring), contentScale = ContentScale.Crop)
    else Box(modifier.clip(CircleShape).background(tints.fill).then(ring), Alignment.Center) { Icon(Icons.Person, null, Modifier.fillMaxSize(0.5f), tints.tint) }
}

/** The four stripes in a disc: the services together. */
@Composable
fun StripesDisc(modifier: Modifier = Modifier) {
    val edge = tints.line
    val stripes = tints.stripes
    Canvas(modifier.clip(CircleShape)) {
        stripes.forEachIndexed { i, stripe -> drawRect(stripe, Offset(0f, size.height * i / 4), Size(size.width, size.height / 4 + 1)) }
        drawCircle(edge, size.minDimension / 2 - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
    }
}

@Composable
fun Modifier.tap(label: String? = null, shape: androidx.compose.ui.graphics.Shape = Corners.button, role: Role = Role.Button, enabled: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier =
    this.clip(shape).combinedClickable(
        interactionSource = remember { MutableInteractionSource() }, indication = ripple(), enabled = enabled, onClickLabel = label, role = role, onLongClick = onLongClick, onClick = onClick,
    )

/** A round button for a panel's own controls: close, share, edit. */
@Composable
fun DiscButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, ground: Color = tints.fill, ink: Color = tints.text, size: Dp = 36.dp, onClick: () -> Unit) {
    // The disc is drawn smaller than what can be touched.
    Box(modifier.size(48.dp).tap(shape = CircleShape, onClick = onClick), Alignment.Center) {
        Box(Modifier.size(size).background(ground, CircleShape), Alignment.Center) { Icon(icon, label, Modifier.size(size * 0.5f), ink) }
    }
}

/** An icon on a disc, as things are shown in lists. */
@Composable
fun IconDisc(icon: ImageVector, modifier: Modifier = Modifier, size: Dp = 42.dp, ground: Color = tints.action, ink: Color = tints.onAction) {
    Box(modifier.size(size).background(ground, CircleShape), Alignment.Center) { Icon(icon, null, Modifier.size(size * 0.52f), ink) }
}

/**
 * The look of one's own places, the same wherever they appear, on the map too: the accent for home, the dark for work,
 * the signal for the others.
 */
@Composable
fun look(role: Owned): Pair<Color, Color> = when (role) {
    Owned.Home -> tints.action to tints.onAction
    Owned.Work -> tints.black to tints.onBlack
    else -> tints.go to tints.onGo
}

@Composable
fun RoleDisc(role: Owned, kind: Kind, size: Dp = 42.dp) {
    val (ground, ink) = look(role)
    val icon = when {
        role == Owned.Home -> Icons.Home
        role == Owned.Work -> Icons.Work
        role == Owned.Parked -> Icons.Parking
        kind == Kind.Place || kind.isAddress -> Icons.Star
        else -> Icons.of(kind)
    }
    IconDisc(icon, size = size, ground = ground, ink = ink)
}

/** One of the actions under a place's name. [described]: what it does, when its label only gives a figure. */
@Composable
fun RowScope.ActionButton(icon: ImageVector, label: String, primary: Boolean = false, weight: Float = 1f, described: String? = null, onClick: () -> Unit) {
    val t = tints
    Column(
        Modifier.weight(weight).heightIn(min = 62.dp).clip(Corners.button).background(if (primary) t.action else t.fill).tap(onClick = onClick)
            .then(if (described != null) Modifier.clearAndSetSemantics { contentDescription = described } else Modifier).padding(horizontal = 6.dp, vertical = 9.dp),
        Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        val ink = if (primary) t.onAction else t.tint
        Icon(icon, null, Modifier.size(22.dp), ink)
        Text(label, color = ink, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = Shrinks)
    }
}

/** A label at its own size when it fits its button; otherwise the largest size that does, down to four fifths, then cut. */
private data object Shrinks : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val full = Type.label.fontSize.value
        val least = full * 0.8f
        var size = full
        while (size > least && performLayout(constraints, text, size.sp).let { it.didOverflowWidth || it.isLineEllipsized(it.lineCount - 1) }) size = max(least, size - 0.25f)
        return size.sp
    }
}

/** A full-width or inline button with words. */
@Composable
fun WordButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, ground: Color = tints.fill, ink: Color = tints.tint, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier.defaultMinSize(minHeight = 48.dp).clip(Corners.pill).background(ground).tap(shape = Corners.pill, enabled = enabled, onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(19.dp), ink)
        Text(text, color = ink, style = Type.strong.copy(fontSize = Type.body.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A choice that can be on or off. */
@Composable
fun Choice(text: String, on: Boolean, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    val t = tints
    val ground by animateColorAsState(if (on) t.action else t.fill, label = "choice")
    val ink = if (on) t.onAction else t.text
    Row(
        // Drawn 40 dp high, touched on 48.
        modifier.minimumInteractiveComponentSize().defaultMinSize(minHeight = 40.dp).clip(Corners.pill).background(ground)
            .clickable(role = Role.Checkbox, onClick = onClick).semantics { this.contentDescription = text; this[androidx.compose.ui.semantics.SemanticsProperties.Selected] = on }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), ink)
        Text(text, Modifier.clearAndSetSemantics { }, color = ink, style = Type.label, maxLines = 1)
    }
}

/** The head of a block of the card. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 18.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row((if (onClick != null) Modifier.tap(onClick = onClick, shape = Corners.badge).heightIn(min = 48.dp) else Modifier).semantics { heading() }, verticalAlignment = Alignment.CenterVertically) {
                Text(text, Modifier.weight(1f, fill = false), style = Type.heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (onClick != null) Icon(Icons.Forward, null, Modifier.padding(start = 4.dp).size(16.dp), tints.soft)
            }
        }
        trailing()
    }
}

/** A line of a list: what it is, its name, what goes with it. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    under: (@Composable () -> Unit)? = null,
    lead: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.tap(shape = androidx.compose.ui.graphics.RectangleShape, onLongClick = onLongClick, onClick = onClick) else Modifier)
            .heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        Arrangement.spacedBy(13.dp), Alignment.CenterVertically,
    ) {
        lead?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.row, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (under != null) CompositionLocalProvider(LocalContentColor provides tints.soft) { under() }
        }
        trailing?.invoke()
    }
}

/** The quiet second line of a list row. */
@Composable
fun Under(text: String, color: Color = tints.soft, lines: Int = 1) = Text(text, color = color, style = Type.small, maxLines = lines, overflow = TextOverflow.Ellipsis)

/** A hairline between rows, starting where their text does. */
@Composable
fun Rule(start: Dp = 18.dp, end: Dp = 18.dp) = Box(Modifier.fillMaxWidth().padding(start = start, end = end).height(1.dp).background(tints.line))

/** The badge of a line, in the colors of its network; without any, in the other color of the theme, as on the map. */
@Composable
fun LineBadge(line: String?, kind: Kind?, color: Int?, textColor: Int?, modifier: Modifier = Modifier, small: Boolean = false) {
    val ground = color?.let(::Color) ?: tints.other
    // Some networks publish no text color, or one that cannot be read on the line's own.
    val given = textColor?.let(::Color)
    val ink = when {
        color == null -> tints.onOther
        else -> given?.takeIf { contrast(it, ground) >= 2.5f } ?: if (ground.luminance() > 0.45f) Ink else Paper
    }
    val edge = tints.line
    Row(
        modifier.defaultMinSize(if (small) 24.dp else 32.dp, if (small) 22.dp else 28.dp).clip(Corners.badge).background(ground)
            .drawBehind { if (contrast(ground, edge) < 1.3f) drawRoundRect(edge, cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(2.dp.toPx())) }
            .padding(horizontal = if (small) 5.dp else 7.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (kind != null && (line == null || line.length > 3)) Icon(Icons.of(kind), null, Modifier.size(if (small) 13.dp else 16.dp), ink)
        if (line != null) Text(line, color = ink, style = if (small) Type.label else Type.strong.copy(fontSize = Type.body.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance() + 0.05f
    val y = b.luminance() + 0.05f
    return if (x > y) x / y else y / x
}

/** The shape of a line of text that is on its way. */
@Composable
fun Waiting(width: Dp, height: Dp = 14.dp, modifier: Modifier = Modifier) {
    val alpha by rememberInfiniteTransition(label = "waiting").animateFloat(0.55f, 1f, infiniteRepeatable(tween(750), RepeatMode.Reverse), label = "alpha")
    Box(modifier.size(width, height).clip(Corners.badge).background(tints.fill.copy(alpha = alpha)))
}

@Composable
fun WaitingRows(count: Int, modifier: Modifier = Modifier) = Column(modifier.clearAndSetSemantics { }) {
    repeat(count) { i ->
        Row(Modifier.height(64.dp).padding(horizontal = 18.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
            Waiting(42.dp, 42.dp, Modifier.clip(CircleShape))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Waiting(if (i % 2 == 0) 170.dp else 210.dp, 15.dp)
                Waiting(if (i % 2 == 0) 120.dp else 90.dp, 12.dp)
            }
        }
    }
}

/** What went wrong or what is missing, and what to do about it. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Info, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 14.dp).clip(Corners.group).background(tints.fill).padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tints.soft)
        Text(text, Modifier.weight(1f), style = Type.small.copy(lineHeight = Type.body.lineHeight))
        if (action != null) Text(action, Modifier.tap(shape = Corners.pill, onClick = onAction).padding(horizontal = 12.dp, vertical = 14.dp), color = tints.tint, style = Type.label, textAlign = TextAlign.Center)
        else Spacer(Modifier.width(8.dp))
    }
}
