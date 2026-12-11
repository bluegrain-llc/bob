package com.bluegrain.garageaid

import android.content.Context
import android.media.*
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.ImageAnalysis
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** CameraX or UVC supplies a codec surface; microphone PCM comes exclusively from VoiceEngine. */
@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
class VideoRecorder(private val context: Context, private val owner: LifecycleOwner, private val library: LocalLibrary,
    private val sourceId: String, private val session: String?, private val scope: CoroutineScope,
    private val limitSeconds: Int, private val limitMiB: Int, private val onLimit: () -> Unit) {
    private val item = LibraryDatabase.Media().apply {
        id = UUID.randomUUID().toString(); type = "video"; label = "Video"; created = System.currentTimeMillis(); source = sourceId; this.session = this@VideoRecorder.session
    }
    internal val activityId get() = item.id
    private var activityOwner: Boolean? = null

    internal fun reportRecording(assistant: Boolean) {
        if (!context.usesPhoneActivities()) return
        activityOwner = assistant
        reportActivity(ActivityPhase.RECORDING)
    }

    internal fun reportSaving() = reportActivity(ActivityPhase.SAVING)

    private fun reportActivity(phase: ActivityPhase) {
        val assistant = activityOwner ?: return
        PhoneActivities.report(context, library.accountKey, PhoneActivity.VIDEO, item.id, phase, assistant)
        if (phase.terminal) activityOwner = null
    }
    private val dir = File(library.root, item.id)
    private val encodingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pcmFile = File(dir, "microphone.pcm")
    private var pcm: FileOutputStream? = null
    private val rawVideo = File(dir, "video.mp4")
    private var codec: MediaCodec? = null
    private var preview: Preview? = null
    private var viewfinder: ImageAnalysis? = null
    private var viewfinderExecutor: java.util.concurrent.ExecutorService? = null
    /** Optional local viewfinder. Frames belong to the callback only until it returns. */
    var onPreview: ((Bitmap) -> Unit)? = null
    private var usb: UsbCameraSource? = null
    private var inputSurface: android.view.Surface? = null
    private var drain: Deferred<Unit>? = null
    private var startNano = 0L
    private var startBootNano = 0L
    @Volatile private var firstVideoUs: Long? = null
    @Volatile private var audioStartNano = 0L
    private var writtenSamples = 0L
    private var firstSample: Long? = null
    private var mutedFrom: Long? = null
    private val limitReached = AtomicBoolean(false)
    @Volatile private var captureFailed = false
    private var accepting = false
    private var timer: Job? = null
    private var orientationHint = 0
    private var releaseCamera: (() -> Unit)? = null

    suspend fun start() {
        check(TaskReadiness.storage(context, GarageAidPreferences(context)).ready) { "Check recording space before starting video" }
        library.beginWrite(item.id)
        try {
            check(supportsVideo(sourceId)) { "This source does not support video recording" }
            // Refuse a device without AAC rather than silently producing a silent movie.
            val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, 64000)
            }
            check(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(audioFormat) != null) { "This device does not support video with AAC audio" }
            item.path = File(dir, "clean.mp4").absolutePath; library.index.save(item)
            if (sourceId.startsWith("usb:")) {
                val camera = UsbCameraSource.open(context, sourceId, onFrame = onPreview) {
                    captureFailed = true
                    if (limitReached.compareAndSet(false, true)) scope.launch { onLimit() }
                }
                usb = camera
                val surface = prepareEncoder(camera.width, camera.height)
                camera.addSurface(surface)
                withTimeout(8000) {
                    while (firstVideoUs == null) {
                        if (drain?.isCompleted == true) drain?.await()
                        delay(20)
                    }
                }
            } else {
                releaseCamera = CameraAccess.acquireWhenReady()
                val provider = CameraSource.provider(context)
                val info = provider.availableCameraInfos.firstOrNull { "camera:${Camera2CameraInfo.from(it).cameraId}" == sourceId }
                    ?: error("The selected camera is unavailable")
                val selector = CameraSelector.Builder().addCameraFilter { it.filter { candidate -> candidate == info } }.build()
                val useCase = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER)).build()).build()
                orientationHint = info.getSensorRotationDegrees(useCase.targetRotation)
                preview = useCase
                val ready = CompletableDeferred<Unit>()
                useCase.setSurfaceProvider { request ->
                    if (ready.isCompleted) { request.willNotProvideSurface(); return@setSurfaceProvider }
                    try {
                        val size = request.resolution
                        check(size.width.toLong() * size.height <= 1280L * 720) { "The camera does not support 720p recording" }
                        val surface = prepareEncoder(size.width, size.height)
                        provideInputSurface(surface) { released ->
                            request.provideSurface(surface, ContextCompat.getMainExecutor(context)) { released() }
                        }
                        ready.complete(Unit)
                    } catch (e: Exception) { request.willNotProvideSurface(); ready.completeExceptionally(e) }
                }
                val analysis = onPreview?.let { receive ->
                    ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).setResolutionStrategy(ResolutionStrategy(Size(640, 360), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                        .build().also { frames ->
                            viewfinder = frames
                            val executor = java.util.concurrent.Executors.newSingleThreadExecutor().also { viewfinderExecutor = it }
                            var lastFrame = 0L
                            frames.setAnalyzer(executor) { image ->
                                try {
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    if (now - lastFrame >= 100) {
                                        lastFrame = now
                                        val bitmap = image.toBitmap()
                                        var rotated: Bitmap? = null
                                        try {
                                            rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                                                Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }, true)
                                            receive(rotated)
                                        } finally { listOfNotNull(rotated, bitmap).distinct().forEach { it.recycle() } }
                                    }
                                } catch (_: Exception) {
                                    captureFailed = true
                                    if (limitReached.compareAndSet(false, true)) scope.launch { onLimit() }
                                } finally { image.close() }
                            }
                        }
                }
                provider.bindToLifecycle(owner, selector, *listOfNotNull(useCase, analysis).toTypedArray())
                withTimeout(10_000) { ready.await() }
            }
            timer = scope.launch { delay(limitSeconds * 1000L); if (limitReached.compareAndSet(false, true)) onLimit() }
        } catch (e: Exception) { GarageAidRuntime.voiceDiagnostics?.invoke("video failed: ${e.message}"); abort(); throw e }
    }
    internal fun prepareEncoder(width: Int, height: Int): android.view.Surface {
        item.width = width; item.height = height; library.index.save(item)
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec = encoder
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000); setInteger(MediaFormat.KEY_FRAME_RATE, 30); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface().also { inputSurface = it }
        startNano = System.nanoTime()
        startBootNano = android.os.SystemClock.elapsedRealtimeNanos()
        pcm = FileOutputStream(pcmFile); accepting = true
        encoder.start()
        drain = encodingScope.async { val context = currentCoroutineContext(); drainVideo(encoder) { context.ensureActive() } }
        return surface
    }
    internal fun provideInputSurface(surface: android.view.Surface, provide: (() -> Unit) -> Unit) {
        val released = AtomicBoolean(false)
        provide { if (released.compareAndSet(false, true)) surface.release() }
        // CameraX owns release timing after accepting the surface; failed handoff remains ours.
        if (inputSurface === surface) inputSurface = null
    }
    @Synchronized fun append(samples: ShortArray, length: Int, offset: Long, sampleTimeNanos: Long) {
        if (!accepting) return
        if (firstSample == null) { firstSample = offset; audioStartNano = sampleTimeNanos }
        val used = minOf(length.toLong(), limitSeconds * 16000L - writtenSamples).coerceAtLeast(0).toInt()
        try { pcm?.write(pcmBytes(samples, used)); writtenSamples += used }
        catch (_: Exception) { captureFailed = true; accepting = false; if (limitReached.compareAndSet(false, true)) scope.launch { onLimit() } }
        if (writtenSamples >= limitSeconds * 16000L && limitReached.compareAndSet(false, true)) scope.launch { onLimit() }
        if (rawVideo.length() + pcmFile.length() > limitMiB * 1024L * 1024L && limitReached.compareAndSet(false, true)) scope.launch { onLimit() }
        // Preserve headroom for finalization if another app consumes the volume.
        if (writtenSamples % 16000L < used && dir.usableSpace < rawVideo.length() + pcmFile.length() + RecordingSpace.RESERVE && limitReached.compareAndSet(false, true)) scope.launch { onLimit() }
    }
    private fun drainVideo(encoder: MediaCodec, checkCancellation: () -> Unit) {
        val mux = MediaMuxer(rawVideo.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val buffer = MediaCodec.BufferInfo(); var track = -1; var started = false
        try {
            while (true) {
                val index = encoder.dequeueOutputBuffer(buffer, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(encoder.outputFormat); mux.setOrientationHint(orientationHint); mux.start(); started = true
                } else if (index >= 0) {
                    if (buffer.size > 0 && buffer.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(started)
                        if (firstVideoUs == null) firstVideoUs = buffer.presentationTimeUs
                        // Camera timestamps are monotonic. Keep their elapsed spacing intact.
                        val frameBootUs = bootVideoTime(buffer.presentationTimeUs)
                        val epochUs = minOf(bootVideoTime(firstVideoUs!!), audioStartNano.takeIf { it > 0 }?.div(1000) ?: frameBootUs)
                        if (frameBootUs - epochUs <= limitSeconds * 1_000_000L) {
                            buffer.presentationTimeUs -= firstVideoUs!!
                            mux.writeSampleData(track, encoder.getOutputBuffer(index)!!, buffer)
                        }
                    }
                    val end = buffer.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(index, false)
                    if (end) break
                }
                checkCancellation()
            }
        } finally { try { if (started) mux.stop() } finally { mux.release() } }
    }
    suspend fun finish(controlStartSample: Long? = null): LibraryDatabase.Media {
        reportSaving()
        timer?.cancel()
        try {
            synchronized(this) {
                accepting = false
                if (controlStartSample != null) mutedFrom = ControlAudioCleanup.startSample(controlStartSample, firstSample ?: controlStartSample)
                try { pcm?.fd?.sync() } finally { pcm?.close(); pcm = null }
                File(dir, "cleanup.json").writeText(org.json.JSONObject().put("mute_from", mutedFrom).put("samples", writtenSamples).toString())
            }
            usb?.close(); usb = null
            codec?.signalEndOfInputStream()
            withTimeout(10_000) { drain?.await() }
            closeViewfinder()
            preview?.let { CameraSource.provider(context).unbind(it) }; preview = null
            codec?.stop(); codec?.release(); codec = null
            inputSurface?.release(); inputSurface = null
            check(!captureFailed) { "Could not record camera or microphone input. The video was not saved" }
            check(writtenSamples > 0 && rawVideo.length() > 0) { "Could not record video with audio" }
            withContext(Dispatchers.IO) {
                val audio = File(dir, "clean.m4a")
                encodeAudio(audio)
                muxClean(rawVideo, audio, File(item.path))
                java.io.RandomAccessFile(item.path, "rw").use { it.fd.sync() }
            }
            item.mutedFrom = mutedFrom ?: -1
            item.durationMs = writtenSamples * 1000 / 16000
            check(File(item.path).length() > 0) { "Could not save the cleaned video" }
            check(File(item.path).length() <= limitMiB * 1024L * 1024L) { "Video exceeded the size limit" }
            item.status = "ready"; library.index.save(item); LibraryDocumentsProvider.notify(context)
            reportActivity(ActivityPhase.SAVED)
            listOf(rawVideo, pcmFile, File(dir, "clean.m4a"), File(dir, "cleanup.json")).forEach { it.delete() }
            return item
        } catch (e: Exception) {
            reportActivity(ActivityPhase.FAILED)
            GarageAidRuntime.voiceDiagnostics?.invoke("video failed: ${e.message}")
            abort()
            throw e
        }
        finally { releaseCamera?.invoke(); releaseCamera = null; encodingScope.cancel(); library.endWrite(item.id) }
    }
    internal fun encodeAudio(target: File, encoder: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)) {
        var mux: MediaMuxer? = null
        var started = false
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            }
            val output = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = output
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); encoder.start()
            pcmFile.inputStream().use { input ->
                val info = MediaCodec.BufferInfo(); var inputEnded = false; var outputEnded = false; var offset = 0L; var track = -1
                while (!outputEnded) {
                    if (!inputEnded) {
                        val index = encoder.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = encoder.getInputBuffer(index)!!; buffer.clear()
                            val bytes = ByteArray(minOf(buffer.remaining(), 8192).let { it - it % 2 })
                            val read = input.read(bytes)
                            if (read < 0) { encoder.queueInputBuffer(index, 0, 0, offset * 1_000_000 / 16000, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnded = true }
                            else {
                                check(read % 2 == 0) { "Corrupt audio recording" }
                                val shorts = ShortArray(read / 2); ByteBuffer.wrap(bytes, 0, read).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                                ControlAudioCleanup.mute(shorts, offset, mutedFrom)
                                buffer.put(pcmBytes(shorts)); encoder.queueInputBuffer(index, 0, read, offset * 1_000_000 / 16000, 0); offset += shorts.size
                            }
                        }
                    }
                    val index = encoder.dequeueOutputBuffer(info, 10_000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = output.addTrack(encoder.outputFormat); output.start(); started = true }
                    else if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { check(started); output.writeSampleData(track, encoder.getOutputBuffer(index)!!, info) }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(index, false)
                    }
                }
            }
        } finally {
            try { runCatching { encoder.stop() }; encoder.release() }
            finally { mux?.let { try { if (started) it.stop() } finally { it.release() } } }
        }
    }
    private fun bootVideoTime(timestampUs: Long): Long {
        // Validate the epoch once at the first frame, then retain the same conversion.
        val first = firstVideoUs ?: timestampUs
        val firstMonoDistance = kotlin.math.abs(first - startNano / 1000)
        val firstBootDistance = kotlin.math.abs(first - startBootNano / 1000)
        check(minOf(firstMonoDistance, firstBootDistance) < 5_000_000) { "Unknown camera timestamps" }
        return timestampUs + if (firstMonoDistance < firstBootDistance) (startBootNano - startNano) / 1000 else 0
    }
    private fun muxClean(video: File, audio: File, target: File) {
        val mux = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val sources = listOf(video, audio).map { file -> MediaExtractor().apply { setDataSource(file.absolutePath); selectTrack(0) } }
        var started = false
        try {
            val tracks = sources.map { mux.addTrack(it.getTrackFormat(0)) }
            mux.setOrientationHint(orientationHint); mux.start(); started = true
            val buffer = ByteBuffer.allocate(2 * 1024 * 1024); val info = MediaCodec.BufferInfo()
            val videoEpochUs = bootVideoTime(checkNotNull(firstVideoUs))
            val audioEpochUs = audioStartNano / 1000
            check(kotlin.math.abs(audioEpochUs - videoEpochUs) < 5_000_000) { "The camera does not support audio synchronization" }
            val epochUs = minOf(videoEpochUs, audioEpochUs)
            val audioDelayUs = audioEpochUs - epochUs
            val videoDelayUs = videoEpochUs - epochUs
            while (true) {
                val next = sources.indices.filter { sources[it].sampleTime >= 0 }.minByOrNull { sources[it].sampleTime + if (it == 1) audioDelayUs else videoDelayUs } ?: break
                val extractor = sources[next]; buffer.clear(); val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime + if (next == 1) audioDelayUs else videoDelayUs, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                mux.writeSampleData(tracks[next], buffer, info); extractor.advance()
            }
        } finally { try { if (started) mux.stop() } finally { mux.release(); sources.forEach { it.release() } } }
    }
    suspend fun abort() {
        reportActivity(ActivityPhase.INTERRUPTED)
        try {
            timer?.cancel(); synchronized(this) { accepting = false; runCatching { pcm?.close() }; pcm = null }
            usb?.close(); usb = null
            runCatching { codec?.signalEndOfInputStream() }
            withContext(NonCancellable) {
                runCatching { withTimeout(3000) { drain?.await() } }
                drain?.cancelAndJoin()
                preview?.let { runCatching { CameraSource.provider(context).unbind(it) } }
                closeViewfinder()
            }
            preview = null; runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null
            inputSurface?.release(); inputSurface = null
            item.status = "failed"; library.index.save(item); dir.deleteRecursively()
        } finally { releaseCamera?.invoke(); releaseCamera = null; encodingScope.cancel(); library.endWrite(item.id) }
    }
    private suspend fun closeViewfinder() {
        viewfinder?.let { frames -> frames.clearAnalyzer(); CameraSource.provider(context).unbind(frames) }
        viewfinder = null
        viewfinderExecutor?.shutdown(); viewfinderExecutor = null
    }
}
