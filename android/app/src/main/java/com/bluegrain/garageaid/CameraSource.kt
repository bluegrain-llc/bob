package com.bluegrain.garageaid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.util.Size
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
class CameraSource private constructor(
    override val id: String,
    private val provider: ProcessCameraProvider,
    private val analysis: ImageAnalysis,
    private val imageCapture: ImageCapture,
    private val executor: java.util.concurrent.ExecutorService,
    private val orientation: android.view.OrientationEventListener,
    private val removeObserver: () -> Unit,
    private val releaseCamera: () -> Unit,
) : VisualSource {
    override suspend fun capture(): VisualFrame = withContext(Dispatchers.Main) {
        // Still capture runs CameraX's AF/AE/AWB preparation. The first preview
        // frame after opening the camera can have a badly wrong exposure.
        withTimeout(8000) {
            suspendCancellableCoroutine { continuation ->
                imageCapture.takePicture(Dispatchers.Default.asExecutor(), object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val result = runCatching {
                            check(continuation.isActive) { "Capture canceled" }
                            val bitmap = image.toBitmap()
                            var rotated: Bitmap? = null
                            var fitted: Bitmap? = null
                            try {
                                val rotation = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
                                rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, rotation, true)
                                fitted = rotated.fit()
                                PreviewFrame(fitted).jpeg(id)
                            } finally { listOfNotNull(fitted, rotated, bitmap).distinct().forEach { it.recycle() } }
                        }
                        image.close()
                        if (continuation.isActive) continuation.resumeWith(result)
                    }
                    override fun onError(exception: ImageCaptureException) {
                        if (continuation.isActive) continuation.resumeWithException(exception)
                    }
                })
            }
        }
    }
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            removeObserver()
            orientation.disable()
            analysis.clearAnalyzer()
            provider.unbind(analysis, imageCapture)
            executor.shutdown()
        } finally { releaseCamera() }
    }
    companion object {
        suspend fun provider(context: Context): ProcessCameraProvider = suspendCancellableCoroutine { continuation ->
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                try { if (continuation.isActive) continuation.resume(future.get()) }
                catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
            }, ContextCompat.getMainExecutor(context))
        }
        suspend fun cameras(context: Context): List<Pair<String, String>> {
            return provider(context).availableCameraInfos.map { info ->
                val camera = Camera2CameraInfo.from(info)
                val facing = camera.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                val label = when (facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> "Rear camera"
                    CameraCharacteristics.LENS_FACING_FRONT -> "Front camera"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "External camera"
                    else -> "Camera"
                }
                "camera:${camera.cameraId}" to "$label (${camera.cameraId})"
            }
        }
        suspend fun open(context: Context, owner: LifecycleOwner, id: String, onFrame: (Bitmap) -> Unit, onLost: () -> Unit): CameraSource {
            val release = CameraAccess.acquireWhenReady()
            try {
                val provider = provider(context)
                val info = provider.availableCameraInfos.firstOrNull { "camera:${Camera2CameraInfo.from(it).cameraId}" == id }
                    ?: error("The selected camera is unavailable. Connect it and tap Continue")
                val selector = CameraSelector.Builder().addCameraFilter { infos -> infos.filter { it == info } }.build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                val imageCapture = ImageCapture.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .build()
                val executor = Executors.newSingleThreadExecutor()
                var lastFrame = 0L
                analysis.setAnalyzer(executor) { proxy ->
                    try {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastFrame >= 150) {
                            lastFrame = now
                            val padded = proxy.toBitmap()
                            val rotation = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
                            val bitmap = Bitmap.createBitmap(padded, 0, 0, padded.width, padded.height, rotation, true).fit()
                            onFrame(bitmap)
                        }
                    } catch (_: Exception) { onLost() }
                    finally { proxy.close() }
                }
                var observerCleanup: (() -> Unit)? = null
                try {
                    val camera = provider.bindToLifecycle(owner, selector, analysis, imageCapture)
                    val state = camera.cameraInfo.cameraState
                    val observer = androidx.lifecycle.Observer<androidx.camera.core.CameraState> { if (it.error != null) onLost() }
                    observerCleanup = { state.removeObserver(observer) }
                    state.observe(owner, observer)
                    val orientation = object : android.view.OrientationEventListener(context) {
                        override fun onOrientationChanged(degrees: Int) {
                            if (degrees == ORIENTATION_UNKNOWN) return
                            analysis.targetRotation = when (degrees) {
                                in 45..134 -> android.view.Surface.ROTATION_270
                                in 135..224 -> android.view.Surface.ROTATION_180
                                in 225..314 -> android.view.Surface.ROTATION_90
                                else -> android.view.Surface.ROTATION_0
                            }
                            imageCapture.targetRotation = analysis.targetRotation
                        }
                    }
                    if (orientation.canDetectOrientation()) orientation.enable()
                    return CameraSource(id, provider, analysis, imageCapture, executor, orientation, observerCleanup, release)
                } catch (e: Exception) { observerCleanup?.invoke(); analysis.clearAnalyzer(); provider.unbind(analysis, imageCapture); executor.shutdown(); throw e }
            } catch (e: Throwable) { release(); throw e }
        }
    }
}
