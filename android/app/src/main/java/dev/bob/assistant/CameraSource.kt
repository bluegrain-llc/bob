package dev.bob.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.util.Size
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
class CameraSource private constructor(
    override val id: String,
    private val provider: ProcessCameraProvider,
    private val analysis: ImageAnalysis,
    private val executor: java.util.concurrent.ExecutorService,
    private val latest: AtomicReference<PreviewFrame?>,
    private val orientation: android.view.OrientationEventListener,
) : VisualSource {
    override suspend fun capture(): VisualFrame {
        val frame = latest.get() ?: error("Камера ещё не передала изображение")
        return withContext(Dispatchers.Default) { frame.jpeg(id) }
    }
    override fun close() {
        orientation.disable()
        analysis.clearAnalyzer()
        provider.unbind(analysis)
        executor.shutdown()
        latest.set(null)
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
                    CameraCharacteristics.LENS_FACING_BACK -> "Задняя камера"
                    CameraCharacteristics.LENS_FACING_FRONT -> "Передняя камера"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "Внешняя камера"
                    else -> "Камера"
                }
                "camera:${camera.cameraId}" to "$label (${camera.cameraId})"
            }
        }
        suspend fun open(context: Context, owner: LifecycleOwner, id: String, onFrame: (Bitmap) -> Unit, onLost: () -> Unit): CameraSource {
            val provider = provider(context)
            val info = provider.availableCameraInfos.firstOrNull { "camera:${Camera2CameraInfo.from(it).cameraId}" == id }
                ?: error("Выбранная камера недоступна. Подключите её и нажмите «Продолжить»")
            val selector = CameraSelector.Builder().addCameraFilter { infos -> infos.filter { it == info } }.build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            val latest = AtomicReference<PreviewFrame?>(null)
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
                        latest.set(PreviewFrame(bitmap))
                        onFrame(bitmap)
                    }
                } catch (_: Exception) { onLost() }
                finally { proxy.close() }
            }
            try {
                val camera = provider.bindToLifecycle(owner, selector, analysis)
                camera.cameraInfo.cameraState.observe(owner) { if (it.error != null) onLost() }
                val orientation = object : android.view.OrientationEventListener(context) {
                    override fun onOrientationChanged(degrees: Int) {
                        if (degrees == ORIENTATION_UNKNOWN) return
                        analysis.targetRotation = when (degrees) {
                            in 45..134 -> android.view.Surface.ROTATION_270
                            in 135..224 -> android.view.Surface.ROTATION_180
                            in 225..314 -> android.view.Surface.ROTATION_90
                            else -> android.view.Surface.ROTATION_0
                        }
                    }
                }
                if (orientation.canDetectOrientation()) orientation.enable()
                return CameraSource(id, provider, analysis, executor, latest, orientation)
            } catch (e: Exception) { analysis.clearAnalyzer(); executor.shutdown(); throw e }
        }
    }
}
