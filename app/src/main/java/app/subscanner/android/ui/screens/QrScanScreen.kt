package app.subscanner.android.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.subscanner.android.core.QrImageDecoder
import app.subscanner.android.ui.components.CloseIcon
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen QR scanner (CameraX preview + ZXing decode of the Y plane).
 * Fires [onResult] exactly once with the decoded text; the caller feeds it
 * into ScanManager.importRawText, so QR import shares the paste/file
 * auto-detection pipeline. Camera permission is requested on entry.
 */
@Composable
fun QrScanScreen(
    onResult: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        permissionDenied = !granted
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // Single delivery gate shared by camera and gallery: whichever decodes
    // first wins, the other can never fire onResult a second time.
    val delivered = remember { AtomicBoolean(false) }
    // Set on dispose; the async camera-provider listener and any in-flight
    // gallery decode check it before binding/delivering, so leaving the
    // screen cannot resurrect the camera or deliver into a dead screen.
    val disposed = remember { AtomicBoolean(false) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val cameraProviderRef = remember {
        java.util.concurrent.atomic.AtomicReference<ProcessCameraProvider?>(null)
    }
    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            // Leaving the scanner must release the camera now, not at
            // lifecycle destroy; otherwise analysis keeps running into a
            // shut-down executor.
            runCatching { cameraProviderRef.get()?.unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    // Gallery QR: Photo Picker needs no storage permission; the decoded
    // text goes through the exact same onResult/import path as camera QR.
    var galleryError by remember { mutableStateOf(false) }
    var galleryBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        galleryError = false
        galleryBusy = true
        scope.launch {
            val text = withContext(Dispatchers.IO) { decodeQrFromGallery(context, uri) }
            galleryBusy = false
            when {
                text != null && !disposed.get() &&
                    delivered.compareAndSet(false, true) -> onResult(text)
                text == null && !delivered.get() -> galleryError = true
                else -> Unit // camera already delivered, or screen is gone
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasPermission) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener(
                        {
                            // The screen may already be gone by the time the
                            // provider resolves; binding then would resurrect
                            // the camera into a shut-down executor.
                            if (disposed.get()) return@addListener
                            val cameraProvider = runCatching { cameraProviderFuture.get() }.getOrNull()
                                ?: return@addListener
                            if (disposed.get()) return@addListener
                            cameraProviderRef.set(cameraProvider)
                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { useCase ->
                                    useCase.setAnalyzer(analysisExecutor) { imageProxy ->
                                        val text = try {
                                            decodeQr(imageProxy)
                                        } catch (_: Throwable) {
                                            null
                                        } finally {
                                            // Always close, even when decode throws:
                                            // an unclosed proxy stalls analysis.
                                            runCatching { imageProxy.close() }
                                        }
                                        if (text != null && !disposed.get() &&
                                            delivered.compareAndSet(false, true)
                                        ) {
                                            previewView.post {
                                                if (!disposed.get()) onResult(text)
                                            }
                                        }
                                    }
                                }
                            runCatching {
                                cameraProvider.unbindAll()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analysis,
                                )
                            }
                            // Disposed while binding: release immediately.
                            if (disposed.get()) {
                                runCatching { cameraProvider.unbindAll() }
                            }
                        },
                        ContextCompat.getMainExecutor(ctx),
                    )
                    previewView
                },
            )

            // Scan frame
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(240.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .border(2.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
            )
            Text(
                text = s.qrScanHint,
                fontFamily = VazirmatnFontFamily,
                color = Color.White,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 24.dp),
            )
        } else if (permissionDenied) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = s.cameraPermissionDenied,
                    fontFamily = VazirmatnFontFamily,
                    color = Color.White,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.accent)
                        .clickable { permissionLauncher.launch(Manifest.permission.CAMERA) }
                        .padding(horizontal = 22.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = s.cameraPermissionBtn,
                        fontFamily = VazirmatnFontFamily,
                        color = c.accentInk,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Gallery picker (always available, camera permission or not)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (galleryError) {
                Text(
                    text = s.qrGalleryNoCode,
                    fontFamily = VazirmatnFontFamily,
                    color = Color(0xFFFF8A80),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(c.accent)
                    .clickable(enabled = !galleryBusy) {
                        galleryLauncher.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    }
                    .padding(horizontal = 22.dp, vertical = 11.dp),
            ) {
                Text(
                    text = if (galleryBusy) s.qrGalleryDecoding else s.qrFromGalleryBtn,
                    fontFamily = VazirmatnFontFamily,
                    color = c.accentInk,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Top bar: title + close (always available, permission or not)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = s.scanQrTitle,
                fontFamily = VazirmatnFontFamily,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(12.dp))
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.16f))
                    .clickable { onClose() },
                contentAlignment = Alignment.Center,
            ) {
                CloseIcon(color = Color.White, size = 17.dp)
            }
        }
    }
}

/** Decodes one camera frame's luminance plane as a QR code, or null. */
private fun decodeQr(imageProxy: ImageProxy): String? {
    val plane = imageProxy.planes.firstOrNull() ?: return null
    val width = imageProxy.width
    val height = imageProxy.height
    if (width <= 0 || height <= 0) return null
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val data = ByteArray(width * height)
    if (pixelStride == 1 && rowStride == width) {
        buffer.rewind()
        buffer.get(data, 0, minOf(data.size, buffer.remaining()))
    } else {
        // Strided plane: copy row by row, honoring pixelStride.
        val row = ByteArray(rowStride)
        for (y in 0 until height) {
            buffer.position(y * rowStride)
            buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
            if (pixelStride == 1) {
                System.arraycopy(row, 0, data, y * width, width)
            } else {
                for (x in 0 until width) {
                    data[y * width + x] = row[x * pixelStride]
                }
            }
        }
    }
    val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }
    return runCatching { reader.decode(bitmap).text }.getOrNull()?.trim()?.ifEmpty { null }
}

/**
 * Loads a gallery image (downscaled, EXIF orientation applied) and decodes
 * a QR code from it, or null when the image has none / cannot be read.
 */
private fun decodeQrFromGallery(context: Context, uri: Uri): String? {
    val bitmap = loadDownscaledBitmap(context, uri) ?: return null
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val text = QrImageDecoder.decode(pixels, bitmap.width, bitmap.height)
    if (!bitmap.isRecycled) bitmap.recycle()
    return text
}

private fun loadDownscaledBitmap(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    var bitmap = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: return null
    // Apply EXIF orientation (screenshots/photos may be stored rotated).
    val orientation = runCatching {
        resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
            )
        }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        else -> return bitmap
    }
    val rotated = runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrNull() ?: return bitmap
    if (rotated !== bitmap && !bitmap.isRecycled) bitmap.recycle()
    bitmap = rotated
    return bitmap
}
