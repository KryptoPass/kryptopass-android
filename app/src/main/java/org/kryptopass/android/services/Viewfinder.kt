package org.kryptopass.android.services

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import org.kryptopass.design.*
import org.kryptopass.qr.scanner.QrScanner
import org.kryptopass.qr.scanner.QrScannerStyle
import org.kryptopass.qr.scanner.R as Qr
import org.kryptopass.qr.scanner.rememberQrScannerState

/** The camera of :kp-qr-scanner dressed as KryptoPass. It stops after each code.
 * @param held the last code is being tried. It looks for another one when that ends. */
@Composable
internal fun Viewfinder(modifier: Modifier, held: Boolean, found: (String) -> Unit) {
    val scanner = rememberQrScannerState()
    var tried by remember { mutableStateOf(false) }
    LaunchedEffect(held) {
        if (held) tried = true else if (tried) { tried = false; scanner.resume() }
    }
    QrScanner(
        { found(it.text) }, modifier, scanner,
        QrScannerStyle(color = Kirigami.Theme.highlightColor, readColor = Kirigami.Theme.positiveTextColor, shape = Kirigami.Shapes.dialog),
        denied = { permission ->
            Column(Modifier.padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
                KText(stringResource(Qr.string.qr_scanner_denied), color = Color.White)
                KButton(stringResource(Qr.string.qr_scanner_settings), permission::openSettings)
                KButton(stringResource(Qr.string.qr_scanner_allow), permission::ask, style = KButtonStyle.Primary)
            }
        },
    ) {
        // In its own box: the button keeps its modifier inside the tooltip, where the corner is another one.
        if (scanner.hasTorch) Box(Modifier.align(Alignment.BottomEnd).padding(Kirigami.Units.smallSpacing)) {
            KIconButton(
                if (scanner.torch) KdeIcons.FlashlightOff else KdeIcons.FlashlightOn, stringResource(if (scanner.torch) Qr.string.qr_scanner_torch_off else Qr.string.qr_scanner_torch_on),
                { scanner.torch = !scanner.torch }, tint = Color.White,
            )
        }
    }
}
