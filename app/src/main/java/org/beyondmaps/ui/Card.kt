package org.beyondmaps.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.beyondmaps.ui.theme.tints
import kotlin.math.abs
import kotlin.math.roundToInt

/** How much of the card shows: its head, half the screen, or all of it. */
enum class Detent { Peek, Half, Full }

@Stable
class CardState(initial: Detent) {
    /** Height shown, in pixels. */
    var height by mutableFloatStateOf(0f)
        private set

    /** Where the card is, or is going. */
    var target by mutableStateOf(initial)
        private set
    internal var head by mutableFloatStateOf(0f)
    internal var full by mutableFloatStateOf(0f)
    internal var wide by mutableStateOf(false)
    internal var scope: CoroutineScope? = null
    private var moving: Job? = null

    /** Height at a detent. Beside the map the card is whole or folded. */
    fun at(detent: Detent): Float = when {
        detent == Detent.Peek -> head.coerceAtMost(full)
        detent == Detent.Full || wide -> full
        else -> (full * 0.53f).coerceAtLeast(head)
    }

    fun settle(detent: Detent, velocity: Float = 0f) {
        target = detent
        val scope = scope ?: return
        moving?.cancel()
        moving = scope.launch { animate(height, at(detent), velocity, spring(dampingRatio = 0.88f, stiffness = 420f)) { v, _ -> height = v } }
    }

    /** The sizes changed: stays at its detent. */
    internal fun measured() {
        if (full <= 0f || moving?.isActive == true && height > 0f) return settle(target)
        if (height == 0f) height = at(target) else if (abs(height - at(target)) > 1) settle(target)
    }

    internal fun drag(delta: Float): Float {
        moving?.cancel()
        val before = height
        height = (height - delta).coerceIn(at(Detent.Peek), full)
        return before - height
    }

    internal fun release(velocity: Float) {
        // Upwards is negative.
        val stops = Detent.entries.filter { !wide || it != Detent.Half }
        val next = when {
            velocity < -900 -> stops.firstOrNull { at(it) > height + 1 } ?: Detent.Full
            velocity > 900 -> stops.lastOrNull { at(it) < height - 1 } ?: Detent.Peek
            else -> stops.minBy { abs(at(it) - height) }
        }
        settle(next, -velocity)
    }

    internal val scroll = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            // Pulling up opens the card before its content scrolls.
            if (!wide && available.y < 0 && source == NestedScrollSource.UserInput && height < full) Offset(0f, drag(available.y)) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (!wide && available.y > 0 && source == NestedScrollSource.UserInput) Offset(0f, drag(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (wide || height >= full - 1 || height <= at(Detent.Peek) + 1) return Velocity.Zero
            release(available.y)
            return available
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (!wide && height < full - 1) release(available.y)
            return available
        }
    }
}

/** A rounded box as tall as the part of the card that shows. */
private class Shown(private val height: Float, private val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { radius.toPx() }.coerceAtMost(height / 2)
        return Outline.Rounded(RoundRect(0f, 0f, size.width, height.coerceIn(0f, size.height), CornerRadius(r)))
    }
}

/**
 * The card over the map. In a narrow window it floats at the bottom and is pulled up and down; in a wide one it stands
 * at the left of the map. [bottom] is what the system's bars take under it.
 */
@Composable
fun BoxScope.FloatingCard(state: CardState, wide: Boolean, available: Dp, top: Dp, bottom: Dp, handleLabel: String, content: @Composable (Modifier) -> Unit) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val margin = 8.dp
    val fullHeight = available - top - margin - if (wide) bottom.coerceAtLeast(margin) else margin
    state.scope = scope
    state.wide = wide
    state.full = with(density) { fullHeight.toPx() }
    LaunchedEffect(state.full, state.head, wide) { state.measured() }
    val t = tints
    val drag = rememberDraggableState { state.drag(it) }
    Box(
        Modifier
            .align(if (wide) Alignment.TopStart else Alignment.BottomCenter)
            .then(if (wide) Modifier.padding(start = 10.dp, top = top + margin).width(392.dp) else Modifier.padding(horizontal = margin).fillMaxWidth())
            .height(fullHeight)
            .then(if (wide) Modifier else Modifier.offset { IntOffset(0, (state.full - state.height - margin.toPx()).roundToInt()) })
            .graphicsLayer {
                shape = Shown(state.height, 32.dp)
                clip = true
                shadowElevation = 14.dp.toPx()
                ambientShadowColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.5f)
                spotShadowColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.5f)
            }
            .background(t.card)
            .nestedScroll(state.scroll)
            .draggable(drag, Orientation.Vertical, onDragStopped = { state.release(it) }),
    ) {
        // Behind the head, so that it is touched on 48 dp wherever the head has nothing to touch itself.
        Box(
            Modifier.fillMaxWidth().height(48.dp).clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = handleLabel, role = Role.Button) {
                state.settle(if (state.target == Detent.Peek) Detent.Half else if (state.target == Detent.Half && !state.wide) Detent.Full else Detent.Peek)
            }.semantics { contentDescription = handleLabel; stateDescription = state.target.name },
        )
        Column {
            Box(Modifier.fillMaxWidth().height(18.dp), Alignment.Center) { Box(Modifier.padding(top = 2.dp).size(36.dp, 5.dp).background(t.line, CircleShape)) }
            // The head of each panel tells its height: it is what stays when the card is folded.
            val bar = with(density) { (18.dp + if (wide) 8.dp else bottom.coerceAtLeast(10.dp)).toPx() }
            content(Modifier.onSizeChanged { state.head = it.height + bar })
        }
    }
}

/** The head and the body of a panel. The head stays when the card is folded; the body scrolls under it. */
@Composable
fun PanelFrame(head: Modifier, top: @Composable () -> Unit, body: @Composable () -> Unit) {
    Column {
        Box(head.fillMaxWidth()) { top() }
        Box(Modifier.weight(1f)) { body() }
    }
}

