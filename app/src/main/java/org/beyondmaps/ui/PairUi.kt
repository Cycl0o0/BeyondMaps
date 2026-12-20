package org.beyondmaps.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.beyondmaps.R
import org.beyondmaps.live.CodeReader
import org.beyondmaps.live.Paired
import org.beyondmaps.ui.theme.Corners
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints
import java.util.concurrent.Executors

// A browser linked to this phone: the browsers there are, the camera on the code one shows, what linking means before it
// is done, and the digits to carry over to the browser.

@Composable
fun PairHead(model: AppModel, p: PairPanel) = TitleHead(
    stringResource(
        when (p.step) {
            PairStep.Browsers -> R.string.pair_browser
            PairStep.Scan -> R.string.pair_scan
            is PairStep.Confirm -> R.string.pair_confirm_title
            is PairStep.Digits -> R.string.pair_digits_title
        },
    ),
    null, onClose = { model.back() },
)

@Composable
fun PairBody(model: AppModel, p: PairPanel, padding: PaddingValues) {
    val items by model.graph.pairings.items.collectAsStateWithLifecycle()
    var undoing by remember { mutableStateOf<Paired?>(null) }
    val step = p.step
    if (step is PairStep.Digits) LaunchedEffect(step.id) { model.awaitBrowser(p, step.id) }
    LazyColumn(contentPadding = padding) {
        item {
            when (step) {
                PairStep.Browsers -> Browsers(items, p.said, onScan = { model.scanCode() }, onPaste = { model.pasteCode(p) }, onDigits = { model.showDigits(it) }, onUnlink = { undoing = it })
                PairStep.Scan -> Scan(p.said, onRead = { model.readCode(p, it) }, onPaste = { model.pasteCode(p) })
                is PairStep.Confirm -> ConfirmPair(step.code.host, p.busy, p.said) { model.link(p, step.code) }
                is PairStep.Digits -> items.firstOrNull { it.id == step.id }.let { with -> PairDigits(with?.check.orEmpty()) { model.cancelPairing(p, with) } }
            }
        }
    }
    undoing?.let { with -> Sure(stringResource(R.string.pair_unlink_sure), { undoing = null }, stringResource(R.string.unlink)) { undoing = null; model.unpair(with) } }
}

/** What there is to tell about the last thing tried. */
@Composable
private fun Said(said: Int?) {
    if (said != null) Text(stringResource(said), style = Type.small, color = tints.closed)
}

/** The browsers linked, those still waiting for their digits, and the ways to link one more. */
@Composable
fun Browsers(items: List<Paired>, said: Int?, onScan: () -> Unit, onPaste: () -> Unit, onDigits: (Paired) -> Unit, onUnlink: (Paired) -> Unit) {
    val t = tints
    Column {
        if (items.isEmpty()) Text(stringResource(R.string.pair_none), Modifier.padding(horizontal = 18.dp), style = Type.body)
        for (with in items) {
            val name = with.browser
            if (name == null) {
                ListRow(
                    stringResource(R.string.pair_waiting), under = { Under(with.host) }, lead = { IconDisc(Icons.Globe, ground = t.fill, ink = t.soft) },
                    onClick = { onDigits(with) }, trailing = { Icon(Icons.Forward, null, Modifier.size(16.dp), t.soft) },
                )
            } else {
                ListRow(
                    name.ifEmpty { stringResource(R.string.pair_browser_unnamed) }, under = { Under(with.host) }, lead = { IconDisc(Icons.Globe) },
                    trailing = { Text(stringResource(R.string.unlink), Modifier.tap(shape = Corners.pill) { onUnlink(with) }.padding(horizontal = 12.dp, vertical = 15.dp), style = Type.label, color = t.tint) },
                )
            }
        }
        Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp), Arrangement.spacedBy(12.dp)) {
            Said(said)
            Wide(stringResource(R.string.pair_scan), onClick = onScan)
            WordButton(stringResource(R.string.pair_paste), icon = Icons.Copy, onClick = onPaste)
            Text(stringResource(R.string.pair_privacy), style = Type.small, color = t.soft)
        }
    }
}

