package org.beyondmaps.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.beyondmaps.R
import org.beyondmaps.history.YearStory
import org.beyondmaps.ui.theme.Ink
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.tints
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.floor
import kotlin.math.min

/**
 * The year, told: a page after the other, each for a while. A touch on the right goes on to the next one, a touch on the
 * left back to the one before; a finger kept down holds the page, alone on the screen; and the pages are also passed by
 * hand, upwards, each ground rising over the one before as the next band of four.
 */
@Composable
fun YearTale(model: AppModel, story: YearStory, onClose: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    // Who explores the screen by touch passes the pages with buttons, when they wish.
    val talk = talking()
    // With the animations of the phone off, each page is there at once, and stays until it is passed.
    val moving = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f }
    val stopped = remember { taleHeld ?: if (moving) null else DONE }
    val still = stopped != null
    val measurer = rememberTextMeasurer(0)
    val sheet = remember(measurer, configuration) { Sheet(measurer) }
    val slides = remember(story, configuration, talk) { tale(resources, model, story, configuration.locales[0], hint = !talk && moving) }
    // The grounds of the theme in their order, whatever pages the year has.
    val palette = tints.shades.palette
    val all = remember(palette) { Grounds(palette) }
    val grounds = remember(slides, all) {
        var n = 0
        slides.map { if (it.told == null) null else all[n++] }
    }
    val title = stringResource(R.string.year_title, story.year.year)
    val pager = rememberPagerState { slides.size }
    // The page that is being told, the time it is drawn at, and how much of its stay has gone by. They are written when
    // they change and no more often: a page on which nothing moves any more is not drawn again.
    var clocked by remember { mutableIntStateOf(-1) }
    val time = remember { mutableFloatStateOf(0f) }
    val told = remember { mutableFloatStateOf(0f) }
    // For each page, the time at which nothing moves on it any more: it says so each time it is drawn.
    val settle = remember(slides) { FloatArray(slides.size) { Float.POSITIVE_INFINITY } }
    // Counts the times a page is told again from its beginning.
    var again by remember { mutableIntStateOf(0) }
    var held by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val current = pager.settledPage.coerceIn(0, slides.lastIndex)
    val looked by rememberUpdatedState(LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED))
    val alone by rememberUpdatedState(!talk)

    // While a page turns by itself the pages are not in the hand: a touch then passes another one, and stops none halfway.
    var turning by remember { mutableIntStateOf(0) }
    suspend fun turn(to: Int) {
        turning++
        try {
            pager.animateScrollToPage(to, animationSpec = tween(TURN, easing = Out))
        } finally {
            turning--
        }
    }

    // The time of the page that is looked at: it begins again each time one comes to it.
    LaunchedEffect(current, still, slides, again) {
        var clock = 0f
        time.floatValue = 0f
        told.floatValue = 0f
        clocked = current
        if (still) return@LaunchedEffect
        val seconds = slides[current].seconds
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val going = !held && !busy && looked && !pager.isScrollInProgress
            if (going) clock += ((now - last) / 1e9f).coerceAtMost(0.1f)
            last = now
            val leaves = alone && current < slides.lastIndex
            // A page that stays moves no longer than it is told.
            val rest = if (leaves) settle[current] else min(settle[current], seconds)
            time.floatValue = min(clock, rest)
            // The mark of the page goes on by half a pixel at a time, not at every frame.
            if (leaves) told.floatValue = floor((clock / seconds).coerceAtMost(1f) * STEPS) / STEPS
            // And it needs no time once nothing moves on it.
            if (!leaves && clock > rest + 0.25f) break
            if (going && leaves && clock >= seconds) {
                try {
                    turn(current + 1)
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    // Another turn took its place: if that one ends here again, the page is told again.
                    snapshotFlow { pager.isScrollInProgress }.first { !it }
                    clock = 0f
                }
            }
        }
    }

    fun go(by: Int) {
        val from = if (pager.isScrollInProgress) pager.targetPage else pager.currentPage
        val to = (from + by).coerceIn(0, slides.lastIndex)
        // Before the first page there is none: it begins again.
        if (to == from) return Unit.also { if (by < 0) again++ }
        scope.launch { turn(to) }
    }

    fun send(index: Int) {
        val slide = slides[index]
        busy = true
        scope.launch {
            try {
                context.open(send(context, picture(sheet, slide, all, grounds[index], title), "Maps-Wrapped-${story.year.year}${if (slide.told == null) "" else "-${slide.name}"}.png", title))
            } finally {
                busy = false
            }
        }
    }

    val seen = pager.currentPage.coerceIn(0, slides.lastIndex)
    // The four bands begin with a bright one: the clock and the icons of the system are read on each ground.
    val bright = grounds[seen]?.bright ?: true
    DisposableEffect(bright) {
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.isAppearanceLightStatusBars = bright
        onDispose { bars?.isAppearanceLightStatusBars = !model.dark }
    }
    BackHandler(onBack = onClose)

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Ink)
            .semantics {
                contentDescription = slides[current].spoken
                liveRegion = LiveRegionMode.Polite
            }
            .pointerInput(slides) {
                detectTapGestures(
                    onPress = {
                        held = true
                        try {
                            tryAwaitRelease()
                        } finally {
                            held = false
                        }
                    },
                    // A finger kept down holds the page: it passes none when it lets go.
                    onLongPress = { },
                    onTap = { go(if (it.x < size.width / 3f) -1 else 1) },
                )
            },
    ) {
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val wide = with(density) { maxWidth.toPx() }
        val high = with(density) { maxHeight.toPx() }
        val unit = unit(wide, high, density.density)
        val top = with(density) { (insets.calculateTopPadding() + 66.dp).toPx() }
        val bottom = with(density) { (insets.calculateBottomPadding() + 76.dp).toPx() }
        val large = density.fontScale.coerceIn(1f, 1.3f)

        VerticalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, userScrollEnabled = turning == 0) { index ->
            val slide = slides[index]
            val ground = grounds[index]
            Box(Modifier.fillMaxSize().clipToBounds().background(ground?.color ?: Ink).clearAndSetSemantics { }) {
                Canvas(
                    Modifier.fillMaxSize().graphicsLayer {
                        // What is on a page moves slower than its ground: the next ground rises over it.
                        if (ground != null) translationY = -((index - pager.currentPage) - pager.currentPageOffsetFraction) * size.height * LAG
                    },
                ) {
                    val pen = Pen(this, sheet, all, ground ?: all[0], stopped ?: if (index == clocked) time.floatValue else 0f, large = large)
                    units(unit) { if (ground == null) slide.whole?.invoke(this, pen, top / unit, bottom / unit) else page(pen, slide, top / unit, bottom / unit) }
                    if (index == clocked) settle[index] = pen.until
                }
            }
        }

        // Kept down for more than a moment, the finger is alone with the page.
        val clear by animateFloatAsState(if (held) 0f else 1f, if (held) tween(180, delayMillis = 240) else tween(160), label = "clear")
        val ink = if (bright) Ink else Paper
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().graphicsLayer { alpha = clear }
                .padding(top = insets.calculateTopPadding() + 8.dp, start = insets.calculateStartPadding(direction), end = insets.calculateEndPadding(direction)),
        ) {
            // Where one is among the pages, and how long the one looked at still stays.
            Canvas(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(3.dp).clearAndSetSemantics { }) {
                val gap = 3.dp.toPx()
                val each = (size.width - gap * (slides.size - 1)) / slides.size
                val round = CornerRadius(size.height / 2)
                for (i in slides.indices) {
                    val x = i * (each + gap)
                    drawRoundRect(ink, Offset(x, 0f), Size(each, size.height), round, alpha = 0.28f)
                    val full = when {
                        i < current -> 1f
                        i > current -> 0f
                        still || talk || i == slides.lastIndex -> 1f
                        clocked != i -> 0f
                        else -> told.floatValue
                    }
                    if (full > 0f) drawRoundRect(ink, Offset(x, 0f), Size(each * full, size.height), round)
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 2.dp, end = 6.dp), Alignment.CenterEnd) {
                DiscButton(Icons.Close, stringResource(R.string.close), ground = Color.Transparent, ink = ink, size = 44.dp, onClick = onClose)
            }
        }

        val below = Modifier.graphicsLayer { alpha = clear }.padding(bottom = insets.calculateBottomPadding() + 14.dp)
        val slide = slides[seen]
        // The four bands are what the year comes to, and what is sent first; the other pages are sent more quietly.
        if (slide.name.isNotEmpty() && slide.told == null) Row(Modifier.align(Alignment.BottomCenter).then(below).padding(horizontal = 24.dp).widthIn(max = 420.dp)) {
            WordButton(stringResource(R.string.share), Modifier.fillMaxWidth(), Icons.Share, ground = tints.go, ink = tints.onGo, enabled = !busy) { send(seen) }
        } else if (slide.name.isNotEmpty()) {
            // Under the words of the page, from where they begin.
            val edge = with(density) { ((wide - min(wide - 2 * EDGE * unit, COLUMN * unit)) / 2).toDp() }
            Box(Modifier.align(Alignment.BottomStart).then(below).padding(start = (edge - 18.dp).coerceAtLeast(0.dp))) {
                WordButton(stringResource(R.string.share), icon = Icons.Share, ground = Color.Transparent, ink = ink, enabled = !busy) { send(seen) }
            }
        }
        if (talk) Row(Modifier.align(Alignment.BottomEnd).then(below).padding(end = 10.dp)) {
            if (seen > 0) DiscButton(Icons.Up, stringResource(R.string.tale_before), ground = Color.Transparent, ink = if (slide.told == null) Paper else ink, size = 48.dp) { go(-1) }
            if (seen < slides.lastIndex) DiscButton(Icons.Down, stringResource(R.string.tale_next), ground = Color.Transparent, ink = if (slide.told == null) Paper else ink, size = 48.dp) { go(1) }
        }
    }
}

