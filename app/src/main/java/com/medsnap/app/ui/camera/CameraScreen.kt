@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.medsnap.app.ui.camera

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
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.medsnap.app.R
import com.medsnap.app.ui.components.MsBtnShape
import com.medsnap.app.ai.image.ImageQuality
import com.medsnap.app.data.prefs.SettingsStore
import com.medsnap.app.ui.theme.FlagColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject

data class FrameQuality(val blurry: Boolean = false, val glare: Boolean = false)

@HiltViewModel
class CameraViewModel @Inject constructor(private val settings: SettingsStore) : ViewModel() {
    val oneMedicine: StateFlow<Boolean> = settings.settings.map { it.oneMedicineMode }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val _quality = MutableStateFlow(FrameQuality())
    val quality: StateFlow<FrameQuality> = _quality
    private var lastCheck = 0L

    fun toggleOneMedicine() { viewModelScope.launch { settings.setOneMedicineMode(!oneMedicine.value) } }

    /** Samples the Y plane on a coarse grid twice a second for blur and glare warnings. */
    fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastCheck < 500) return
        lastCheck = now
        val plane = image.planes[0]
        val buf = plane.buffer
        val w = 160
        val h = 120
        val lum = IntArray(w * h)
        val sx = image.width / w.toFloat()
        val sy = image.height / h.toFloat()
        for (y in 0 until h) for (x in 0 until w) {
            val idx = (y * sy).toInt() * plane.rowStride + (x * sx).toInt() * plane.pixelStride
            lum[y * w + x] = if (idx < buf.limit()) buf.get(idx).toInt() and 0xFF else 0
        }
        _quality.value = FrameQuality(
            blurry = ImageQuality.laplacianVariance(lum, w, h) < PREVIEW_BLUR_MIN,
            glare = ImageQuality.hasGlare(lum),
        )
    }

    companion object {
        const val PREVIEW_BLUR_MIN = 25.0
    }
}

private fun saveCapture(context: Context, image: ImageProxy): String {
    val rotation = image.imageInfo.rotationDegrees
    var bmp = image.toBitmap()
    image.close()
    if (rotation != 0) {
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
    return saveScanBitmap(context, bmp)
}

private fun saveScanBitmap(context: Context, bmp: Bitmap): String {
    val dir = File(context.filesDir, "scans").apply { mkdirs() }
    val file = File(dir, "scan_${System.currentTimeMillis()}.jpg")
    file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    bmp.recycle()
    return file.absolutePath
}

/** Copies a gallery photo into the scans folder, upright and at most [MAX_GALLERY_SIDE] px on its long side. */
private fun saveFromGallery(context: Context, uri: Uri): String {
    val cr = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_GALLERY_SIDE) sample *= 2
    var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        ?: error("Cannot read image")
    val orientation = runCatching {
        cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
    val rotation = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (rotation != 0f) {
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
        if (rotated !== bmp) bmp.recycle()
        bmp = rotated
    }
    return saveScanBitmap(context, bmp)
}

private const val MAX_GALLERY_SIDE = 4096

@Composable
fun CameraScreen(onCaptured: (String) -> Unit, onBack: () -> Unit, vm: CameraViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }

    // Scan a photo that is already on the phone instead of taking one. No storage permission is needed.
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var importFailed by remember { mutableStateOf(false) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            importing = true
            importFailed = false
            scope.launch {
                val path = withContext(Dispatchers.IO) { runCatching { saveFromGallery(ctx, uri) }.getOrNull() }
                importing = false
                if (path != null) onCaptured(path) else importFailed = true
            }
        }
    }
    val pickFromGallery = { if (!importing) gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) CameraContent(vm, onCaptured, pickFromGallery) else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.camera_permission), color = Color.White)
                Button(shape = MsBtnShape, onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.grant)) }
                OutlinedButton(shape = MsBtnShape, onClick = pickFromGallery) {
                    Icon(Icons.Outlined.PhotoLibrary, null, tint = Color.White)
                    Text(stringResource(R.string.gallery), color = Color.White, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        if (importing) CircularProgressIndicator(Modifier.align(Alignment.Center))
        if (importFailed) Text(
            stringResource(R.string.gallery_failed), color = Color.Black,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 140.dp).background(FlagColors.yellow).padding(horizontal = 12.dp, vertical = 6.dp),
        )
        IconButton(onClick = onBack, modifier = Modifier.padding(8.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
        }
    }
}

@Composable
private fun CameraContent(vm: CameraViewModel, onCaptured: (String) -> Unit, onGallery: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val quality by vm.quality.collectAsStateWithLifecycle()
    val oneMedicine by vm.oneMedicine.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val imageCapture = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
    }
    val worker = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(worker) { proxy -> try { vm.analyze(proxy) } finally { proxy.close() } }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis)
            } catch (e: Exception) {
                error = true
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            runCatching { future.get().unbindAll() }
            worker.shutdown()
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        // Frame guide
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width * 0.86f
            val h = size.height * 0.55f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.85f),
                topLeft = Offset((size.width - w) / 2, (size.height - h) / 2.4f),
                size = Size(w, h),
                cornerRadius = CornerRadius(24f, 24f),
                style = Stroke(width = 4f),
            )
        }
        Column(Modifier.align(Alignment.TopCenter).padding(top = 64.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.camera_guide), color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = 0.45f)).padding(8.dp))
            if (quality.glare) Warning(stringResource(R.string.warn_glare))
            if (quality.blurry) Warning(stringResource(R.string.warn_blur))
            if (error) Warning(stringResource(R.string.camera_error))
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = oneMedicine, onClick = vm::toggleOneMedicine, label = { Text(stringResource(R.string.one_medicine_mode), color = Color.White) })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onGallery, modifier = Modifier.size(56.dp).background(Color.White.copy(alpha = 0.18f), CircleShape)) {
                        Icon(Icons.Outlined.PhotoLibrary, stringResource(R.string.gallery), tint = Color.White)
                    }
                }
                Surface(
                    onClick = {
                        if (!busy) {
                        busy = true
                        imageCapture.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                val path = runCatching { saveCapture(ctx, image) }.getOrNull()
                                ContextCompat.getMainExecutor(ctx).execute {
                                    busy = false
                                    if (path != null) onCaptured(path) else error = true
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                ContextCompat.getMainExecutor(ctx).execute { busy = false; error = true }
                            }
                        })
                        }
                    },
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier.padding(top = 8.dp).size(84.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (busy) CircularProgressIndicator() else Text(stringResource(R.string.shutter), style = MaterialTheme.typography.labelLarge, color = Color.Black)
                    }
                }
                Box(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Warning(text: String) {
    Text(text, color = Color.Black, modifier = Modifier.background(FlagColors.yellow).padding(horizontal = 12.dp, vertical = 6.dp))
}
