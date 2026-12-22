package org.kryptopass.android.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.kryptopass.android.R
import org.kryptopass.android.security.ScreenCapturePreferences
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import zxingcpp.BarcodeReader

/**
 * Local QR capture backed by zxing-cpp (native) over CameraX frames.
 * Screen capture follows the same explicit privacy preference as the rest of the app.
 */
class InvitationQrActivity : ComponentActivity() {
    private lateinit var analysisExecutor: ExecutorService
    private val delivered = AtomicBoolean(false)
    private val reader = BarcodeReader(
        BarcodeReader.Options(
            formats = setOf(BarcodeReader.Format.QR_CODE),
            tryRotate = true,
            tryInvert = false,
            tryDownscale = true,
            maxNumberOfSymbols = 1,
        ),
    )

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Log.i(TAG, "camera permission result granted=$granted")
        // Without a camera the code can still be typed.
        if (granted) startCamera() else finishWith(ScanResult.EnterCode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapturePreferences.applyToWindow(this, window)
        super.onCreate(savedInstanceState)
        analysisExecutor = Executors.newSingleThreadExecutor()
        val previewView = PreviewView(this).apply {
            id = PREVIEW_ID
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val prompt = TextView(this).apply {
            text = intent.getStringExtra(EXTRA_PROMPT).orEmpty()
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 24)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(prompt, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(action(R.string.pair_enter_code, ScanResult.EnterCode))
            addView(action(R.string.pair_show_mine, ScanResult.ShowMine))
        }
        ViewCompat.setOnApplyWindowInsetsListener(actions) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, 0, bars.right, bars.bottom + 48)
            insets
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(previewView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(actions, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        })
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun action(label: Int, result: ScanResult) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        setText(label)
        isAllCaps = false
        setTextColor(Color.WHITE)
        setShadowLayer(6f, 0f, 0f, Color.BLACK)
        textSize = 16f
        setOnClickListener { if (delivered.compareAndSet(false, true)) finishWith(result) }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = runCatching { providerFuture.get() }.getOrElse {
                Log.w(TAG, "camera provider unavailable", it)
                finishWith(null)
                return@addListener
            }
            val previewView = findViewById<PreviewView>(PREVIEW_ID)
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                android.util.Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor) { image ->
                image.use {
                    if (delivered.get()) return@use
                    val text = runCatching { reader.read(it) }
                        .onFailure { error -> Log.w(TAG, "frame decode failed", error) }
                        .getOrNull()
                        ?.firstOrNull { result -> result.error == null && !result.text.isNullOrEmpty() }
                        ?.text
                    if (text != null && delivered.compareAndSet(false, true)) {
                        Log.i(TAG, "qr decoded in ${reader.lastReadTime} ms, ${it.width}x${it.height}, length=${text.length}")
                        runOnUiThread { finishWith(ScanResult.Code(text)) }
                    }
                }
            }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                Log.i(TAG, "camera bound")
            }.onFailure {
                Log.w(TAG, "camera bind failed", it)
                finishWith(null)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun finishWith(result: ScanResult?) {
        if (isFinishing) return
        when (result) {
            null -> setResult(RESULT_CANCELED)
            is ScanResult.Code -> setResult(RESULT_OK, Intent().putExtra(EXTRA_CONTENTS, result.text))
            ScanResult.EnterCode -> setResult(RESULT_ENTER_CODE)
            ScanResult.ShowMine -> setResult(RESULT_SHOW_MINE)
        }
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }

    /** What the person did in the scanner. */
    sealed interface ScanResult {
        data class Code(val text: String) : ScanResult {
            override fun toString(): String = "Code([redacted])"
        }
        data object EnterCode : ScanResult
        data object ShowMine : ScanResult
    }

    /** Launch with a prompt; yields null when cancelled. */
    class Scan : ActivityResultContract<String, ScanResult?>() {
        override fun createIntent(context: Context, input: String): Intent =
            Intent(context, InvitationQrActivity::class.java).putExtra(EXTRA_PROMPT, input)

        override fun parseResult(resultCode: Int, intent: Intent?): ScanResult? = when (resultCode) {
            Activity.RESULT_OK -> intent?.getStringExtra(EXTRA_CONTENTS)?.let(ScanResult::Code)
            RESULT_ENTER_CODE -> ScanResult.EnterCode
            RESULT_SHOW_MINE -> ScanResult.ShowMine
            else -> null
        }
    }

    companion object {
        private const val RESULT_ENTER_CODE = Activity.RESULT_FIRST_USER
        private const val RESULT_SHOW_MINE = Activity.RESULT_FIRST_USER + 1
        private const val TAG = "KpQrScan"
        private const val EXTRA_PROMPT = "org.kryptopass.android.qr.PROMPT"
        private const val EXTRA_CONTENTS = "org.kryptopass.android.qr.CONTENTS"
        private const val PREVIEW_ID = 0x51520001

        /** Renders [text] as a black-on-white QR bitmap of [size] pixels. */
        fun encode(text: String, size: Int): android.graphics.Bitmap {
            val matrix = QRCodeWriter().encode(
                text, BarcodeFormat.QR_CODE, size, size,
                mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 2),
            )
            val pixels = IntArray(matrix.width * matrix.height) { index ->
                if (matrix.get(index % matrix.width, index / matrix.width)) Color.BLACK else Color.WHITE
            }
            return android.graphics.Bitmap.createBitmap(pixels, matrix.width, matrix.height, android.graphics.Bitmap.Config.ARGB_8888)
        }
    }
}
