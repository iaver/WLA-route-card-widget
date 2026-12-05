package app.routecardwidget.ui

import android.annotation.SuppressLint
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.routecardwidget.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * QR decoding for the token scanner, free of Android types so it can be unit-tested.
 * Home Assistant's "Create token" dialog can show the new token as a QR code
 * ("Generate QR code"): the bare token, error correction Q, HA's logo on top.
 */
object QrDecoder {
    private val HINTS: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    /** The text of a QR code in an 8-bit greyscale frame, or null if there is none. */
    fun decode(luminance: ByteArray, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        return try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), HINTS).text
        } catch (_: ReaderException) {
            null
        }
    }

    /**
     * The token in a scanned text, or null when it is anything else (a URL, a Wi-Fi
     * code, …). Only the token is ever taken from a QR code: never a server address,
     * so a planted code can't send the saved token somewhere else.
     */
    fun tokenFrom(text: String): String? = text.trim().takeIf(::isTokenShaped)
}

/**
 * Full-screen camera view that reads the access token from a QR code.
 *
 * Kept tight: the camera runs only while this dialog is open and stops the moment
 * a token is read; frames are decoded in memory on the device and never stored or
 * sent; the window is FLAG_SECURE (no screenshots, recordings or recent-apps
 * thumbnail of a picture that contains the token); the token goes straight back
 * to the form, not into an Intent, a file or the clipboard.
 */
@Composable
fun QrTokenScanner(onToken: (String) -> Unit, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val currentOnToken by rememberUpdatedState(onToken)
        var wrongCode by remember { mutableStateOf(false) }
        var cameraFailed by remember { mutableStateOf(false) }
        val previewView = remember {
            // TextureView-backed, so the preview is part of the secure window.
            PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        }

        DisposableEffect(lifecycleOwner) {
            val analyzerThread = Executors.newSingleThreadExecutor()
            val done = AtomicBoolean(false)
            val main = ContextCompat.getMainExecutor(context)
            val future = ProcessCameraProvider.getInstance(context)
            var provider: ProcessCameraProvider? = null
            future.addListener({
                val p = runCatching { future.get() }.getOrNull()
                if (p == null) {
                    cameraFailed = true
                    return@addListener
                }
                provider = p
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
                analysis.setAnalyzer(analyzerThread) { image ->
                    image.use {
                        if (done.get()) return@use
                        val text = QrDecoder.decode(it.luminance(), it.width, it.height) ?: return@use
                        val token = QrDecoder.tokenFrom(text)
                        if (token != null && done.compareAndSet(false, true)) {
                            main.execute {
                                p.unbindAll() // camera off before anything else happens
                                currentOnToken(token)
                            }
                        } else if (token == null) {
                            main.execute { wrongCode = true }
                        }
                    }
                }
                val selector = when {
                    p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> null
                }
                try {
                    if (selector == null) throw IllegalStateException("no camera")
                    p.unbindAll()
                    p.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                } catch (_: Exception) {
                    cameraFailed = true
                }
            }, main)
            onDispose {
                done.set(true)
                provider?.unbindAll()
                analyzerThread.shutdown()
            }
        }

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (!cameraFailed) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                Box(
                    Modifier.align(Alignment.Center).size(260.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(16.dp)),
                )
            }
            Column(
                Modifier.fillMaxWidth().align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(if (cameraFailed) R.string.scan_camera_failed else R.string.scan_hint),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (wrongCode && !cameraFailed) {
                    Text(stringResource(R.string.scan_not_token), color = Color(0xFFFFB4AB), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
            ) { Text(stringResource(android.R.string.cancel), textAlign = TextAlign.Center) }
        }
    }
}

/** The Y (brightness) plane of a camera frame as a tight width×height array. */
@SuppressLint("UnsafeOptInUsageError")
private fun ImageProxy.luminance(): ByteArray {
    val plane = planes[0]
    val buffer = plane.buffer.duplicate().apply { rewind() }
    val rowStride = plane.rowStride
    val out = ByteArray(width * height)
    if (rowStride == width && buffer.remaining() >= out.size) {
        buffer.get(out)
    } else {
        for (row in 0 until height) {
            buffer.position(row * rowStride)
            buffer.get(out, row * width, width)
        }
    }
    return out
}
