package org.beyondmaps.ui

import android.Manifest
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapView
import kotlinx.coroutines.delay
import org.beyondmaps.R
import org.beyondmaps.data.BaseMap
import org.beyondmaps.live.PositionService
import org.beyondmaps.location.Permission
import org.beyondmaps.map.Following
import org.beyondmaps.map.Insets
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Ink
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import kotlin.math.abs
import android.provider.Settings as SystemSettings

/** The one screen: the map, and over it the card, or the trip under way. */
@Composable
fun App(model: AppModel, small: Boolean) {
    val context = LocalContext.current
    val settings by model.settings.collectAsStateWithLifecycle()
    val guidance by model.guidance.collectAsStateWithLifecycle()
    val saved by model.graph.saved.items.collectAsStateWithLifecycle()
    val recents by model.graph.recents.items.collectAsStateWithLifecycle()
    val permission by model.graph.location.permission.collectAsStateWithLifecycle()
    val used by model.graph.quota.used.collectAsStateWithLifecycle()
    // Distances on screen follow the person.
    val fix by model.fix.collectAsStateWithLifecycle()

    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answer ->
        model.graph.location.refresh()
        if (answer.values.any { it }) model.locate()
        // After two refusals Android stops asking: the system's page for the app is the only way left.
        else context.open(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@rememberLauncherForActivityResult
        val purpose = (model.panel as? SearchPanel)?.purpose ?: Purpose.Find
        // Spoken to Topo, it is a question for Topo.
        (model.panel as? AskPanel)?.let { model.ask(it, text) } ?: model.submit(text, purpose)
    }
    val noSpeech = stringResource(R.string.no_speech)
    val speak = {
        try {
            listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (e: android.content.ActivityNotFoundException) {
            model.message = noSpeech
        }
    }
    // The history goes on with the app closed: Android asks for that on a page of its own.
    val askAlways = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.setHistory(true) }
    val record = {
        if (permission == Permission.None) askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        else if (!model.graph.location.always) askAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        else model.setHistory(true)
    }
    val allow = { askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }

    LifecycleStartEffect(Unit) {
        model.graph.location.start("screen")
        model.onScreen = true
        // Started from here it always may: after an update, or a restart without the permission for all the time.
        if (model.graph.followed && !model.graph.recorder.state.value.on) PositionService.follow(context)
        model.comeForward()
        model.graph.offline.ready(model.fix.value?.position)
        onStopOrDispose {
            model.graph.location.stop("screen")
            model.onScreen = false
        }
    }
    LifecycleResumeEffect(Unit) {
        model.graph.location.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            model.tick()
        }
    }
    LaunchedEffect(guidance != null, settings.live) {
        if (guidance != null || settings.live) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    BackHandler(model.stack.size > 1 || guidance != null || model.card.target != Detent.Half) {
        when {
            guidance != null -> model.leaveTrip()
            !model.back() -> model.card.settle(Detent.Half)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(tints.card)) {
        val wide = maxWidth >= 600.dp
        val density = LocalDensity.current
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        var banner by remember { mutableIntStateOf(0) }
        var tripCard by remember { mutableIntStateOf(0) }

        MapSurface(model)

        val card = model.card
        // The map keeps its center in what the card leaves free, at rest.
        val cardHeight = if (wide) 0f else minOf(card.at(card.target), card.at(Detent.Half))
        LaunchedEffect(wide, cardHeight, guidance != null, banner, tripCard, maxHeight, top, small) {
            with(density) {
                model.map.setInsets(
                    when {
                        small -> Insets(top = (maxHeight * 0.35f).roundToPx())
                        // The arrow sits low on the screen: what matters is ahead.
                        guidance != null -> if (wide) Insets(left = 408.dp.roundToPx(), top = (maxHeight * 0.45f).roundToPx(), bottom = bottom.roundToPx() + 40.dp.roundToPx())
                        else Insets(top = banner + (maxHeight * 0.22f).roundToPx(), bottom = tripCard + 24.dp.roundToPx())
                        wide -> Insets(left = 408.dp.roundToPx(), top = top.roundToPx(), bottom = bottom.roundToPx())
                        else -> Insets(top = top.roundToPx() + 8.dp.roundToPx(), bottom = cardHeight.toInt() + 8.dp.roundToPx())
                    },
                )
            }
        }

        val g = guidance
        if (g != null) GuidanceLayer(model, g, settings.voice, settings.units, wide, top, bottom, small) { b, c -> banner = b; tripCard = c }
        else {
            // What moves the map and what looks around it have nothing to act on without one.
            if (model.graph.styles.starts) {
                Controls(model, permission, top, allow)
                SearchHere(model, wide, top)
            }
            Credits(model, model.graph.styles.shown(settings.base), settings.view, wide, with(density) { cardHeight.toDp() }, bottom)
            FloatingCard(card, wide, maxHeight, top, bottom, stringResource(R.string.card_handle)) { head ->
                val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
                // The last line stops above the system's bar and the keyboard.
                val padding = PaddingValues(bottom = maxOf(bottom + 16.dp, keyboard + 8.dp))
                val moving = 24
                AnimatedContent(
                    model.panel,
                    transitionSpec = {
                        val way = if (model.deeper) moving else -moving
                        (fadeIn(tween(200, 60)) + slideInHorizontally(tween(260)) { (way * density.density).toInt() }) togetherWith fadeOut(tween(90))
                    },
                    contentKey = { System.identityHashCode(it) }, label = "panel",
                ) { panel ->
                    // Read here so that distances are written again as the person moves.
                    @Suppress("UNUSED_EXPRESSION") fix?.position
                    Panels(model, panel, if (panel === model.panel) head else Modifier, padding, settings, saved, recents, permission, used, speak, allow, record)
                }
            }
        }
        Message(model, wide)
        val telling = model.telling
        if (guidance == null) AnimatedVisibility(telling != null, enter = fadeIn(tween(260)) + slideInVertically(tween(420, easing = androidx.compose.animation.core.CubicBezierEasing(0.16f, 1f, 0.3f, 1f))) { it / 6 }, exit = fadeOut(tween(180))) {
            // It stays while it goes away.
            val last = remember { telling }
            (telling ?: last)?.let { YearTale(model, it) { model.telling = null } }
        }
    }
}

@Composable
private fun Panels(
    model: AppModel, panel: Panel, head: Modifier, padding: PaddingValues, settings: org.beyondmaps.data.Settings, saved: List<org.beyondmaps.data.SavedPlace>,
    recents: List<org.beyondmaps.data.Recent>, permission: Permission, used: Map<org.beyondmaps.data.Product, Int>, speak: () -> Unit, allow: () -> Unit, record: () -> Unit,
) = when (panel) {
    is HomePanel -> PanelFrame(head, { HomeHead(model, speak) }) { HomeBody(model, panel, settings, saved, recents, permission, padding, allow) }
    is SearchPanel -> PanelFrame(head, { SearchHead(model, panel, speak) }) { SearchBody(model, panel, saved, recents, padding) }
    is ResultsPanel -> PanelFrame(head, { ResultsHead(model, panel) }) { ResultsBody(model, panel, padding) }
    is PlacePanel -> PanelFrame(head, { PlaceHead(model, panel) }) { PlaceBody(model, panel, saved.firstOrNull { org.beyondmaps.core.Geodesy.quick(it.position, panel.found.best.position) < 25 }, settings.technical, settings.mode, padding) }
    is HerePanel -> PanelFrame(head, { HereHead(model, panel) }) { HereBody(model, panel, model.fix.collectAsStateWithLifecycle().value, saved.any { s -> s.role == org.beyondmaps.data.Role.Parked && (model.graph.location.distanceTo(s.position) ?: 1e6) < 30 }, padding) }
    is SharePanel -> PanelFrame(head, { ShareHead(model) }) { ShareBody(model, panel, settings, padding) }
    is PairPanel -> PanelFrame(head, { PairHead(model, panel) }) { PairBody(model, panel, padding) }
    is TimelinePanel -> PanelFrame(head, { TimelineHead(model, panel) }) { TimelineBody(model, panel, settings, model.graph.location.always, padding, record) }
    is CalendarPanel -> PanelFrame(head, { CalendarHead(model, panel) }) { CalendarBody(model, panel, padding) }
    is YearPanel -> PanelFrame(head, { YearHead(model, panel) }) { YearBody(model, panel, settings, padding) }
    is VisitPanel -> PanelFrame(head, { VisitHead(model, panel) }) { VisitBody(model, panel, padding) }
    is TripPanel -> PanelFrame(head, { TripHead(model, panel) }) { TripBody(model, panel, padding) }
    is ReachPanel -> PanelFrame(head, { ReachHead(model, panel) }) { ReachBody(model, panel, padding) }
    is MeasurePanel -> PanelFrame(head, { MeasureHead(model, panel) }) { MeasureBody(model, panel, padding) }
    is WeatherPanel -> PanelFrame(head, { WeatherHead(model, panel) }) { WeatherBody(model, panel, padding) }
    is HistoryPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.history), null, { model.back() }) }) { HistoryBody(model, panel, settings, model.graph.location.always, padding, record) }
    is OfflinePanel -> PanelFrame(head, { TitleHead(stringResource(R.string.offline), null, { model.back() }) }) { OfflineBody(model, panel, settings, padding) }
    is DefaultPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.default_app), null, { model.back() }) }) { DefaultBody(model, padding) }
    is SourcesPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.who_says_what), panel.place.found.best.name, { model.back() }) }) { SourcesBody(model, panel, padding) }
    is StopPanel -> PanelFrame(head, { StopHead(model, panel) }) { StopBody(model, panel, padding) }
    is AlertsPanel -> PanelFrame(head, { AlertsHead(model, panel) }) { AlertsBody(model, panel, padding) }
    is RunPanel -> PanelFrame(head, { RunHead(model, panel) }) { RunBody(model, panel, padding) }
    is AskPanel -> PanelFrame(head, { AskHead(model, panel) }) { AskBody(model, panel, padding, speak) }
    is RentalsPanel -> PanelFrame(head, { RentalsHead(model, panel) }) { RentalsBody(model, panel, padding) }
    is RentalPanel -> PanelFrame(head, { RentalHead(model, panel) }) { RentalBody(model, panel, padding) }
    is EmissionsPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.co2_title), stringResource(R.string.co2_by), { model.back() }) }) { EmissionsBody(model, panel, settings, padding) }
    is DirectionsPanel -> PanelFrame(head, { DirectionsHead(model, panel) }) { DirectionsBody(model, panel, settings.avoid, settings.car, padding) }
    is StepsPanel -> PanelFrame(head, { StepsHead(model, panel) }) { StepsBody(model, panel, padding) }
    is IncidentPanel -> PanelFrame(head, { IncidentHead(model, panel.incident) }) { IncidentBody(model, panel.incident, padding) }
    is SavedPanel -> PanelFrame(head, { SavedHead(model) }) { SavedBody(model, saved, padding) }
    is MapPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.map), null, { model.back() }) }) { MapBody(model, settings, padding) }
    is SettingsPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.yours), null, { model.back() }) }) { SettingsBody(model, settings, saved, padding) }
    is UsagePanel -> PanelFrame(head, { TitleHead(stringResource(R.string.services), stringResource(R.string.this_month), { model.back() }) }) { UsageBody(model, panel, settings, used, padding) }
    is KeysPanel -> PanelFrame(head, { TitleHead(stringResource(R.string.keys), null, { model.back() }) }) { KeysBody(model, panel, padding) }
}

