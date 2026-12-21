package org.beyondmaps.wear

import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapView
import kotlinx.coroutines.delay
import org.beyondmaps.link.Spot
import org.beyondmaps.link.Stage
import org.beyondmaps.link.WatchGuidance
import kotlin.math.sqrt

/**
 * The map, edge to edge on a round screen. On a trip, the next turn on black at the top, as on the phone's banner, and
 * at the foot the time left and the arrival, which a touch turns into End; dimmed, only the turn, in white on black.
 */
@Composable
fun WatchScreen(phone: Phone, ambient: MainActivity.Dimmed?, onMap: (WatchMap) -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val route by phone.route.collectAsStateWithLifecycle()
    val shown by phone.guidance.collectAsStateWithLifecycle()
    val mapped by phone.mapped.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    val current = shown
    val g = current?.g
    val guiding = g != null && route?.trip == g.trip && now - g.made < Phone.STALE_MS
    val lit = ambient == null

    var map by remember { mutableStateOf<WatchMap?>(null) }
    var allowed by remember { mutableStateOf(located(context)) }
    var refused by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = located(context)
        if (!allowed) refused++
    }
    // Allowed in the settings meanwhile.
    LifecycleResumeEffect(Unit) {
        allowed = located(context)
        onPauseOrDispose { }
    }

    var top by remember { mutableIntStateOf(0) }
    var bottom by remember { mutableIntStateOf(0) }

    val shades = Look.shades
    LaunchedEffect(map, shades) { map?.wear(shades) }
    LaunchedEffect(map, route) { map?.show(route) }
    LaunchedEffect(map, guiding) {
        map?.guiding = guiding
        if (!guiding) {
            top = 0
            bottom = 0
        }
    }
    // On a trip, where the phone puts one on the way; it writes at most every two seconds.
    LaunchedEffect(map, g?.at, guiding) {
        val at = g?.at
        if (guiding && at != null) map?.position(at, g.bearing, 1_800)
    }
    LaunchedEffect(map, top, bottom) { map?.cover(top, bottom) }
    // Without one, where the watch is: only while it is lit and on screen.
    LaunchedEffect(map, allowed, guiding, lit) {
        val m = map ?: return@LaunchedEffect
        if (!allowed || guiding || !lit) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            locations(context).collect { m.position(Spot(it.latitude, it.longitude), null, 600) }
        }
    }

    // Mapbox's credits, over the map until closed: dimmed, the map is all there is again.
    var credits by remember { mutableStateOf<List<WatchMap.Credit>?>(null) }
    LaunchedEffect(map) { map?.onCredits = { credits = it } }
    LaunchedEffect(lit) { if (!lit) credits = null }

    val focus = remember { FocusRequester() }
    // The crown is the map's, but while the credits are open.
    LaunchedEffect(lit, credits == null) { if (lit && credits == null) runCatching { focus.requestFocus() } }

    MaterialTheme {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                // The crown: closer clockwise.
                .onRotaryScrollEvent {
                    map?.zoomBy(it.verticalScrollPixels / 240.0)
                    true
                }
                .focusRequester(focus)
                .focusable(),
        ) {
            // Without a token Mapbox's SDK makes no map, and stops the app that asks for one.
            if (mapped) AndroidView(
                factory = { ctx -> MapView(ctx, MapInitOptions(ctx, styleUri = null)).also { v -> WatchMap(v).also { m -> map = m; onMap(m) } } },
                // Dimmed, the map stops drawing: its surface goes with it.
                update = { it.visibility = if (lit) View.VISIBLE else View.INVISIBLE },
                modifier = Modifier.fillMaxSize(),
            )
            if (!lit) {
                if (guiding && current != null) Dimmed(current, ambient)
                Clock(Color.Transparent)
            } else if (guiding && current != null) {
                Trip(current, onTop = { top = it }, onBottom = { bottom = it }, onEnd = onEnd)
            } else {
                Clock(Look.Ground)
                if (!mapped) {
                    NoMap(Modifier.align(Alignment.Center))
                } else if (!allowed) {
                    Allow(
                        onAllow = { if (refused >= 2) settingsOf(context) else ask.launch(asked) },
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
            if (lit && map?.following == false) {
                Locate(
                    onClick = { map?.follow() },
                    modifier = Modifier.align(Alignment.CenterEnd).offset(y = if (guiding) 22.dp else 34.dp).padding(end = 8.dp),
                )
            }
            credits?.let { Credits(it, onClose = { credits = null }) }
        }
    }
}

/**
 * Where the map comes from, as Mapbox asks it to be told, on the watch's terms: a round list on Ground, each source a
 * pill that opens its page on the phone, the place to report a mistake in the accent, and a way back to the map.
 */
@Composable
internal fun Credits(list: List<WatchMap.Credit>, onClose: () -> Unit) {
    val context = LocalContext.current
    val remote = remember { RemoteActivityHelper(context) }
    var said by remember { mutableStateOf<String?>(null) }
    val opened = stringResource(R.string.opened_on_phone)
    val unreachable = stringResource(R.string.phone_unreachable)
    val state = rememberScalingLazyListState(initialCenterItemIndex = 1)
    ScalingLazyColumn(
        Modifier.fillMaxSize().background(Look.Ground),
        state = state,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item { BasicText(stringResource(R.string.credits), style = Look.small.copy(textAlign = TextAlign.Center)) }
        items(list.size) { i ->
            val c = list[i]
            Pill(if (c.improve) stringResource(R.string.improve_map) else c.title, if (c.improve) Look.Action else Look.Fill, if (c.improve) Look.OnAction else Look.White) {
                // A watch has no browser: the page opens on the phone, which says so.
                val opening = remote.startRemoteActivity(Intent(Intent.ACTION_VIEW, c.url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
                opening.addListener({ said = if (runCatching { opening.get() }.isSuccess) opened else unreachable }, ContextCompat.getMainExecutor(context))
            }
        }
        said?.let { item { BasicText(it, style = Look.small.copy(textAlign = TextAlign.Center)) } }
        item { Pill(stringResource(R.string.close), Look.Fill, Look.White, onClose) }
    }
}

@Composable
private fun Pill(label: String, ground: Color, ink: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth(0.84f)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(ground)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        // One line, a little smaller when it must: a sign stays with its name.
        BasicText(
            label.replace("© ", "©\u00A0"),
            style = Look.road.copy(color = ink, textAlign = TextAlign.Center),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = Look.road.fontSize),
        )
    }
}

/** The clock the hour at the top is read from: the watch's own, unless one is given. The pictures of the screens give one that has stopped. */
internal val LocalClock = staticCompositionLocalOf<TimeSource?> { null }

/** The hour, along the top of the screen. */
@Composable
internal fun Clock(ground: Color) = TimeText(backgroundColor = ground, timeSource = LocalClock.current ?: TimeTextDefaults.rememberTimeSource(TimeTextDefaults.timeFormat()))

/** The trip over the map: the next turn at the top, the time left at the foot. */
@Composable
internal fun BoxScope.Trip(current: Phone.Shown, onTop: (Int) -> Unit, onBottom: (Int) -> Unit, onEnd: () -> Unit, sure: Boolean = false) {
    Banner(current, Modifier.align(Alignment.TopCenter).onSizeChanged { onTop(it.height) })
    Foot(current.g, onEnd, Modifier.align(Alignment.BottomCenter).onSizeChanged { onBottom(it.height) }, sure)
    Clock(Color.Transparent)
}

/** How wide a round screen is [y] from its top: what is written there stays within. */
@Composable
private fun chord(y: Dp): Dp {
    val config = LocalConfiguration.current
    val width = config.screenWidthDp.toFloat()
    if (!config.isScreenRound) return width.dp
    val r = width / 2
    val d = r - y.value
    return (2 * sqrt(maxOf(0f, r * r - d * d))).dp
}

/**
 * The next turn: its arrow in the signal of the theme, the distance to it in Huge, then the road, centered, each line as wide as the circle is
 * where it stands. The figure shrinks rather than meet the edge, and so does a long road before it is cut. The maneuver
 * after, when it follows closely, comes last.
 */
@Composable
private fun Banner(shown: Phone.Shown, modifier: Modifier) {
    val g = shown.g
    Column(
        modifier
            .fillMaxWidth()
            .background(Look.Ground)
            .clearAndSetSemantics { contentDescription = g.instruction }
            .padding(start = 6.dp, end = 6.dp, top = 20.dp, bottom = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val figure = g.figure
        if (figure != null) {
            Row(Modifier.widthIn(max = chord(30.dp) - 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Sign(shown.sign, g.colored, 32.dp, Look.Go)
                Spacer(Modifier.width(6.dp))
                val text = buildAnnotatedString {
                    append(figure)
                    g.unit?.let { withStyle(SpanStyle(fontSize = 0.5.em, fontFamily = Look.unit.fontFamily)) { append(" $it") } }
                }
                BasicText(text, style = Look.figure, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = Look.figure.fontSize))
            }
        } else {
            // A state in words: its drawing starts the first line, and the words go on to a second when they must.
            val text = buildAnnotatedString {
                if (shown.sign != null) {
                    appendInlineContent(SIGN, "·")
                    append(" ")
                }
                append(g.title.orEmpty())
            }
            val sign = InlineTextContent(Placeholder(1.2.em, 1.2.em, PlaceholderVerticalAlign.TextCenter)) {
                Sign(shown.sign, g.colored, Look.Go, Modifier.fillMaxSize())
            }
            BasicText(
                text,
                Modifier.widthIn(max = chord(34.dp) - 8.dp),
                style = Look.title.copy(textAlign = TextAlign.Center, lineBreak = LineBreak.Heading),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                inlineContent = mapOf(SIGN to sign),
                autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = Look.title.fontSize),
            )
        }
        if (g.text.isNotBlank()) {
            // A ride gives its stop and where it goes: two lines. A road takes one, for the map to have room.
            BasicText(
                g.text,
                Modifier.widthIn(max = chord(64.dp) - 14.dp),
                style = Look.road.copy(textAlign = TextAlign.Center, lineBreak = LineBreak.Heading),
                maxLines = if (g.colored) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.5.sp, maxFontSize = Look.road.fontSize),
            )
        }
        val after = g.then
        if (after != null) Then(shown.then, after, Modifier.widthIn(max = chord(84.dp) - 14.dp).padding(top = 2.dp))
    }
}

