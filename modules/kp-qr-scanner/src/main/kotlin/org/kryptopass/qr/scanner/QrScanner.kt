package org.kryptopass.qr.scanner

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

/**
 * A camera that reads QR codes. It fills the size given by [modifier], of any shape, and asks for the permission by itself.
 *
 * @param onRead once per code. The picture stays still on it until [QrScannerState.resume].
 * @param overlay over the picture, for the app's own buttons. By default, the torch.
 * @param denied instead of the picture, while there is no permission.
 */
@Composable
public fun QrScanner(
    onRead: (QrCode) -> Unit,
    modifier: Modifier = Modifier,
    state: QrScannerState = rememberQrScannerState(),
    style: QrScannerStyle = QrScannerStyle(),
    denied: @Composable BoxScope.(QrPermission) -> Unit = { QrScannerDefaults.Denied(it) },
    overlay: @Composable BoxScope.(QrScannerState) -> Unit = { QrScannerDefaults.Torch(it, Modifier.align(Alignment.BottomEnd)) },
) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.allowed()) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(RequestPermission()) { allowed = it; refused = !it }
    val permission = remember(context, launcher) { QrPermission(context) { launcher.launch(Manifest.permission.CAMERA) } }
    // It may come back from Android's settings.
    LifecycleResumeEffect(context) { allowed = context.allowed(); onPauseOrDispose {} }
    LaunchedEffect(Unit) { if (!allowed && !refused) permission.ask() }

    val haptics = LocalHapticFeedback.current
    val read by rememberUpdatedState(onRead)
    LaunchedEffect(state, state.code) {
        val code = state.code ?: return@LaunchedEffect
        if (state.config.haptics) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        delay(state.config.celebrate)
        read(code)
    }
    Box(modifier.clip(style.shape).background(style.background), Alignment.Center) {
        if (allowed) { Picture(state, style); overlay(state) } else if (refused) denied(permission)
    }
}

/** What can be done when the camera was refused. */
@Stable
public class QrPermission internal constructor(private val context: Context, private val request: () -> Unit) {
    public fun ask(): Unit = request()

    /** After two refusals Android no longer asks, and only its settings can change it. */
    public fun openSettings(): Unit =
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
}

/** What is drawn if the app does not say otherwise. Its texts are resources, `qr_scanner_…`, that the app can replace. */
public object QrScannerDefaults {
    @Composable
    public fun Torch(state: QrScannerState, modifier: Modifier = Modifier) {
        if (!state.hasTorch) return
        Box(
            modifier.padding(8.dp).size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)).clickable(role = Role.Button) { state.torch = !state.torch },
            Alignment.Center,
        ) {
            Image(
                painterResource(if (state.torch) R.drawable.qr_scanner_torch_off else R.drawable.qr_scanner_torch_on),
                stringResource(if (state.torch) R.string.qr_scanner_torch_off else R.string.qr_scanner_torch_on), Modifier.size(24.dp),
            )
        }
    }

    @Composable
    public fun Denied(permission: QrPermission, modifier: Modifier = Modifier): Unit =
        Column(modifier.padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            BasicText(stringResource(R.string.qr_scanner_denied), style = white)
            Action(stringResource(R.string.qr_scanner_allow), permission::ask)
            Action(stringResource(R.string.qr_scanner_settings), permission::openSettings)
        }

    @Composable
    private fun Action(text: String, act: () -> Unit) = Box(
        Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.16f)).clickable(role = Role.Button, onClick = act).padding(horizontal = 20.dp, vertical = 14.dp),
    ) { BasicText(text, style = white) }

    private val white = TextStyle(Color.White, 15.sp, textAlign = TextAlign.Center)
}

@Composable
private fun BoxScope.Picture(state: QrScannerState, style: QrScannerStyle) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember {
        PreviewView(context).apply {
            // A texture, not a surface of its own: the page can clip it and move it.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(state, owner, size) {
        if (size == IntSize.Zero) return@LaunchedEffect
        // What is looked at is what is seen, so another size is another start. Only for the last one, if it is growing.
        delay(50)
        state.start(owner, view)
    }
    DisposableEffect(state) { onDispose { state.stop() } }

    var touch by remember { mutableStateOf<Touch?>(null) }
    AndroidView({ view }, Modifier.matchParentSize().onSizeChanged { size = it }.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var tap = state.config.tapToFocus
            do {
                val event = awaitPointerEvent()
                if (event.changes.any { it.id != down.id || it.isConsumed || (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) tap = false
                // With one finger the page scrolls; two are for the camera.
                if (state.config.pinchToZoom && event.changes.count { it.pressed } > 1) {
                    val factor = event.calculateZoom()
                    if (factor != 1f) state.pinch(factor)
                    event.changes.forEach { it.consume() }
                } else if (tap && event.changes.none { it.pressed } && event.changes.first().uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                    val at = down.position
                    if (state.focus(view.meteringPointFactory.createPoint(at.x, at.y))) touch = Touch(at)
                }
            } while (event.changes.any { it.pressed })
        }
    })
    // It stands still on the very frame that was read: the preview is already ahead of it.
    state.code?.let { Image(remember(it) { it.frame.asImageBitmap() }, null, Modifier.matchParentSize()) }
    touch?.let { FocusRing(it, style.focusRing, Modifier.matchParentSize()) { touch = null } }
    Corners(state, style, Modifier.matchParentSize())
}

private fun Context.allowed() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
