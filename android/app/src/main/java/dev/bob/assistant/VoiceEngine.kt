package dev.bob.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class VoiceClip(val wav: ByteArray, val localTranscript: Result<String>? = null, val startSample: Long = 0, val endSample: Long = 0, val command: RoutedCommand? = null)

private sealed interface DecoderEvent {
    data class Begin(val pcm: ByteArray, val generation: Int, val awake: Boolean) : DecoderEvent
    data class Audio(val pcm: ByteArray, val generation: Int) : DecoderEvent
    data class End(val utterance: PendingUtterance, val queuedNanos: Long) : DecoderEvent
}

private data class PendingUtterance(val wav: ByteArray, val start: Long, val end: Long, val generation: Int, val awake: Boolean, val filming: Boolean, val conversational: Boolean)

class VoiceEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onTrigger: () -> Unit,
    private val onClip: (VoiceClip) -> Unit,
    private val onError: (String) -> Unit,
    private val onAudioLevel: (Float) -> Unit = {},
    private val onHypothesis: (String) -> Unit = {},
    private val localTranscription: Boolean = false,
    private val onTranscribing: () -> Unit = {},
    private val dialogMode: Boolean = false,
    private val onPcm: (ShortArray, Int, Long) -> Unit = { _, _, _ -> },
) : AutoCloseable {
    private var job: Job? = null
    @Volatile private var audio: AudioRecord? = null
    private val listening = AtomicBoolean(true)
    private val awake = AtomicBoolean(false)
    private val controlsOnly = AtomicBoolean(false)
    private val filming = AtomicBoolean(false)
    @Volatile var samplePosition: Long = 0; private set
    @Volatile var sampleTimeNanos: Long = 0; private set
    fun setAwake(value: Boolean) { awake.set(value); generation.incrementAndGet() }
    fun controlsOnly(value: Boolean) { controlsOnly.set(value); generation.incrementAndGet() }
    fun filming(value: Boolean) { filming.set(value); generation.incrementAndGet() }
    private val generation = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    fun pause() { listening.set(false) }
    fun resume() { generation.incrementAndGet(); listening.set(true) }

    suspend fun start() {
        val modelPath = unpackModel(context)
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Разрешите доступ к микрофону" }
        val ready = CompletableDeferred<Unit>()
        // This coroutine owns all native resources, including partial initialization failures.
        job = scope.launch(Dispatchers.IO) {
            var recorder: AudioRecord? = null
            var callback: AudioManager.AudioRecordingCallback? = null
            try {
                Model(modelPath).use { model ->
                    ensureActive()
                    Recognizer(model, 16000f, WakePhrases.GRAMMAR).use { recognizer ->
                        ensureActive()
                        val minBuffer = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                        check(minBuffer > 0) { "Микрофон не поддерживает запись 16 кГц" }
                        val input = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                            .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                            .setBufferSizeInBytes(maxOf(minBuffer * 2, 64000)).build()
                        recorder = input
                        audio = input
                        ensureActive()
                        check(input.state == AudioRecord.STATE_INITIALIZED) { "Не удалось открыть микрофон" }
                        callback = object : AudioManager.AudioRecordingCallback() {
                            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                                if (!closed.get() && configs.orEmpty().any { it.clientAudioSessionId == input.audioSessionId && it.isClientSilenced }) {
                                    onError("Android отключил звук микрофона. Проверьте доступ к микрофону и другие приложения, затем нажмите «Продолжить»")
                                }
                            }
                        }.also { input.registerAudioRecordingCallback(ContextCompat.getMainExecutor(context), it) }
                        input.startRecording()
                        check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Микрофон занят другим приложением" }
                        ready.complete(Unit)
                        val ring = PcmRing()
                        val buffer = ShortArray(1600)
                        // Bound queued PCM without blocking the shared microphone/video reader.
                        val clips = Channel<DecoderEvent>(128)
                        fun enqueue(event: DecoderEvent) {
                            check(clips.trySend(event).isSuccess) { "Телефон не успевает распознавать команды. Повторите запуск" }
                        }
                        val decoder = launch(Dispatchers.Default) {
                            val recordingControls = RecordingControls()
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
                                                speech = StreamingSpeechDecoder(model, event.awake)
                                                speech.append(event.pcm)
                                            }
                                        }
                                        is DecoderEvent.Audio -> {
                                            if (event.generation == activeGeneration && event.generation == generation.get() && listening.get()) speech?.append(event.pcm)
                                        }
                                        is DecoderEvent.End -> {
                                            val pending = event.utterance
                                            val current = speech; speech = null
                                            if (current == null) continue
                                            val result = current.use {
                                                if (pending.generation != activeGeneration || pending.generation != generation.get() || !listening.get()) return@use null
                                                it.finish()
                                            } ?: continue
                                            if (decodedGeneration != pending.generation) { recordingControls.reset(); decodedGeneration = pending.generation }
                                            val (decoded, constrained) = result
                                            val text = decoded.getOrNull().orEmpty()
                                            val wakeConfirmed = !pending.awake && WakePhrases.matches(constrained) && CommandRouter.normalized(text).split(' ').contains("проснись")
                                            BobRuntime.voiceDiagnostics?.invoke("decoded: $text; wakeConfirmed=$wakeConfirmed; tail_ms=${(android.os.SystemClock.elapsedRealtimeNanos() - event.queuedNanos) / 1_000_000}")
                                            val localCommand = LocalCommandGrammar.confirm(text, constrained)
                                            val controlText = if (CommandRouter.normalized(text) in setOf("боб", "бог", "вот") && CommandRouter.normalized(constrained) == "боб") "боб" else text
                                            val recordingControl = if (pending.filming) recordingControls.feed(controlText, pending.start, pending.end) else null
                                            val command = if (wakeConfirmed) RoutedCommand(LocalCommand.WAKE, CommandRouter.normalized(text).substringAfter("проснись").trim()) else recordingControl?.command ?: localCommand ?: CommandRouter.route(text, pending.awake).takeIf { pending.awake }
                                            val control = command?.command in setOf(LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP)
                                            if (pending.generation == generation.get() && (pending.conversational || wakeConfirmed || control)) onClip(VoiceClip(pending.wav, decoded, recordingControl?.start ?: pending.start, pending.end, command))
                                            else if (!pending.awake && pending.generation == generation.get()) onClip(VoiceClip(pending.wav, null, pending.start, pending.end))
                                        }
                                    }
                                }
                            } finally { speech?.close() }
                        }
                        val timestamp = android.media.AudioTimestamp()
                        var audioEpoch = android.os.SystemClock.elapsedRealtimeNanos()
                        var clip: ClipRecorder? = null
                        var clipStart = 0L
                        var seenGeneration = generation.get()
                        var noise = 100.0
                        var zeroReads = 0
                        try { while (isActive && !closed.get()) {
                            val read = input.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                            check(read >= 0) { "Микрофон недоступен. Проверьте разрешение и нажмите «Продолжить»" }
                            if (read == 0) { if (++zeroReads > 100) error("Микрофон перестал передавать звук"); continue }
                            zeroReads = 0
                            val offset = samplePosition
                            samplePosition += read
                            if (input.getTimestamp(timestamp, android.media.AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) audioEpoch = timestamp.nanoTime - timestamp.framePosition * 1_000_000_000L / 16000
                            sampleTimeNanos = audioEpoch + offset * 1_000_000_000L / 16000
                            onPcm(buffer, read, offset)
                            val energy = rms(buffer, read)
                            onAudioLevel(if (listening.get()) (energy / 5000.0).coerceIn(0.0, 1.0).toFloat() else 0f)
                            if (!listening.get()) { ring.clear(); clip = null; continue }
                            if (seenGeneration != generation.get()) {
                                seenGeneration = generation.get()
                                recognizer.reset(); ring.clear(); clip = null
                            }
                            val current = clip
                            if (current != null) {
                                val used = minOf(read, 320_000 - current.samplesAfterTrigger)
                                enqueue(DecoderEvent.Audio(pcmBytes(buffer, used), seenGeneration))
                                if (current.append(buffer, read)) {
                                    clip = null
                                    val conversational = awake.get() && !controlsOnly.get() && !filming.get()
                                    if (conversational) controlsOnly.set(true)
                                    enqueue(DecoderEvent.End(PendingUtterance(current.wav(), clipStart, samplePosition, seenGeneration, awake.get(), filming.get(), conversational), android.os.SystemClock.elapsedRealtimeNanos()))
                                    recognizer.reset(); ring.clear()
                                }
                                continue
                            }
                            ring.add(buffer, read)
                            if (dialogMode && awake.get()) {
                                if (energy > maxOf(250.0, noise * 2.5)) {
                                    val preRoll = ring.snapshot()
                                    clipStart = samplePosition - preRoll.size
                                    clip = ClipRecorder(preRoll, maxOf(250.0, noise * 2.5))
                                    enqueue(DecoderEvent.Begin(pcmBytes(preRoll), seenGeneration, true))
                                } else if (energy < noise * 2) noise = noise * 0.98 + energy * 0.02
                                continue
                            }
                            val ended = recognizer.acceptWaveForm(buffer, read)
                            val text = JSONObject(if (ended) recognizer.result else recognizer.partialResult).optString(if (ended) "text" else "partial")
                            onHypothesis(text)
                            if (WakePhrases.matches(text)) {
                                val preRoll = ring.snapshot()
                                clipStart = samplePosition - preRoll.size
                                clip = ClipRecorder(preRoll, maxOf(250.0, noise * 2.5))
                                enqueue(DecoderEvent.Begin(pcmBytes(preRoll), seenGeneration, awake.get()))
                                onTrigger()
                            } else if (energy < noise * 2 || noise < 100) noise = noise * 0.98 + energy * 0.02
                        } } finally { clips.close(); withContext(NonCancellable) { decoder.cancelAndJoin() } }
                    }
                }
            } catch (e: Exception) {
                ready.completeExceptionally(e)
                if (!closed.get() && e !is CancellationException) onError(e.russianMessage("Микрофон или русская модель недоступны. Нажмите «Продолжить»"))
            } finally {
                val input = recorder
                callback?.let { listener -> runCatching { input?.unregisterAudioRecordingCallback(listener) } }
                runCatching { input?.stop() }
                input?.release()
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
                val name = "vosk-model-small-ru-0.22"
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
                    marker.writeText("0.22")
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
            check(it.isNotBlank()) { "Не расслышал вопрос на телефоне. Повторите его или выберите OpenAI в настройках" }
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