/** The maneuver after: « Then », its arrow in white, its road. */
@Composable
private fun Then(sign: Bitmap?, road: String, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.then), style = Look.small, maxLines = 1)
        Spacer(Modifier.width(5.dp))
        Sign(sign, false, 15.dp, Look.White)
        if (road.isNotBlank()) {
            Spacer(Modifier.width(4.dp))
            Text(road, style = Look.small.copy(color = Look.White), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The time left and the arrival; touched, End on the signal, which a second touch confirms. Arrived, End at once. */
@Composable
private fun Foot(g: WatchGuidance, onEnd: () -> Unit, modifier: Modifier, asked: Boolean = false) {
    var sure by remember { mutableStateOf(asked) }
    LaunchedEffect(sure) {
        if (sure) {
            delay(4_000)
            sure = false
        }
    }
    val arrived = g.stage == Stage.Arrived
    val end = stringResource(R.string.end_trip)
    Box(
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(if (sure) Look.Go else Look.Ground)
            .clickable(onClickLabel = end) { if (sure || arrived) onEnd() else sure = true },
        contentAlignment = Alignment.TopCenter,
    ) {
        val text = when {
            sure -> stringResource(R.string.end_trip_sure)
            arrived -> end
            else -> "${g.left} · ${g.arrival}"
        }
        Text(text, style = if (sure) Look.label else Look.foot, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Back to one's position, once the map was moved by hand. */
@Composable
internal fun Locate(onClick: () -> Unit, modifier: Modifier) {
    val label = stringResource(R.string.locate)
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(38.dp).background(Look.Action, CircleShape), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.ic_locate), contentDescription = label, modifier = Modifier.size(20.dp), colorFilter = ColorFilter.tint(Look.OnAction))
        }
    }
}

/** Without the location the map has no one on it: a word, and the button that asks. */
/** Why the screen is empty, on a watch whose build was given no token and that the phone has not sent one yet. */
@Composable
internal fun NoMap(modifier: Modifier) {
    Text(stringResource(R.string.no_token), modifier.padding(horizontal = 30.dp), style = Look.small.copy(color = Look.White), textAlign = TextAlign.Center)
}

@Composable
internal fun Allow(onAllow: () -> Unit, modifier: Modifier) {
    Column(
        modifier
            .padding(horizontal = 26.dp)
            .background(Look.Ground, RoundedCornerShape(24.dp))
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.allow_location), style = Look.small.copy(color = Look.White), textAlign = TextAlign.Center)
        Box(
            Modifier
                .padding(top = 4.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onAllow),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.background(Look.Action, RoundedCornerShape(50)).padding(horizontal = 18.dp, vertical = 9.dp)) {
                Text(stringResource(R.string.allow), style = Look.label.copy(color = Look.OnAction))
            }
        }
    }
}

