package org.beyondmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import org.beyondmaps.live.Paired
import org.beyondmaps.palette.Palettes
import org.beyondmaps.ui.Browsers
import org.beyondmaps.ui.CameraAsk
import org.beyondmaps.ui.ConfirmPair
import org.beyondmaps.ui.PairDigits
import org.beyondmaps.ui.TitleHead
import org.beyondmaps.ui.theme.BeyondTheme
import org.beyondmaps.ui.theme.tints

// Linking a browser, step by step, in both languages: what to look at after touching one of its screens. The camera
// itself cannot be drawn here.

private const val PHONE = "spec:width=360dp,height=560dp,dpi=480"
private const val NARROW = "spec:width=320dp,height=560dp,dpi=480"

private val browsers = listOf(
    Paired("https://open.example.org", "a", "", "", 0, browser = "Firefox · macOS"),
    Paired("https://open.example.org", "b", "", "", 0, browser = ""),
    Paired("https://cartes.example.org", "c", "", "", 0, check = "1048"),
)

@Composable
private fun Sheet(dark: Boolean, title: Int, body: @Composable () -> Unit) = BeyondTheme(Palettes.default, dark) {
    Column(Modifier.fillMaxSize().background(tints.card).padding(top = 12.dp)) {
        TitleHead(stringResource(title), null, onClose = { })
        body()
    }
}

@PreviewTest
@Preview(device = PHONE)
@Composable
fun BrowsersLinked() = Sheet(false, R.string.pair_browser) { Browsers(browsers, null, { }, { }, { }, { }) }

@PreviewTest
@Preview(device = PHONE, locale = "fr")
@Composable
fun BrowsersLinkedAtNight() = Sheet(true, R.string.pair_browser) { Browsers(browsers, null, { }, { }, { }, { }) }

@PreviewTest
@Preview(device = PHONE, locale = "fr")
@Composable
fun NoBrowserAfterACodeAnotherPhoneRead() = Sheet(false, R.string.pair_browser) { Browsers(emptyList(), R.string.pair_taken, { }, { }, { }, { }) }

@PreviewTest
@Preview(device = NARROW)
@Composable
fun NoBrowserOnNarrowScreen() = Sheet(true, R.string.pair_browser) { Browsers(emptyList(), null, { }, { }, { }, { }) }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun CameraAsked() = Sheet(false, R.string.pair_scan) { CameraAsk(false, null, { }, { }) }

@PreviewTest
@Preview(device = PHONE, locale = "fr")
@Composable
fun CameraRefused() = Sheet(false, R.string.pair_scan) { CameraAsk(true, R.string.pair_not_a_code, { }, { }) }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun CodeRead() = Sheet(false, R.string.pair_confirm_title) { ConfirmPair("open.example.org", false, null) { } }

@PreviewTest
@Preview(device = NARROW, locale = "fr")
@Composable
fun CodeReadAtNight() = Sheet(true, R.string.pair_confirm_title) { ConfirmPair("une-adresse-plutot-longue.cartes.example.org", true, R.string.failure_offline) { } }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun DigitsToType() = Sheet(false, R.string.pair_digits_title) { PairDigits("1048") { } }

@PreviewTest
@Preview(device = NARROW, locale = "fr")
@Composable
fun DigitsToTypeAtNight() = Sheet(true, R.string.pair_digits_title) { PairDigits("0007") { } }