@Composable
private fun MapSurface(model: AppModel) {
    // Mapbox's SDK refuses to make a map without a token: the ground stays bare, and the card says why.
    if (!model.graph.styles.starts) return Box(Modifier.fillMaxSize().background(Color(tints.shades.map.land)))
    AndroidView(
        factory = { context -> MapView(context, MapInitOptions(context, cameraOptions = model.start(), styleUri = null)).also { model.map.attach(it, model.start()) } },
        modifier = Modifier.fillMaxSize(),
        onRelease = { model.map.detach(it) },
    )
}

/**
 * Two buttons in one capsule: what the map shows, and where one is. Under it, the weather of what the map looks at,
 * the floors of a building, and the compass when north is not up.
 */
@Composable
private fun BoxScope.Controls(model: AppModel, permission: Permission, top: Dp, onAllow: () -> Unit) {
    val t = tints
    // As wide as the widest of them, the weather: the others do not move when it comes or goes.
    Column(Modifier.align(Alignment.TopEnd).padding(top = top + 10.dp, end = 9.dp).width(56.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Column(Modifier.width(50.dp).shadow(10.dp, Corners.pill).clip(Corners.pill).background(t.card)) {
            Box(Modifier.size(50.dp, 52.dp).tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.openMaps() }, Alignment.Center) { Icon(Icons.Layers, stringResource(R.string.map), Modifier.size(25.dp), t.tint) }
            Box(Modifier.padding(horizontal = 10.dp).height(1.dp).width(30.dp).background(t.line))
            val on = model.map.following
            Box(Modifier.size(50.dp, 52.dp).tap(shape = androidx.compose.ui.graphics.RectangleShape) { if (permission == Permission.None) onAllow() else model.locate() }, Alignment.Center) {
                Icon(if (on == Following.Heading) Icons.Compass2 else Icons.Locate, stringResource(R.string.locate), Modifier.size(24.dp), if (on == Following.None) t.soft else t.tint)
            }
        }
        // The weather of what the map looks at; inside a building, its floors take that place. It stays while it goes away.
        val sky = model.sky.takeIf { model.floors.isEmpty() }
        var lastSky by remember { mutableStateOf(sky) }
        if (sky != null) lastSky = sky
        AnimatedVisibility(sky != null, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) { (sky ?: lastSky)?.let { WeatherChip(model, it) } }
        // The floors of the building looked at, the highest at the top, the one shown on the accent.
        AnimatedVisibility(model.floors.isNotEmpty(), enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
            Column(Modifier.width(50.dp).shadow(10.dp, Corners.pill).clip(Corners.pill).background(t.card).heightIn(max = 264.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(vertical = 4.dp)) {
                for ((id, name) in model.floors) {
                    val on = id == model.floor
                    val label = if (id == "0" && name == "0") stringResource(R.string.floor_ground) else stringResource(R.string.floor, name)
                    Box(Modifier.size(50.dp, 42.dp).tap(shape = androidx.compose.ui.graphics.RectangleShape) { model.chooseFloor(id) }.semantics { contentDescription = label }, Alignment.Center) {
                        Box(Modifier.size(34.dp).background(if (on) t.action else Color.Transparent, CircleShape), Alignment.Center) {
                            Text(name.take(4), style = Type.label, color = if (on) Color.White else t.text, maxLines = 1)
                        }
                    }
                }
            }
        }
        val turned = abs((model.map.bearing + 180) % 360 - 180) > 1 || model.map.pitch > 1
        AnimatedVisibility(turned, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
            val label = stringResource(R.string.north_up)
            Box(Modifier.size(50.dp).shadow(10.dp, CircleShape).background(t.card, CircleShape).tap(shape = CircleShape) { model.map.north() }.semantics { contentDescription = label }, Alignment.Center) {
                androidx.compose.foundation.Canvas(Modifier.size(28.dp).rotate(-model.map.bearing.toFloat())) {
                    val w = size.width * 0.17f
                    fun needle(tip: Float) = Path().apply { moveTo(center.x, tip); lineTo(center.x + w, center.y); lineTo(center.x - w, center.y); close() }
                    drawPath(needle(0f), t.mark)
                    drawPath(needle(size.height), t.soft.copy(alpha = 0.55f))
                    drawCircle(t.card, 2.dp.toPx(), Offset(center.x, center.y))
                }
            }
        }
    }
}

/** After moving the map during a search: the same question, here. */
@Composable
private fun BoxScope.SearchHere(model: AppModel, wide: Boolean, top: Dp) {
    val results = model.panel as? ResultsPanel
    AnimatedVisibility(results?.moved == true, Modifier.align(Alignment.TopCenter).padding(top = top + 12.dp, start = if (wide) 400.dp else 0.dp), enter = fadeIn() + scaleIn(initialScale = 0.9f), exit = fadeOut()) {
        WordButton(stringResource(R.string.search_here), Modifier.shadow(10.dp, Corners.pill), Icons.Search, ground = tints.card) { results?.let(model::searchHere) }
    }
}

/** The notice of the service whose map is drawn; Mapbox's is drawn by its own SDK. */
@Composable
private fun BoxScope.Credits(model: AppModel, base: BaseMap, view: org.beyondmaps.data.MapView, wide: Boolean, card: Dp, bottom: Dp) {
    val credit = model.graph.styles.credit(base, view) ?: return
    Text(
        credit, Modifier.align(Alignment.BottomStart).padding(start = if (wide) 416.dp else 16.dp, bottom = if (wide) bottom + 8.dp else card + 14.dp).clip(Corners.badge).background(tints.card).padding(horizontal = 6.dp, vertical = 1.dp),
        style = Type.small.copy(fontSize = Type.small.fontSize * 0.8f), color = tints.text, maxLines = 1,
    )
}

@Composable
private fun BoxScope.Message(model: AppModel, wide: Boolean) {
    val text = model.message
    LaunchedEffect(text) {
        if (text != null) {
            delay(4_000)
            model.message = null
        }
    }
    AnimatedVisibility(text != null, Modifier.align(Alignment.TopCenter).padding(top = 120.dp, start = if (wide) 416.dp else 24.dp, end = if (wide) 70.dp else 70.dp), enter = fadeIn() + scaleIn(initialScale = 0.95f), exit = fadeOut()) {
        Text(text.orEmpty(), Modifier.shadow(12.dp, Corners.group).clip(Corners.group).background(Ink).tap(shape = Corners.group) { model.message = null }.semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 18.dp, vertical = 13.dp), color = Paper, style = Type.label)
    }
}
