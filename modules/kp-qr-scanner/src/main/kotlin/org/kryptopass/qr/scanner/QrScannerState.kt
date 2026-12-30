package org.kryptopass.qr.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.view.Choreographer
import androidx.annotation.MainThread
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

/** Corners x, y, clockwise on the screen, from 0 to 1 over the preview. */
internal class Target(val corners: FloatArray)

/** Keeps a scanner and everything it uses while it is in the composition. A new [config] starts it again. */
@Composable
public fun rememberQrScannerState(config: QrScannerConfig = QrScannerConfig()): QrScannerState {
    val context = LocalContext.current.applicationContext
    val state = remember(config) { QrScannerState(context, config) }
    DisposableEffect(state) { onDispose { state.close() } }
    return state
}

/**
 * What the scanner sees, and what can be asked of it. Everything here can be read from a composable.
 *
 * zxing-cpp tries every frame; when it cannot, some of them go also to the [QrDetector], whose boxes move the zoom.
 * After a code is read it stops until [resume].
 */
@Stable
public class QrScannerState internal constructor(private val context: Context, internal val config: QrScannerConfig) {
    // A frame that arrives when it is closing is of no use to anybody.
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), { Thread(it, "qr") }, ThreadPoolExecutor.DiscardPolicy())

    /** The code that has been read, until [resume]. */
    public var code: QrCode? by mutableStateOf(null)
        private set
    /** How it goes, frame by frame. Read it only where it is drawn. */
    public var stats: QrStats by mutableStateOf(QrStats())
        private set
    public var hasTorch: Boolean by mutableStateOf(false)
        private set
    internal var target: Target? by mutableStateOf(null)
        private set

    private var lit by mutableStateOf(false)
    public var torch: Boolean
        get() = lit
        set(on) {
            if (!hasTorch) return
            camera?.cameraControl?.enableTorch(on) ?: return
            lit = on
        }

    // Main thread.
    private val auto = AutoZoom(config.autoZoom ?: QrAutoZoom())
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    private var uses = emptyArray<UseCase>()
    private var asked = 1f
    /** By [pause], not because a code was read. */
    private var stopped = false

    // Shared.
    @Volatile private var paused = false
    @Volatile private var zooming = false
    @Volatile private var zoom = 1f

    // Thread of the frames.
    private var detector: QrDetector? = null
    private var frames = 0
    private var lookups = 0
    private var fps = 0f
    private var lastFrame = 0L
    private var detectMs = 0f
    private var score = 0f

    private val ticker = object : Choreographer.FrameCallback {
        override fun doFrame(time: Long) {
            if (camera == null) return
            if (auto.step(SystemClock.uptimeMillis())) apply()
            zooming = auto.moving
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** [view] must be laid out: what it crops is what is looked at. */
    internal suspend fun start(owner: LifecycleOwner, view: PreviewView) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val port = view.viewPort ?: return
        val shape = AspectRatioStrategy(androidx.camera.core.AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(shape).build()).build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(shape)
                    .setResolutionStrategy(ResolutionStrategy(config.resolution, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build(),
            ).build()
        preview.surfaceProvider = view.surfaceProvider
        analysis.setAnalyzer(worker) { image -> image.use(::look) }
        // Only its own: the app may be using the camera for something else.
        stop()
        uses = arrayOf(preview, analysis)
        val camera = provider.bindToLifecycle(
            owner, CameraSelector.DEFAULT_BACK_CAMERA,
            UseCaseGroup.Builder().setViewPort(port).addUseCase(preview).addUseCase(analysis).build(),
        )
        this.provider = provider
        this.camera = camera
        camera.cameraInfo.zoomState.value?.let { auto.range = it.minZoomRatio..it.maxZoomRatio }
        hasTorch = camera.cameraInfo.hasFlashUnit()
        asked = 0f
        apply()
        Choreographer.getInstance().removeFrameCallback(ticker)
        Choreographer.getInstance().postFrameCallback(ticker)
    }

    /** Lets the camera go. It can start again. */
    internal fun stop() {
        provider?.unbind(*uses)
        uses = emptyArray()
        provider = null
        camera = null
        target = null
        lit = false
    }

    /** For good. */
    internal fun close() {
        stop()
        worker.execute { detector?.close(); detector = null }
        worker.shutdown()
    }

    /** Forgets what was read and looks for another. */
    @MainThread
    public fun resume() {
        code = null
        target = null
        auto.reset(SystemClock.uptimeMillis())
        stopped = false
        paused = false
    }

    /** Stops looking, with the camera on, until [resume]. */
    @MainThread
    public fun pause() {
        stopped = true
        paused = true
        target = null
        auto.hold()
    }

    internal fun pinch(factor: Float) {
        if (paused) return
        auto.pinch(factor, SystemClock.uptimeMillis())
        apply()
    }

    /** Focus and light for what is at [point]; after a while the camera decides again. @return false if it is not looking. */
    internal fun focus(point: MeteringPoint): Boolean {
        val control = camera?.cameraControl?.takeIf { !paused } ?: return false
        control.startFocusAndMetering(
            FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(config.focusFor.inWholeMilliseconds, TimeUnit.MILLISECONDS).build(),
        )
        return true
    }

    private fun apply() {
        zoom = auto.zoom
        // The camera takes a new order each frame: the ones that would not be seen are not worth it.
        if (abs(auto.zoom - asked) < asked * 0.002f) return
        asked = auto.zoom
        camera?.cameraControl?.setZoomRatio(auto.zoom)
    }

    private fun look(image: ImageProxy) {
        val now = SystemClock.uptimeMillis()
        if (lastFrame != 0L && now > lastFrame) { val rate = 1000f / (now - lastFrame); fps = if (fps == 0f) rate else fps + (rate - fps) * 0.1f }
        lastFrame = now
        if (paused) return
        frames++

        val plane = image.planes[0]
        val seen = image.cropRect
        val luma = Luma(plane.buffer, plane.rowStride, seen.left, seen.top, seen.width(), seen.height())
        val turn = image.imageInfo.rotationDegrees

        var start = System.nanoTime()
        var read = QrCodes.read(luma, harder = frames % 4 == 0)
        var readMs = since(start)

        val create = config.detector
        if (read == null && create != null && frames % config.detectEvery == 0) {
            val detector = detector ?: create(context).also { detector = it }
            // In turns, the whole picture and its centre, where the same code is twice as big for the model.
            val centred = lookups++ % 2 == 1
            val x = if (centred) luma.width / 4 else 0
            val y = if (centred) luma.height / 4 else 0
            val part = if (centred) luma.part(x, y, luma.width / 2, luma.height / 2) else luma
            start = System.nanoTime()
            val box = detector.detect(part)?.takeIf { it.score >= config.trust }
            detectMs = since(start)
            score = box?.score ?: 0f
            if (box != null) {
                val left = box.left + x; val top = box.top + y; val right = box.right + x; val bottom = box.bottom + y
                // With the place known, a careful look costs little.
                start = System.nanoTime()
                val gap = max(right - left, bottom - top) * 0.25f
                val near = luma.part((left - gap).toInt(), (top - gap).toInt(), (right - left + 2 * gap).toInt(), (bottom - top + 2 * gap).toInt())
                read = QrCodes.read(near, harder = true)?.let { it.moved(near.left - luma.left, near.top - luma.top) }
                readMs += since(start)
                if (read == null) follow(floatArrayOf(left, top, right, top, right, bottom, left, bottom), luma, turn)
            }
        }
        if (read != null) {
            paused = true
            val corners = onScreen(read.corners, luma, turn)
            // The only bitmaps: once per code read, never per frame.
            val raw = image.toBitmap()
            val frame = Bitmap.createBitmap(raw, seen.left, seen.top, seen.width(), seen.height(), Matrix().apply { setRotate(turn.toFloat()) }, true)
            val found = QrCode(read.text, corners, frame, straighten(frame, corners))
            main.post {
                // It was closed meanwhile: nobody is there to resume.
                if (camera == null) { paused = false; return@post }
                // Resumed or paused while this frame was being looked at.
                if (!paused || stopped) return@post
                auto.hold()
                target = Target(corners)
                code = found
            }
        }
        stats = QrStats(
            if (read != null) QrPhase.Read else if (zooming) QrPhase.Zooming else QrPhase.Searching,
            fps, readMs, detectMs, zoom, score, luma.width, luma.height,
        )
    }

    private fun follow(box: FloatArray, luma: Luma, turn: Int) {
        val corners = onScreen(box, luma, turn)
        val across = (0..3).map { corners[it * 2] }
        val down = (0..3).map { corners[it * 2 + 1] }
        val size = max(across.max() - across.min(), down.max() - down.min())
        val reach = (across + down).maxOf { abs(it - 0.5f) }
        main.post {
            if (paused || camera == null) return@post
            target = Target(corners)
            if (config.autoZoom != null) auto.found(size, reach, SystemClock.uptimeMillis())
        }
    }

    private fun since(start: Long) = (System.nanoTime() - start) / 1_000_000f

    private fun QrRead.moved(x: Int, y: Int) = QrRead(text, FloatArray(8) { corners[it] + if (it % 2 == 0) x else y })

    private companion object {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
    }
}

/**
 * From pixels of the sensor to the screen. The view and the analysis share a ViewPort, so the rectangle [seen] is
 * exactly what the preview shows: only its turn is left to undo.
 */
internal fun onScreen(points: FloatArray, seen: Luma, turn: Int) = FloatArray(points.size).also { out ->
    for (i in points.indices step 2) {
        val x = points[i] / seen.width
        val y = points[i + 1] / seen.height
        when (turn) {
            90 -> { out[i] = 1 - y; out[i + 1] = x }
            180 -> { out[i] = 1 - x; out[i + 1] = 1 - y }
            270 -> { out[i] = y; out[i + 1] = 1 - x }
            else -> { out[i] = x; out[i + 1] = y }
        }
    }
}

/** The code seen from the front, with a little of what surrounds it. */
private fun straighten(frame: Bitmap, corners: FloatArray): Bitmap {
    val side = 320f
    val edge = side * 0.07f
    val flat = Matrix().apply {
        setPolyToPoly(
            FloatArray(8) { corners[it] * if (it % 2 == 0) frame.width else frame.height }, 0,
            floatArrayOf(edge, edge, side - edge, edge, side - edge, side - edge, edge, side - edge), 0, 4,
        )
    }
    return Bitmap.createBitmap(side.toInt(), side.toInt(), Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(frame, flat, Paint(Paint.FILTER_BITMAP_FLAG)) }
}
