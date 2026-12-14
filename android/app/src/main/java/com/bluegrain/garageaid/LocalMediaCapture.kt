package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicBoolean

/** Touch capture owns its camera and microphone locally; it never creates an assistant turn. */
internal class LocalMediaCapture(
    private val context: Context, private val owner: LifecycleOwner, private val prefs: GarageAidPreferences,
    private val saved: (LibraryDatabase.Media) -> Boolean,
) {
    companion object { private val foregroundCapture = Mutex() }
    private var ownsCapture = false
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Main.immediate)
    private val account = prefs.accountKey
    private val revision = prefs.cameraRevision
    val camera = prefs.source
    private val library = LocalLibrary(context, prefs, account)
    private var source: VisualSource? = null
    private var recorder: VideoRecorder? = null
    private var microphone: AndroidVoiceMicrophone? = null
    private var audio: Job? = null
    @Volatile private var closed = false
    @Volatile private var acceptingFrames = false
    private var lastSuccessfulUse = 0L
    private val queuedFrame = AtomicBoolean(false)
    private var lastFrame = 0L
    private var lastUse = 0L
    var preview by mutableStateOf<Bitmap?>(null); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var recording by mutableStateOf(false); private set
    var savingVideo by mutableStateOf(false); private set
    var startedAt by mutableLongStateOf(0L); private set
    var message by mutableStateOf("Opening camera…"); private set
    var error by mutableStateOf(false); private set

    private fun verify() {
        check(prefs.accountKey == account && prefs.cameraRevision == revision) { "Camera or account changed. Reopen the camera to continue." }
    }
    suspend fun start() {
        try {
            foregroundCapture.lock(); ownsCapture = true
            verify()
            check(supportsVideo(camera)) { "Choose a connected camera in Change shared camera." }
            val state = GarageAidRuntime.state.value
            check(state.activity == InteractionActivity.IDLE) { "Finish the current action, then reopen the camera." }
            if (state.running) {
                // Free the microphone/camera without routing touch actions through speech or AI.
                prefs.wanted = false
                context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.STOP))
                withTimeout(15_000) { GarageAidRuntime.state.first { !it.running } }
            }
            openPreview()
        } catch (e: Exception) { currentCoroutineContext().ensureActive(); fail(e) }
    }
    private suspend fun openPreview() {
        verify()
        ready = false; acceptingFrames = true
        source = if (camera.startsWith("usb:")) UsbCameraSource.open(context, camera, onFrame = ::frame) { lost() }
        else CameraSource.open(context, owner, camera, onFrame = { bitmap -> try { frame(bitmap) } finally { bitmap.recycle() } }) { lost() }
        withTimeout(10_000) { while (!ready) delay(50) }
        message = "Ready"
    }
    private fun frame(bitmap: Bitmap) {
        if (closed || !acceptingFrames || !queuedFrame.compareAndSet(false, true)) return
        val copy = try { bitmap.copy(Bitmap.Config.ARGB_8888, false) } catch (e: Throwable) { queuedFrame.set(false); throw e }
        scope.launch {
            queuedFrame.set(false)
            if (closed || !acceptingFrames || prefs.accountKey != account || prefs.cameraRevision != revision) { copy.recycle(); return@launch }
            val now = SystemClock.elapsedRealtime()
            if (now - lastUse >= 1000) {
                prefs.cameraUsedIfCurrent(camera, revision)
                lastUse = now
            }
            lastFrame = now
            lastSuccessfulUse = System.currentTimeMillis()
            preview = copy // Compose may still be rendering the previous frame; let GC retire it.
            ready = true
        }
    }
    private fun lost() { scope.launch { acceptingFrames = false; ready = false; source?.close(); source = null; finishVideo(); error = true; message = "Camera disconnected. Reconnect it and reopen the camera." } }
    private fun fail(e: Exception) { error = true; message = e.userMessage("Could not capture media. Check access and reopen the camera.") }

    fun takePhoto() {
        if (!ready || busy || recording || closed) return
        busy = true; error = false
        scope.launch {
            try {
                verify()
                message = "Saving photo…"
                val frame = checkNotNull(source).capture()
                lastSuccessfulUse = System.currentTimeMillis()
                prefs.cameraUsedIfCurrent(camera, revision, lastSuccessfulUse)
                // Once accepted, a save finishes even if the screen is closed or rotated.
                withContext(NonCancellable) {
                    val item = withContext(Dispatchers.IO) { library.savePhoto(frame, null) }
                    message = if (saved(item)) "Photo attached to chat" else "Photo saved on this phone"
                }
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); fail(e) }
            finally { busy = false }
        }
    }
    fun startVideo() {
        if (!ready || busy || recording || closed) return
        busy = true; error = false
        scope.launch {
            var next: VideoRecorder? = null
            try {
                verify()
                message = "Starting recording…"
                source?.close(); source = null; ready = false; preview = null
                next = VideoRecorder(context, owner, library, camera, null, scope, prefs.recordingSeconds, prefs.recordingMiB) { stopVideo() }
                next.onPreview = ::frame
                acceptingFrames = true
                next.start()
                recorder = next
                val mic = AndroidVoiceMicrophone(context) { scope.launch { stopVideo(); error = true; message = "Microphone unavailable. Check Android microphone access before recording again." } }
                microphone = mic
                mic.start()
                prefs.pinRecordingCamera(camera)
                recording = true; startedAt = SystemClock.elapsedRealtime()
                runCatching {
                    val session = prefs.selectedDialog
                    if (prefs.recoveries().any { it.task == RecoveryTask.STORAGE && it.session == session && !it.reviewed }) {
                        prefs.reviewRecoveries(RecoveryTask.STORAGE, session)
                    }
                }
                next.reportRecording(assistant = false)
                message = "Recording video with audio"
                audio = scope.launch(Dispatchers.IO) {
                    val samples = ShortArray(1600)
                    var offset = 0L
                    try {
                        while (isActive) {
                            val count = mic.read(samples)
                            if (!isActive) break
                            check(count > 0) { "Could not read microphone audio" }
                            val timestamp = mic.timestamp()
                            val sampleTime = timestamp?.let { it.second + (offset - it.first) * 1_000_000_000L / 16000 }
                                ?: (SystemClock.elapsedRealtimeNanos() - count * 1_000_000_000L / 16000)
                            next.append(samples, count, offset, sampleTime)
                            offset += count
                        }
                    } catch (e: Exception) {
                        if (isActive) withContext(Dispatchers.Main) { stopVideo(); error = true; message = e.userMessage("Microphone disconnected. Reopen the camera to record again.") }
                    }
                }
                scope.launch {
                    while (recording) {
                        delay(1000)
                        if (SystemClock.elapsedRealtime() - lastFrame > 5000) { lost(); break }
                    }
                }
            } catch (e: Exception) {
                withContext(NonCancellable) {
                    stopMicrophone()
                    acceptingFrames = false; ready = false
                    next?.abort(); recorder = null; prefs.pinRecordingCamera(null)
                }
                currentCoroutineContext().ensureActive(); fail(e)
            } finally { busy = false }
        }
    }
    fun stopVideo() {
        if (!recording || busy || closed) return
        busy = true
        scope.launch {
            try {
                finishVideo()
                if (!closed && !error) {
                    val confirmation = message
                    openPreview()
                    message = confirmation
                }
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); fail(e) }
            finally { busy = false }
        }
    }
    private suspend fun stopMicrophone() {
        audio?.cancel()
        microphone?.stop()
        audio?.join(); audio = null
        microphone?.close(); microphone = null
    }
    private suspend fun finishVideo() = withContext(NonCancellable) {
        val current = recorder ?: return@withContext
        acceptingFrames = false
        recorder = null; recording = false; ready = false
        savingVideo = true
        current.reportSaving()
        message = "Saving video…"
        try {
            stopMicrophone()
            val item = current.finish()
            if (lastSuccessfulUse > 0) prefs.cameraUsedIfCurrent(camera, revision, lastSuccessfulUse)
            message = if (saved(item)) "Video saved and attached to chat" else "Video saved on this phone"
        } catch (e: Exception) { fail(e) }
        finally { savingVideo = false; prefs.pinRecordingCamera(null); preview = null }
    }
    suspend fun close() = withContext(NonCancellable) {
        closed = true; acceptingFrames = false
        try {
            job.cancelAndJoin()
            finishVideo()
            source?.close(); source = null
            if (lastSuccessfulUse > 0) prefs.cameraUsedIfCurrent(camera, revision, lastSuccessfulUse)
            ready = false; preview = null
        } finally {
            try { library.close() }
            finally { if (ownsCapture) { ownsCapture = false; foregroundCapture.unlock() } }
        }
    }
}
