package com.bluegrain.garageaid

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class VoiceClip(val wav: ByteArray, val localTranscript: Result<String>? = null, val startSample: Long = 0, val endSample: Long = 0, val command: RoutedCommand? = null, val generation: Int? = null)

private sealed interface DecoderEvent {
    data class Begin(val pcm: ByteArray, val generation: Int, val awake: Boolean) : DecoderEvent
    data class Audio(val pcm: ByteArray, val generation: Int) : DecoderEvent
    data class End(val utterance: PendingUtterance, val queuedNanos: Long) : DecoderEvent
}

private data class PendingUtterance(val wav: ByteArray, val start: Long, val end: Long, val generation: Int, val awake: Boolean, val filming: Boolean, val playback: SpeechEchoGuard.Playback?)

internal class VoiceEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onTrigger: () -> Unit,
    private val onClip: (VoiceClip) -> Unit,
    private val onError: (String) -> Unit,
    private val onAudioLevel: (Float) -> Unit = {},
    private val onHypothesis: (String) -> Unit = {},
    private val helperName: String = AssistantName.DEFAULT,
    private val localTranscription: Boolean = false,
    private val onTranscribing: () -> Unit = {},
    private val dialogMode: Boolean = false,
    private val onPcm: (ShortArray, Int, Long) -> Unit = { _, _, _ -> },
    private val onSpeechStart: () -> Unit = {},
    private val microphone: () -> VoiceMicrophone = { AndroidVoiceMicrophone(context) {
        onError("Android muted the microphone. Check microphone access and other apps, then tap Continue")
    } },
) : AutoCloseable {
    private var job: Job? = null
    @Volatile private var audio: VoiceMicrophone? = null
    private val listening = AtomicBoolean(true)
    private val awake = AtomicBoolean(false)
    private val filming = AtomicBoolean(false)
    private val playback = SpeechEchoGuard()
    private data class InputProgress(val phase: VoiceInputPhase, val utteranceEnd: Long? = null)
    private val inputProgress = MutableStateFlow(InputProgress(VoiceInputPhase.STARTING))
    val inputPhase = inputProgress.map { it.phase }.distinctUntilChanged()
    @Volatile var samplePosition: Long = 0; private set
    @Volatile var sampleTimeNanos: Long = 0; private set
    fun setAwake(value: Boolean) { if (awake.getAndSet(value) != value) generation.incrementAndGet() }
    fun filming(value: Boolean) { if (filming.getAndSet(value) != value) generation.incrementAndGet() }
    fun playback(text: String?) { if (text == null) playback.end() else playback.begin(text) }
    private val generation = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    fun invalidatePending() { generation.incrementAndGet() }
    fun accepts(clip: VoiceClip) = clip.generation == null || clip.generation == generation.get()
    fun pause() { listening.set(false) }
    fun resume() { if (!listening.getAndSet(true)) generation.incrementAndGet() }

    suspend fun start() {
        val modelPath = unpackModel(context)
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Allow microphone access" }
        val ready = CompletableDeferred<Unit>()
        // This coroutine owns all native resources, including partial initialization failures.
        job = scope.launch(Dispatchers.IO) {
            var recorder: VoiceMicrophone? = null
            try {
                Model(modelPath).use { model ->
                    ensureActive()
                    Recognizer(model, 16000f, WakePhrases.grammar(helperName)).use { recognizer ->
                        ensureActive()
                        val input = microphone()
                        recorder = input; audio = input
                        ensureActive()
                        input.start()
                        VinDictation.sourceStarted(input)
                        inputProgress.value = InputProgress(VoiceInputPhase.LISTENING)
                        ready.complete(Unit)
                        val ring = PcmRing()
                        val buffer = ShortArray(1600)
                        // Bound queued PCM without blocking the shared microphone/video reader.
                        val clips = Channel<DecoderEvent>(128)
                        fun enqueue(event: DecoderEvent) {
                            check(clips.trySend(event).isSuccess) { "The phone cannot keep up with speech recognition. Restart listening" }
                        }
                        val decoder = launch(Dispatchers.Default) {
                            val recordingControls = RecordingControls(helperName)
                            var decodedGeneration = generation.get()
                            var activeGeneration = -1
                            var speech: StreamingSpeechDecoder? = null
                            try {
                                for (event in clips) {
                                    ensureActive()
                                    when (event) {
                                        is DecoderEvent.Begin -> {
                                            speech?.close(); speech = null
                                            activeGeneration = event.generation
                                            if (event.generation == generation.get() && listening.get()) {
                                                speech = StreamingSpeechDecoder(model, event.awake, helperName)
                                                speech.append(event.pcm)
                                            }
                                        }
                                        is DecoderEvent.Audio -> {
                                            if (event.generation == activeGeneration && event.generation == generation.get() && listening.get()) speech?.append(event.pcm)
                                        }
                                        is DecoderEvent.End -> {
                                            val pending = event.utterance
                                            try {
                                                val current = speech; speech = null
                                                if (current == null) continue
                                                val result = current.use {
                                                    if (pending.generation != activeGeneration || pending.generation != generation.get() || !listening.get()) return@use null
                                                    it.finish()
                                                } ?: continue
                                                if (decodedGeneration != pending.generation) { recordingControls.reset(); decodedGeneration = pending.generation }
                                                val (decoded, constrained) = result
                                                val text = decoded.getOrNull().orEmpty()
                                                if (playback.isEcho(text, pending.playback)) {
                                                    GarageAidRuntime.voiceDiagnostics?.invoke("playback_echo_ignored")
                                                    continue
                                                }
                                                val wakeConfirmed = !pending.awake && WakePhrases.confirm(text, constrained, helperName)
                                                GarageAidRuntime.voiceDiagnostics?.invoke("decoded: $text; wakeConfirmed=$wakeConfirmed; tail_ms=${(android.os.SystemClock.elapsedRealtimeNanos() - event.queuedNanos) / 1_000_000}")
                                                val localCommand = LocalCommandGrammar.confirm(text, constrained, helperName)
                                                val controlText = text
                                                val recordingControl = if (pending.filming) recordingControls.feed(controlText, pending.start, pending.end) else null
                                                val command = if (wakeConfirmed) RoutedCommand(LocalCommand.WAKE, CommandRouter.route(text, false, helperName)?.remainder ?: CommandRouter.normalized(text).substringAfter("wake up").trim()) else recordingControl?.command ?: localCommand ?: CommandRouter.route(text, pending.awake, helperName).takeIf { pending.awake }
                                                val control = command?.command in setOf(LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP)
                                                if (pending.generation == generation.get() && (pending.awake || wakeConfirmed || control)) onClip(VoiceClip(pending.wav, decoded, recordingControl?.start ?: pending.start, pending.end, command, pending.generation))
                                                else if (!pending.awake && pending.generation == generation.get()) onClip(VoiceClip(pending.wav, null, pending.start, pending.end, generation = pending.generation))
                                            } finally {
                                                // An older decoder can finish while the reader is capturing a new utterance.
                                                inputProgress.update {
                                                    if (it.utteranceEnd == pending.end) InputProgress(VoiceInputPhase.LISTENING) else it
                                                }
                                            }
                                        }
                                    }
                                }
                            } finally { speech?.close() }
                        }
                        var audioEpoch = android.os.SystemClock.elapsedRealtimeNanos()
                        var clip: ClipRecorder? = null
                        var clipStart = 0L
                        var clipPlayback: SpeechEchoGuard.Playback? = null
                        var seenGeneration = generation.get()
                        var noise = 100.0
                        var zeroReads = 0
                        var vinMode = false
                        try { while (isActive && !closed.get()) {
                            val read = input.read(buffer)
                            check(read >= 0) { "The microphone is unavailable. Check permissions and tap Continue" }
                            if (read == 0) { if (++zeroReads > 100) error("The microphone stopped sending audio"); continue }
                            zeroReads = 0
                            val offset = samplePosition
                            samplePosition += read
                            input.timestamp()?.let { (frame, nanos) -> audioEpoch = nanos - frame * 1_000_000_000L / 16000 }
                            sampleTimeNanos = audioEpoch + offset * 1_000_000_000L / 16000
                            onPcm(buffer, read, offset)
                            val dictating = VinDictation.offer(buffer, read)
                            if (dictating != vinMode) {
                                generation.incrementAndGet()
                                vinMode = dictating
                                if (dictating) inputProgress.value = InputProgress(VoiceInputPhase.PAUSED)
                            }
                            if (dictating) { ring.clear(); clip = null; continue }
                            val energy = rms(buffer, read)
                            onAudioLevel(if (listening.get()) (energy / 5000.0).coerceIn(0.0, 1.0).toFloat() else 0f)
                            if (!listening.get()) { ring.clear(); clip = null; continue }
                            if (seenGeneration != generation.get()) {
                                seenGeneration = generation.get()
                                recognizer.reset(); ring.clear(); clip = null
                                inputProgress.value = InputProgress(VoiceInputPhase.LISTENING)
                            }
                            val current = clip
                            if (current != null) {
                                val used = minOf(read, 320_000 - current.samplesAfterTrigger)
                                enqueue(DecoderEvent.Audio(pcmBytes(buffer, used), seenGeneration))
                                if (current.append(buffer, read)) {
                                    clip = null
                                    inputProgress.value = InputProgress(VoiceInputPhase.TRANSCRIBING, samplePosition)
                                    enqueue(DecoderEvent.End(PendingUtterance(current.wav(), clipStart, samplePosition, seenGeneration, awake.get(), filming.get(), clipPlayback), android.os.SystemClock.elapsedRealtimeNanos()))
                                    recognizer.reset(); ring.clear()
                                }
                                continue
                            }
                            ring.add(buffer, read)
                            if (dialogMode && awake.get()) {
                                if (energy > maxOf(250.0, noise * 2.5)) {
                                    val preRoll = ring.snapshot()
                                    clipStart = samplePosition - preRoll.size
                                    clipPlayback = playback.snapshot()
                                    clip = ClipRecorder(preRoll, maxOf(250.0, noise * 2.5))
                                    inputProgress.value = InputProgress(VoiceInputPhase.HEARING_AUDIO)
                                    enqueue(DecoderEvent.Begin(pcmBytes(preRoll), seenGeneration, true))
                                    onSpeechStart()
                                } else if (energy < noise * 2) noise = noise * 0.98 + energy * 0.02
                                continue
                            }
                            val ended = recognizer.acceptWaveForm(buffer, read)
                            val text = JSONObject(if (ended) recognizer.result else recognizer.partialResult).optString(if (ended) "text" else "partial")
                            onHypothesis(text)
                            if (WakePhrases.matches(text, helperName)) {
                                val preRoll = ring.snapshot()
                                clipStart = samplePosition - preRoll.size
                                clipPlayback = playback.snapshot()
                                clip = ClipRecorder(preRoll, maxOf(250.0, noise * 2.5))
                                inputProgress.value = InputProgress(VoiceInputPhase.HEARING_AUDIO)
                                enqueue(DecoderEvent.Begin(pcmBytes(preRoll), seenGeneration, awake.get()))
                                onTrigger()
                            } else if (energy < noise * 2 || noise < 100) noise = noise * 0.98 + energy * 0.02
                        } } finally { clips.close(); withContext(NonCancellable) { decoder.cancelAndJoin() } }
                    }
                }
            } catch (e: Exception) {
                ready.completeExceptionally(e)
                if (!closed.get() && e !is CancellationException) onError(e.userMessage("The microphone or English model is unavailable. Tap Continue"))
            } finally {
                val input = recorder
                try { input?.close() } finally { if (input != null) VinDictation.sourceEnded(input) }
                if (audio === input) audio = null
                onAudioLevel(0f)
            }
        }
        ready.await()
    }

    override fun close() {
        closed.set(true); listening.set(false)
        runCatching { audio?.stop() }
        job?.cancel()
        // Stopping unblocks read(); the coroutine releases the recorder and native model.
    }

    companion object {
        private val modelMutex = Mutex()
        suspend fun unpackModel(context: Context): String = modelMutex.withLock {
            withContext(Dispatchers.IO) {
                val name = "vosk-model-small-en-us-0.15"
                val target = File(context.filesDir, name)
                val marker = File(target, ".ready")
                if (!marker.exists()) {
                    target.deleteRecursively()
                    fun copy(path: String, destination: File) {
                        val children = context.assets.list(path).orEmpty()
                        if (children.isEmpty()) {
                            destination.parentFile?.mkdirs()
                            context.assets.open(path).use { input -> destination.outputStream().use { input.copyTo(it) } }
                        } else {
                            destination.mkdirs()
                            children.forEach { copy("$path/$it", File(destination, it)) }
                        }
                    }
                    copy(name, target)
                    marker.writeText("0.15")
                }
                target.absolutePath
            }
        }
    }
}

