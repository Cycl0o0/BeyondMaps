package org.beyondmaps.wear

import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.tiles.renderer.TileRenderer
import com.android.tools.screenshot.PreviewTest
import org.beyondmaps.link.WatchBoard
import org.beyondmaps.link.WatchLine
import java.util.TimeZone
import java.util.concurrent.Executor

// The tile of departures, drawn by the renderer of tiles as the watch would.

private val now = 1_800_000_000_000L - 1_800_000_000_000L % 60_000 + 20_000
private fun min(n: Double) = now + (n * 60_000).toLong()

private val eclipses = WatchBoard(
    stop = "Éclipses", distance = "120 m", made = now - 60_000,
    lines = listOf(
        WatchLine("C", 0xFFD15094.toInt(), null, "Noctiluques", listOf(min(3.5), min(12.0))),
        // A line whose network gives it no color: it takes the accent of the theme.
        WatchLine("B", null, null, "Trois-Comètes", listOf(min(-0.2), min(9.0))),
        WatchLine("15", 0xFF00A0E1.toInt(), 0xFF000000.toInt(), "Gare de Sainte-Lune Nord", listOf(min(6.0))),
        WatchLine("Express 3", 0xFF7AB51D.toInt(), 0xFF000000.toInt(), "Boulevard du Zénith", listOf(min(75.0))),
    ),
)

@Composable
private fun TileOf(board: WatchBoard?, asking: Boolean = false, palette: String? = null) {
    Look.wear(palette)
    // The board writes its hours as the watch's time zone has them: the pictures are drawn in one, wherever that is done.
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val device = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(config.screenWidthDp)
        .setScreenHeightDp(config.screenHeightDp)
        .setScreenDensity(LocalDensity.current.density)
        .setScreenShape(if (config.isScreenRound) DeviceParametersBuilders.SCREEN_SHAPE_ROUND else DeviceParametersBuilders.SCREEN_SHAPE_RECT)
        .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
        .build()
    val drawn = BoardLayout(context)
    val layout = LayoutElementBuilders.Layout.Builder().setRoot(drawn.layout(board, now, asking, device)).build()
    AndroidView(
        factory = { ctx ->
            FrameLayout(ctx).also { parent -> TileRenderer(ctx, Executor { it.run() }) { }.inflateAsync(layout, drawn.resources(), parent) }
        },
        modifier = Modifier.fillMaxSize().background(Color.Black),
    )
}

@PreviewTest
@RoundsFr
@Composable
fun TileBoard() = TileOf(eclipses)

@PreviewTest
@Rounds
@Composable
fun TileBoardEn() = TileOf(eclipses.copy(stop = "Gare de Sainte-Lune - Nord", distance = "240 m"))

@PreviewTest
@RoundsFr
@Composable
fun TileAsking() = TileOf(null, asking = true)

@PreviewTest
@RoundsFr
@Composable
fun TileNothing() = TileOf(eclipses.copy(lines = emptyList()))

@PreviewTest
@Rounds
@Composable
fun TileBoardBisexual() = TileOf(eclipses, palette = "bisexual")