/** For the lab build alone: the time every page is held at, in seconds, instead of going by. */
@Volatile
internal var taleHeld: Float? = null

/** How many pixels a unit is: 1080 of them across a phone, no more of a screen than they are there on a wider one, and 1620 of them at least from top to bottom. */
private fun unit(wide: Float, high: Float, density: Float): Float = min(min(wide / WIDE, density * 0.42f), high / LOW)

/** Draws in units on a canvas of pixels. */
private fun DrawScope.units(unit: Float, draw: DrawScope.() -> Unit) = scale(unit, Offset.Zero) { part(Size(size.width / unit, size.height / unit), draw) }

/** The screen is explored by touch, and read aloud. */
@Composable
private fun talking(): Boolean {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** A page as a picture to send, upright, 1080 by 1920: all of it there, no place named, and signed. */
private fun picture(sheet: Sheet, slide: Slide, all: Grounds, ground: Ground?, title: String): ImageBitmap = ImageBitmap(WIDE, HIGH).also { image ->
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(image), Size(WIDE.toFloat(), HIGH.toFloat())) {
        val pen = Pen(this, sheet, all, ground ?: all[0], DONE, picture = true)
        slide.whole?.let { return@draw it(pen, 24f, 30f) }
        drawRect(pen.ground.color)
        page(pen, slide, 96f, 190f)
        pen.text(title, Face.Title, 44f, pen.ground.ink, EDGE, HIGH - 76f)
        pen.text("BeyondMaps", Face.Title, 44f, pen.ground.ink, WIDE - EDGE, HIGH - 76f, at = Pen.END)
    }
}

/** Nothing of where one lives is in it: distances, counts, hours, a line and a day. */
private suspend fun send(context: Context, image: ImageBitmap, name: String, title: String): Intent = withContext(Dispatchers.IO) {
    val file = File(context.cacheDir, "share").apply { mkdirs() }.let { File(it, name) }
    file.outputStream().use { image.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val sent = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The system shows it above the list of apps.
    sent.clipData = android.content.ClipData.newRawUri(title, uri)
    Intent.createChooser(sent, title)
}

private const val WIDE = 1080
private const val HIGH = 1920

/** The least height a page can be read at, in units. */
private const val LOW = 1620f

/** How long a page takes to rise over the one before, in milliseconds; and how much of the way what is on it is spared. */
private const val TURN = 560
private const val LAG = 0.3f

/** In how many steps the mark of a page fills as it is told. */
private const val STEPS = 120f