/** Full-vocabulary decoding shares the loaded model with the wake recognizer. Only triggered PCM is fed. */
internal fun transcribePcm(model: Model, pcm: ByteArray, checkCancellation: () -> Unit = {}): String =
    Recognizer(model, 16000f).use { recognizer ->
        val segments = mutableListOf<String>()
        for (offset in pcm.indices step 3200) {
            checkCancellation()
            val chunk = pcm.copyOfRange(offset, minOf(offset + 3200, pcm.size))
            if (recognizer.acceptWaveForm(chunk, chunk.size)) {
                JSONObject(recognizer.result).optString("text").trim().takeIf { it.isNotEmpty() }?.let(segments::add)
            }
        }
        checkCancellation()
        JSONObject(recognizer.finalResult).optString("text").trim().takeIf { it.isNotEmpty() }?.let(segments::add)
        segments.joinToString(" ").also {
            check(it.isNotBlank()) { "Could not hear your question on the phone. Repeat it or choose OpenAI in settings" }
        }
    }

/** Full-utterance grammar confirmation rejects transient wake hypotheses from look phrases. */
internal fun recognizeGrammar(model: Model, pcm: ByteArray, grammar: String): String = Recognizer(model, 16000f, grammar).use { decoder ->
    val segments = mutableListOf<String>()
    for (offset in pcm.indices step 3200) {
        val chunk = pcm.copyOfRange(offset, minOf(offset + 3200, pcm.size))
        if (decoder.acceptWaveForm(chunk, chunk.size)) segments.add(JSONObject(decoder.result).optString("text"))
    }
    segments.add(JSONObject(decoder.finalResult).optString("text"))
    segments.joinToString(" ")
}
