package com.bluegrain.garageaid

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class VinCamera(
    private val context: Context, private val owner: LifecycleOwner, private val prefs: GarageAidPreferences,
    private val preview: (Bitmap) -> Unit, private val guidance: (String) -> Unit, private val detected: (String) -> Unit,
    private val failure: (String) -> Unit,
) : AutoCloseable {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + job)
    private val closed = AtomicBoolean(false)
    private val processing = AtomicBoolean(false)
    private val queued = AtomicBoolean(false)
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var source: VisualSource? = null
    private var lastFrame = 0L
    private var lastSuccessful = 0L
    private var stability = VinStability()
    private val account = prefs.accountKey
    private val revision = prefs.cameraRevision
    private val camera = prefs.source

    suspend fun start() {
        check(supportsVideo(camera)) { "Choose a connected camera in Shared camera, or enter the VIN manually." }
        val opened = if (camera.startsWith("usb:")) UsbCameraSource.open(context, camera, onFrame = ::frame, onLost = { failed("USB camera disconnected. Reconnect it and try again.") })
        else CameraSource.open(context, owner, camera, onFrame = { bitmap -> try { frame(bitmap) } finally { bitmap.recycle() } }, onLost = { failed("Camera unavailable. Check access and try again.") })
        if (closed.get()) opened.close() else source = opened
        if (closed.get()) return
        lastSuccessful = android.os.SystemClock.elapsedRealtime()
        scope.launch {
            while (isActive) {
                delay(1000)
                if (prefs.accountKey != account || prefs.cameraRevision != revision) { failed("Camera or account changed. Start a new scan with the current selection."); break }
                if (android.os.SystemClock.elapsedRealtime() - lastSuccessful > 15_000) { failed("No camera frames received. Check the camera or enter the VIN manually."); break }
            }
        }
    }
    private fun frame(bitmap: Bitmap) {
        if (closed.get()) return
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(this) { if (now - lastFrame < 250) return; lastFrame = now }
        // USB buffers belong to the transport; copy before its callback returns.
        if (!queued.compareAndSet(false, true)) return
        val image = try { bitmap.copy(Bitmap.Config.ARGB_8888, false) } catch (e: Throwable) { queued.set(false); throw e }
        scope.launch {
            queued.set(false)
            if (closed.get() || prefs.accountKey != account || !prefs.cameraUsedIfCurrent(camera, revision)) { image.recycle(); return@launch }
            lastSuccessful = now
            preview(image) // Compose owns this preview; never recycle it while rendering.
            if (!processing.compareAndSet(false, true)) return@launch
            val region = VinCrop.region(image.width, image.height)
            val crop = Bitmap.createBitmap(image, region.left, region.top, region.width, region.height)
            try {
                val quality = imageQuality(crop)
                val result = withTimeout(8000) { suspendCancellableCoroutine<com.google.mlkit.vision.text.Text> { continuation ->
                    // Task completion owns the crop even when the screen is cancelled.
                    recognizer.process(InputImage.fromBitmap(crop, 0))
                        .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                        .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
                        .addOnCompleteListener { crop.recycle() }
                } }
                if (closed.get() || prefs.accountKey != account || prefs.cameraRevision != revision) return@launch
                val lines = result.textBlocks.flatMap { it.lines }.map { it.text }
                val found = stability.observe(lines, quality == null, now)
                guidance(quality ?: when {
                    VinText.candidates(lines).size > 1 -> "More than one marking found. Frame only the VIN."
                    VinText.candidates(lines).any { !VinText.valid(it) } -> "Uncertain characters. Move closer and review the marking."
                    lines.isEmpty() -> "Place the full VIN inside the frame. Move closer and hold steady."
                    else -> "Reading the VIN. Hold steady; keep all 17 characters in view."
                })
                if (found != null) { detected(found); close() }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                failed(e.userMessage("Text recognition is unavailable. Try again or enter the VIN manually."))
            } finally { processing.set(false) }
        }
    }
    private fun failed(message: String) { scope.launch { failure(message); close() } }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { source?.close() } finally { source = null; job.cancel(); recognizer.close() }
    }
}

/** Image hints are measurements of the framed region, not an OCR confidence claim. */
internal fun imageQuality(bitmap: Bitmap): String? {
    var sum = 0L; var bright = 0; var count = 0; var differences = 0L
    fun light(pixel: Int): Int = ((pixel shr 16 and 255) * 299 + (pixel shr 8 and 255) * 587 + (pixel and 255) * 114) / 1000
    val step = maxOf(1, bitmap.width / 160)
    for (y in 0 until bitmap.height step step) for (x in 0 until bitmap.width - step step step) {
        val value = light(bitmap.getPixel(x, y)); sum += value; if (value > 245) bright++; count++
        differences += kotlin.math.abs(value - light(bitmap.getPixel(x + step, y)))
    }
    if (count == 0) return "Move closer to the VIN."
    return when {
        sum / count < 45 -> "Too dark. Add light without shining it into the camera."
        bright.toDouble() / count > 0.65 && differences.toDouble() / count < 3 -> "Bright reflection or glare. Change the angle."
        differences.toDouble() / count < 3 -> "Not enough detail. Focus on the VIN and hold steady."
        else -> null
    }
}