/** The camera on the code, once it may look. Before, why it asks; refused, the other way to give the code. */
@Composable
private fun Scan(said: Int?, onRead: (String) -> Unit, onPaste: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        allowed = yes
        refused = !yes
    }
    if (!allowed || refused) return CameraAsk(refused, said, onAllow = { ask.launch(Manifest.permission.CAMERA) }, onPaste)
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        // The camera could not be opened: as when it may not be.
        CodeCamera(Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f).clip(Corners.group).background(Color.Black), onRead) { refused = true }
        Text(stringResource(R.string.pair_scan_hint), Modifier.fillMaxWidth(), style = Type.body)
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
            Said(said)
            WordButton(stringResource(R.string.pair_paste), icon = Icons.Copy, onClick = onPaste)
        }
    }
}

/** Why the camera is asked for; [refused]: it may not look, and the code can be pasted instead. */
@Composable
fun CameraAsk(refused: Boolean, said: Int?, onAllow: () -> Unit, onPaste: () -> Unit) {
    Column(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(if (refused) R.string.pair_camera_refused else R.string.pair_camera_why), style = Type.body)
        if (!refused) Wide(stringResource(R.string.pair_allow_camera), onClick = onAllow)
        Said(said)
        WordButton(stringResource(R.string.pair_paste), icon = Icons.Copy, onClick = onPaste)
    }
}

/**
 * What the camera sees, looked at for a code. [onRead] is told every code read, the same one more than once;
 * [onFailed]: no camera could be opened.
 */
@Composable
private fun CodeCamera(modifier: Modifier, onRead: (String) -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val read by rememberUpdatedState(onRead)
    val failed by rememberUpdatedState(onFailed)
    // Drawn as part of the screen, so that it takes the rounded corners and moves with the card.
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        val reader = Executors.newSingleThreadExecutor()
        val asked = ProcessCameraProvider.getInstance(context)
        var cameras: ProcessCameraProvider? = null
        var over = false
        asked.addListener({
            if (over) return@addListener
            try {
                val provider = asked.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                // Enough points for a code held at arm's length, and few enough to read several pictures a second.
                val sharp = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                val pictures = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).setResolutionSelector(sharp).build()
                var light = ByteArray(0)
                pictures.setAnalyzer(reader) { picture ->
                    // Only the light of the picture is looked at, here and now: nothing of it is kept.
                    val text = picture.use {
                        val plane = it.planes[0]
                        val count = plane.buffer.remaining()
                        if (light.size < count) light = ByteArray(count)
                        plane.buffer.get(light, 0, count)
                        CodeReader.read(light, plane.rowStride, it.width, it.height)
                    }
                    if (text != null) context.mainExecutor.execute { if (!over) read(text) }
                }
                val lens = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                provider.unbindAll()
                provider.bindToLifecycle(owner, lens, preview, pictures)
                cameras = provider
            } catch (e: Exception) {
                // No camera on this device, or none that can be opened now.
                failed()
            }
        }, context.mainExecutor)
        onDispose {
            over = true
            cameras?.unbindAll()
            reader.shutdown()
        }
    }
    AndroidView({ view }, modifier)
}

/** Before anything is shared: the site the code is of, and what linking means. */
@Composable
fun ConfirmPair(host: String, busy: Boolean, said: Int?, onLink: () -> Unit) {
    val t = tints
    // A long address is cut where its parts are, so that it reads as it is.
    val address = host.replace(".", ".\u200B")
    Column(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().clip(Corners.group).background(t.fill).padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
            IconDisc(Icons.Globe)
            Text(address, style = Type.strong, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Text(stringResource(R.string.pair_confirm, address), style = Type.body)
        Said(said)
        Wide(stringResource(R.string.pair_link), busy, onClick = onLink)
    }
}

/** The digits that only this phone and the browser of the code can work out, for the person to carry from one to the other. */
@Composable
fun PairDigits(digits: String, onCancel: () -> Unit) {
    val t = tints
    // Read out one by one, not as a number.
    val spelled = digits.toList().joinToString(" ")
    Column(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth().clip(Corners.group).background(t.fill).padding(vertical = 28.dp), Alignment.Center) {
            Text(digits, Modifier.semantics { contentDescription = spelled }, style = Type.huge.copy(letterSpacing = 0.14.em), maxLines = 1)
        }
        Text(stringResource(R.string.pair_digits_about), style = Type.body)
        Text(stringResource(R.string.pair_waiting), style = Type.small, color = t.soft)
        WordButton(stringResource(R.string.cancel), onClick = onCancel)
    }
}