/**
 * Dimmed: the turn alone, in white on black, the map off. Where the screen could keep a trace, it moves a little each
 * minute, and a line's badge, a block of color, is left out.
 */
@Composable
internal fun Dimmed(shown: Phone.Shown, ambient: MainActivity.Dimmed?) {
    val g = shown.g
    val (x, y) = if (ambient?.burnIn == true) listOf(0 to 0, 3 to 2, 0 to 4, -3 to 2)[ambient.shift] else 0 to 0
    val plain = ambient?.burnIn != true && ambient?.lowBit != true
    Column(
        Modifier
            .fillMaxSize()
            .offset(x.dp, y.dp)
            .padding(horizontal = 24.dp)
            .clearAndSetSemantics { contentDescription = g.instruction },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!g.colored || plain) Sign(shown.sign, g.colored, 38.dp, Look.White)
        val figure = g.figure
        if (figure != null) {
            Row {
                Text(figure, style = Look.figure, maxLines = 1, modifier = Modifier.alignByBaseline())
                g.unit?.let { Text(it, style = Look.unit, maxLines = 1, modifier = Modifier.alignByBaseline().padding(start = 3.dp)) }
            }
        } else {
            Text(g.title.orEmpty(), style = Look.title, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
        if (g.text.isNotBlank()) Text(g.text, style = Look.road.copy(color = Look.Soft, lineBreak = LineBreak.Heading), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        if (g.stage != Stage.Arrived) Text("${g.left} · ${g.arrival}", style = Look.foot.copy(color = Look.Soft), maxLines = 1)
    }
}

/** A drawing of the phone's: white, tinted here, unless it keeps its colors (a line's badge). */
@Composable
private fun Sign(bitmap: Bitmap?, colored: Boolean, size: Dp, ink: Color) {
    if (bitmap == null) return
    val ratio = (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)).coerceIn(0.4f, 4f)
    Sign(bitmap, colored, ink, Modifier.height(size).aspectRatio(ratio))
}

@Composable
private fun Sign(bitmap: Bitmap?, colored: Boolean, ink: Color, modifier: Modifier) {
    if (bitmap == null) return
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Image(image, contentDescription = null, modifier = modifier, colorFilter = if (colored) null else ColorFilter.tint(ink, BlendMode.SrcIn))
}

private const val SIGN = "sign"
