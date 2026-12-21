package org.beyondmaps.wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.TimeSource
import com.android.tools.screenshot.PreviewTest
import org.beyondmaps.link.Stage
import org.beyondmaps.link.Turn
import org.beyondmaps.link.WatchGuidance

// The screens of the watch, drawn as pictures on a computer, without a watch to look at them on. The map is a stand-in in
// the colors the theme gives the night; the drawings stand in for those the phone sends. Most are in the theme the app
// starts with; the last ones wear another, as the phone would have them do.

@Preview(name = "small", device = "id:wearos_small_round", showSystemUi = true)
@Preview(name = "large", device = "id:wearos_large_round", showSystemUi = true)
annotation class Rounds

@Preview(name = "small fr", device = "id:wearos_small_round", showSystemUi = true, locale = "fr")
@Preview(name = "large fr", device = "id:wearos_large_round", showSystemUi = true, locale = "fr")
annotation class RoundsFr

/** A clock that has stopped: a picture drawn again tomorrow is the same picture. */
private val stopped = object : TimeSource {
    @Composable
    override fun currentTime(): String = "10:09"
}

/** The watch's theme, with that clock. */
@Composable
private fun Pictured(content: @Composable () -> Unit) = CompositionLocalProvider(LocalClock provides stopped) { MaterialTheme(content = content) }

private fun g(
    figure: String? = "350",
    unit: String? = "m",
    title: String? = null,
    text: String = "Cours des Trois-Comètes",
    then: String? = null,
    stage: Stage = Stage.OnRoute,
    colored: Boolean = false,
    left: String = "12 min",
) = WatchGuidance(
    trip = 1, stage = stage, step = 3, colored = colored, figure = figure, unit = unit, title = title, text = text,
    instruction = "", then = then, arrival = "13:42", left = left, distance = "4.3 km", toNextM = 350.0, said = 3,
    turn = Turn.Right, made = 0,
)

/** A turn to the right, as the phone draws it: white, the other way faint. */
private fun right(size: Int = 112): Bitmap {
    val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    val s = size / 112f
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 13 * s; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.ROUND }
    c.drawLine(42 * s, 50 * s, 42 * s, 8 * s, Paint(stroke).apply { color = 0x61FFFFFF })
    c.drawPath(Path().apply { moveTo(42 * s, 106 * s); lineTo(42 * s, 58 * s); quadTo(42 * s, 44 * s, 56 * s, 44 * s); lineTo(74 * s, 44 * s) }, Paint(stroke).apply { color = 0xFFFFFFFF.toInt() })
    c.drawPath(Path().apply { moveTo(72 * s, 24 * s); lineTo(100 * s, 44 * s); lineTo(72 * s, 64 * s); close() }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
    return b
}

private fun left(size: Int = 112): Bitmap {
    val r = right(size)
    val m = android.graphics.Matrix().apply { preScale(-1f, 1f) }
    return Bitmap.createBitmap(r, 0, 0, size, size, m, true)
}

/** A cup, for the arrival. */
private fun cup(size: Int = 112): Bitmap {
    val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    val s = size / 112f
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    c.drawPath(Path().apply { moveTo(30 * s, 18 * s); lineTo(82 * s, 18 * s); quadTo(82 * s, 70 * s, 56 * s, 70 * s); quadTo(30 * s, 70 * s, 30 * s, 18 * s); close() }, p)
    c.drawRect(52 * s, 68 * s, 60 * s, 86 * s, p)
    c.drawRoundRect(RectF(36 * s, 84 * s, 76 * s, 96 * s), 4 * s, 4 * s, p)
    return b
}

/**
 * A map at night with the way drawn on it and the arrow of the position. Standard's light of the night leaves about half of
 * the colors it is given: the grounds are halved here too.
 */
