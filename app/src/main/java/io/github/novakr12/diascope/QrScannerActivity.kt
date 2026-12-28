package io.github.novakr12.diascope

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.FormatException
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val FRAME_WAIT = 150L

class QrScannerActivity : ComponentActivity() {
    private lateinit var hint: TextView
    private lateinit var previewView: PreviewView
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val reader = QRCodeReader()
    private val handled = AtomicBoolean(false)
    private var lastFrame = 0L
    private var pixels = ByteArray(0)

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else hint.setText(R.string.camera_denied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_qr_scanner)
        hint = findViewById(R.id.scannerHint)
        previewView = findViewById(R.id.previewView)
        findViewById<View>(R.id.btnCancelScan).setOnClickListener { finish() }
        applyInsets()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    private fun applyInsets() {
        val bar = findViewById<View>(R.id.scannerBottomBar)
        val left = bar.paddingLeft
        val right = bar.paddingRight
        val bottom = bar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(bar) { view, all ->
            val kinds = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val bars = all.getInsets(kinds)
            view.updatePadding(left = left + bars.left, right = right + bars.right, bottom = bottom + bars.bottom)
            all
        }
    }

    private fun startCamera() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            hint.setText(R.string.camera_unavailable)
            return
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = try {
                future.get()
            } catch (_: Exception) {
                hint.setText(R.string.camera_unavailable)
                return@addListener
            }
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(cameraExecutor, ::analyze)
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) {
                hint.setText(R.string.camera_unavailable)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(image: ImageProxy) {
        try {
            val text = scan(image) ?: return
            deliver(text)
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun scan(image: ImageProxy): String? {
        if (handled.get()) return null
        val now = System.currentTimeMillis()
        if (now - lastFrame < FRAME_WAIT) return null
        lastFrame = now
        val source = source(image) ?: return null
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: NotFoundException) {
            null
        } catch (_: ChecksumException) {
            null
        } catch (_: FormatException) {
            null
        } finally {
            reader.reset()
        }
    }

    private fun source(image: ImageProxy): PlanarYUVLuminanceSource? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val length = buffer.remaining()
        if (pixels.size < length) pixels = ByteArray(length)
        buffer.get(pixels, 0, length)
        return PlanarYUVLuminanceSource(
            pixels,
            plane.rowStride,
            image.height,
            0,
            0,
            image.width,
            image.height,
            false,
        )
    }

    private fun deliver(text: String) {
        if (parseScannedAddress(text) == null) return
        if (!handled.compareAndSet(false, true)) return
        runOnUiThread {
            setResult(RESULT_OK, Intent().putExtra(EXTRA_QR_RESULT, text))
            finish()
        }
    }

    companion object {
        const val EXTRA_QR_RESULT = "qr_result"
    }
}
