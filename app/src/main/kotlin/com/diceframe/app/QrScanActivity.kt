package com.diceframe.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Zero-GMS offline QR scanner powered by CameraX + ZXing core.
 *
 * Design guarantees:
 * - Decodes QR_CODE only (no accidental barcode hits).
 * - Atomic single-shot lock prevents duplicate reads of one-time pairing codes.
 * - Includes an album picker via Android Photo Picker (`PickVisualMedia`) that
 *   works even when the user denies Camera permission (critical for group-chat
 *   invite screenshots).
 */
class QrScanActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var permissionBox: LinearLayout
    private lateinit var permissionHint: TextView
    private lateinit var grantButton: Button
    private lateinit var reticleView: View
    private lateinit var hintText: TextView
    private lateinit var errorText: TextView
    private lateinit var albumButton: TextView
    private lateinit var closeButton: TextView

    private val delivered = AtomicBoolean(false)
    private val analysisExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diceframe-qr-analyzer").apply { isDaemon = true }
    }
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diceframe-qr-album").apply { isDaemon = true }
    }
    private var cameraProvider: ProcessCameraProvider? = null
    private var autoAskedCamera = false

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showCameraPreview()
            startCamera()
        } else {
            showPermissionFallback()
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            decodeFromAlbumUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: "扫描二维码"
        val hint = intent.getStringExtra(EXTRA_HINT)?.takeIf { it.isNotBlank() }
            ?: "对准设备配对码、联机邀请码或 P2P 房间码"

        buildLayout(title, hint)
        applyInsets()

        if (hasCameraPermission()) {
            showCameraPreview()
            startCamera()
        } else {
            showPermissionFallback()
            if (!autoAskedCamera) {
                autoAskedCamera = true
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    override fun onDestroy() {
        runCatching { cameraProvider?.unbindAll() }
        analysisExecutor.shutdownNow()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildLayout(title: String, hint: String) {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        rootContainer.addView(previewView)

        permissionBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        permissionHint = TextView(this).apply {
            text = "需要相机权限以扫描二维码；你也可以直接点击下方「从相册识别」读取截图。"
            textSize = 14f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        }
        permissionBox.addView(permissionHint)

        grantButton = Button(this).apply {
            text = "允许使用相机"
            setOnClickListener {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }
        permissionBox.addView(grantButton)
        rootContainer.addView(permissionBox)

        // Centered gilded reticle (matches DiceFrame aesthetic)
        reticleView = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(2), Color.parseColor("#D4AF37"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(248), dp(248), Gravity.CENTER).apply {
                bottomMargin = dp(48)
            }
        }
        rootContainer.addView(reticleView)

        // Bottom caption & album picker column
        val bottomOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(16), dp(24), dp(28))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            )
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        bottomOverlay.addView(titleView)

        hintText = TextView(this).apply {
            text = hint
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        bottomOverlay.addView(hintText)

        errorText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#FCA5A5"))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(2), 0, dp(8))
        }
        bottomOverlay.addView(errorText)

        albumButton = TextView(this).apply {
            text = "从相册识别二维码"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#991E293B"))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.parseColor("#88D4AF37"))
            }
            setPadding(dp(22), dp(11), dp(22), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(10)
            }
            setOnClickListener { openAlbumPicker() }
        }
        bottomOverlay.addView(albumButton)
        rootContainer.addView(bottomOverlay)

        closeButton = TextView(this).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#990F172A"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(16)
                marginEnd = dp(16)
            }
            setOnClickListener {
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
        }
        rootContainer.addView(closeButton)

        setContentView(rootContainer)
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun showCameraPreview() {
        permissionBox.visibility = View.GONE
        previewView.visibility = View.VISIBLE
        reticleView.visibility = View.VISIBLE
    }

    private fun showPermissionFallback() {
        previewView.visibility = View.INVISIBLE
        reticleView.visibility = View.GONE
        permissionBox.visibility = View.VISIBLE
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener(
            {
                val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val reader = createQrReader()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(analysisExecutor) { image ->
                            analyzeFrame(image, reader)
                        }
                    }

                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                }.onFailure {
                    runOnUiThread {
                        showError("无法启动后置摄像头，请尝试使用「从相册识别」")
                    }
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun analyzeFrame(image: ImageProxy, reader: MultiFormatReader) {
        try {
            if (delivered.get()) return
            val yPlane = image.planes.firstOrNull() ?: return
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return

            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)

            val source = PlanarYUVLuminanceSource(
                bytes,
                rowStride,
                height,
                0,
                0,
                width,
                height,
                false,
            )
            val decoded = decodeWithFallback(reader, source)
            if (!decoded.isNullOrBlank()) {
                deliverScanResult(decoded, fromAlbum = false)
            }
        } catch (_: Throwable) {
            // Normal on frames with no QR code
        } finally {
            image.close()
        }
    }

    private fun openAlbumPicker() {
        if (delivered.get()) return
        hideError()
        runCatching {
            pickImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }.onFailure {
            showError("无法打开系统相册")
        }
    }

    private fun decodeFromAlbumUri(uri: Uri) {
        hideError()
        albumButton.isEnabled = false
        albumButton.text = "正在识别图片…"
        ioExecutor.execute {
            val decoded = runCatching {
                val bitmap = decodeDownsampledBitmap(uri, maxSidePx = 1600)
                    ?: return@runCatching null
                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
                    decodeWithFallback(createQrReader(), source)
                } finally {
                    bitmap.recycle()
                }
            }.getOrNull()

            runOnUiThread {
                albumButton.isEnabled = true
                albumButton.text = "从相册识别二维码"
                if (!decoded.isNullOrBlank()) {
                    deliverScanResult(decoded, fromAlbum = true)
                } else {
                    showError("未在图片中识别到二维码，请确认截图清晰完整")
                }
            }
        }
    }

    private fun decodeDownsampledBitmap(uri: Uri, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        val origMax = max(bounds.outWidth, bounds.outHeight)
        if (origMax <= 0) return null

        var sampleSize = 1
        while (origMax / sampleSize > maxSidePx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, opts)
        }
    }

    private fun createQrReader(): MultiFormatReader {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
            put(DecodeHintType.TRY_HARDER, true)
            put(DecodeHintType.CHARACTER_SET, "UTF-8")
        }
        return MultiFormatReader().apply { setHints(hints) }
    }

    private fun decodeWithFallback(
        reader: MultiFormatReader,
        source: com.google.zxing.LuminanceSource,
    ): String? {
        val hybrid = runCatching {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull()
        reader.reset()
        if (!hybrid.isNullOrBlank()) return hybrid

        val global = runCatching {
            reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
        }.getOrNull()
        reader.reset()
        return global
    }

    private fun deliverScanResult(rawText: String, fromAlbum: Boolean) {
        if (!delivered.compareAndSet(false, true)) return
        runOnUiThread {
            // Subtle crisp confirmation rumble
            runCatching { HapticsManager(this, HostPrefs(this)).playEvent("submit") }
            val resultIntent = Intent().apply {
                putExtra(EXTRA_RESULT_RAW, rawText)
                putExtra(EXTRA_RESULT_FROM_ALBUM, fromAlbum)
            }
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        }
    }

    private fun showError(msg: String) {
        errorText.text = msg
        errorText.visibility = View.VISIBLE
    }

    private fun hideError() {
        errorText.visibility = View.GONE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_TITLE = "qr_title"
        const val EXTRA_HINT = "qr_hint"
        const val EXTRA_RESULT_RAW = "qr_result_raw"
        const val EXTRA_RESULT_FROM_ALBUM = "qr_result_from_album"
    }
}
