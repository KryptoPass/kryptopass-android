package org.kryptopass.qr.scanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.sqrt

/** Shows [text] as a QR code. Nothing is drawn if it does not fit in one (some 2 900 bytes). Dark on white, or cameras would not read it. */
@Composable
public fun QrImage(text: String, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp), margin: Dp = 10.dp) {
    val cells = remember(text) { QrCodes.write(text) }
    val side = sqrt(cells.size.toFloat()).toInt()
    if (side == 0) return
    val label = stringResource(R.string.qr_scanner_code)
    Canvas(modifier.aspectRatio(1f).clip(shape).background(Color.White).padding(margin).semantics { contentDescription = label }) {
        val cell = size.width / side
        // A little over its place, so that no thin line is left between two squares.
        for (y in 0 until side) for (x in 0 until side) if (cells[y * side + x]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
    }
}

/** What the scanner is doing and what it costs, for whoever is adjusting it. */
@Composable
public fun QrScannerHud(state: QrScannerState, modifier: Modifier = Modifier, style: TextStyle = TextStyle(Color.White, 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)) {
    val stats = state.stats
    val phase = stringResource(when (stats.phase) { QrPhase.Searching -> R.string.qr_scanner_searching; QrPhase.Zooming -> R.string.qr_scanner_zooming; QrPhase.Read -> R.string.qr_scanner_read })
    fun number(value: Float) = String.format(Locale.ROOT, "%5.1f", value)
    BasicText(
        "$phase\nfps   ${number(stats.fps)}\nzxing ${number(stats.readMs)} ms\ncnn   ${number(stats.detectMs)} ms · ${(stats.score * 100).toInt()} %\nzoom  ${number(stats.zoom)}×\n${stats.width}×${stats.height}",
        modifier.clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(6.dp), style,
    )
}