@Composable
private fun OnMap(trip: Boolean = true, palette: String? = null, content: @Composable BoxScope.() -> Unit) {
    // The pictures are drawn one after the other by the same program: each says its theme.
    Look.wear(palette)
    val density = LocalDensity.current.density
    val look = Look.shades.map
    fun lit(color: Int) = Color(color).let { Color(it.red * 0.55f, it.green * 0.55f, it.blue * 0.55f) }
    Pictured {
        Box(Modifier.fillMaxSize().background(lit(look.land))) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val street = lit(look.roads)
                look.night?.let { drawRect(lit(it.greenspace), topLeft = Offset(w * 0.62f, h * 0.10f), size = androidx.compose.ui.geometry.Size(w * 0.5f, h * 0.25f)) }
                drawRect(lit(look.water), topLeft = Offset(-w * 0.1f, h * 0.78f), size = androidx.compose.ui.geometry.Size(w * 0.45f, h * 0.3f))
                for (x in listOf(0.18f, 0.5f, 0.8f)) drawLine(street, Offset(w * x, 0f), Offset(w * (x + 0.06f), h), strokeWidth = 7f * density)
                for (y in listOf(0.3f, 0.6f, 0.86f)) drawLine(street, Offset(0f, h * y), Offset(w, h * (y - 0.05f)), strokeWidth = 6f * density)
                if (trip) {
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(w * 0.5f, h * 1.05f)
                        lineTo(w * 0.5f, h * 0.45f)
                        lineTo(w * 1.05f, h * 0.42f)
                    }
                    drawPath(path, Color(look.routeEdge), style = Stroke(width = 12f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, Color(look.route), style = Stroke(width = 7f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            val puck = if (trip) Marks.arrow(density, look.puck) else Marks.puck(density, look.puck)
            Image(puck.asImageBitmap(), null, Modifier.align(Alignment.Center).offset(y = if (trip) 26.dp else 0.dp).size(if (trip) 40.dp else 22.dp))
            content()
        }
    }
}

@Composable
private fun TripOn(shown: Phone.Shown, sure: Boolean = false, palette: String? = null) = OnMap(palette = palette) { Trip(shown, onTop = {}, onBottom = {}, onEnd = {}, sure = sure) }

@PreviewTest
@Rounds
@Composable
fun TurnRight() = TripOn(Phone.Shown(g(), right(), null))

@PreviewTest
@RoundsFr
@Composable
fun TurnRightFr() = TripOn(Phone.Shown(g(text = "Cours des Trois-Comètes"), right(), null))

@PreviewTest
@RoundsFr
@Composable
fun TurnThenLeft() = TripOn(Phone.Shown(g(figure = "80", text = "Rue des Perséides", then = "Rue des Sélénites"), right(), left()))

@PreviewTest
@Rounds
@Composable
fun LongRoad() = TripOn(Phone.Shown(g(figure = "1.2", unit = "km", text = "Avenue de l’Observatoire de la Voie-Lactée"), left(), null))

@PreviewTest
@RoundsFr
@Composable
fun Ride() = TripOn(
    Phone.Shown(
        g(figure = "13:42", unit = null, text = "Monte à Éclipses → Noctiluques", colored = true, left = "24 min"),
        Marks.badge("C", 0xFFD6007E.toInt(), 0xFFFFFFFF.toInt(), 2.75f),
        null,
    ),
)

@PreviewTest
@Rounds
@Composable
fun Waiting() = TripOn(Phone.Shown(g(figure = null, unit = null, title = "Waiting for your position…", text = "Head north on Cours des Équinoxes"), cup(), null))

@PreviewTest
@RoundsFr
@Composable
fun Rerouting() = TripOn(Phone.Shown(g(figure = null, unit = null, title = "Recherche d’un autre chemin…", text = "Halle des Perséides", stage = Stage.Rerouting), left(), null))

@PreviewTest
@RoundsFr
@Composable
fun Arrived() = TripOn(Phone.Shown(g(figure = null, unit = null, title = "Tu y es", text = "Halle des Perséides", stage = Stage.Arrived, left = "0 min"), cup(), null))

@PreviewTest
@RoundsFr
@Composable
fun EndAsked() = TripOn(Phone.Shown(g(), right(), null), sure = true)

@PreviewTest
@Rounds
@Composable
fun DimmedTurn() {
    Look.wear(null)
    Pictured {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Dimmed(Phone.Shown(g(), right(), null), MainActivity.Dimmed(burnIn = true, lowBit = false))
            Clock(Color.Transparent)
        }
    }
}

@PreviewTest
@RoundsFr
@Composable
fun AroundAsk() = OnMap(trip = false) {
    Clock(Look.Ground)
    Allow(onAllow = {}, modifier = Modifier.align(Alignment.Center))
}

@PreviewTest
@Rounds
@Composable
fun AroundMoved() = OnMap(trip = false) {
    Clock(Look.Ground)
    Locate(onClick = {}, modifier = Modifier.align(Alignment.CenterEnd).offset(y = 34.dp).padding(end = 8.dp))
}

/** A watch built without Mapbox's token, before the phone has sent its own: no map, and why. */
@Composable
private fun Unmapped() = Wearing(null) {
    Pictured {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Clock(Look.Ground)
            NoMap(Modifier.align(Alignment.Center))
        }
    }
}

@PreviewTest
@Rounds
@Composable
fun NoToken() = Unmapped()

@PreviewTest
@RoundsFr
@Composable
fun NoTokenFr() = Unmapped()

private val credited = listOf(
    WatchMap.Credit("© Mapbox", "https://www.mapbox.com/about/maps/", false),
    WatchMap.Credit("© OpenStreetMap", "https://www.openstreetmap.org/copyright", false),
    WatchMap.Credit("Improve this map", "https://apps.mapbox.com/feedback/", true),
)

@PreviewTest
@RoundsFr
@Composable
fun CreditsFr() = Wearing(null) { Credits(credited) {} }

@PreviewTest
@Rounds
@Composable
fun CreditsEn() = Wearing(null) { Credits(credited) {} }

/** A screen without a map, in the theme [palette]: the one the app starts with when none is named. */
@Composable
private fun Wearing(palette: String?, content: @Composable () -> Unit) {
    Look.wear(palette)
    content()
}

@PreviewTest
@Rounds
@Composable
fun TurnRightNonBinary() = TripOn(Phone.Shown(g(), right(), null), palette = "nonbinary")

@PreviewTest
@Rounds
@Composable
fun EndAskedTransgender() = TripOn(Phone.Shown(g(), right(), null), sure = true, palette = "transgender")

@PreviewTest
@Rounds
@Composable
fun AroundAskLesbian() = OnMap(trip = false, palette = "lesbian") {
    Clock(Look.Ground)
    Allow(onAllow = {}, modifier = Modifier.align(Alignment.Center))
}

@PreviewTest
@Rounds
@Composable
fun CreditsRainbow() = Wearing("rainbow") { Credits(credited) {} }
