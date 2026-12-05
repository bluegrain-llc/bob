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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class VoiceClip(val wav: ByteArray, val localTranscript: Result<String>? = null)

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
) : AutoCloseable {
    private var job: Job? = null
    @Volatile private var audio: AudioRecord? = null
    private val listening = AtomicBoolean(true)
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
                            .setBufferSizeInBytes(maxOf(minBuffer * 2, 6400)).build()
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
                        var clip: ClipRecorder? = null
                        var seenGeneration = generation.get()
                        var carry = ""
                        var carryUntil = 0L
                        var noise = 100.0
                        var zeroReads = 0
                        while (isActive && !closed.get()) {
                            val read = input.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                            check(read >= 0) { "Микрофон недоступен. Проверьте разрешение и нажмите «Продолжить»" }
                            if (read == 0) {
                                if (++zeroReads > 100) error("Микрофон перестал передавать звук")
                                continue
                            }
                            zeroReads = 0
                            onAudioLevel(if (listening.get()) (rms(buffer, read) / 5000.0).coerceIn(0.0, 1.0).toFloat() else 0f)
                            if (!listening.get()) { ring.clear(); clip = null; continue }
                            if (seenGeneration != generation.get()) {
                                seenGeneration = generation.get()
                                recognizer.reset(); ring.clear(); clip = null; carry = ""
                            }
                            val current = clip
                            if (current != null) {
                                if (current.append(buffer, read)) {
                                    listening.set(false)
                                    clip = null
                                    val wav = current.wav()
                                    val transcript = if (localTranscription) {
                                        onTranscribing()
                                        try {
                                            Result.success(transcribePcm(model, wav.copyOfRange(44, wav.size)) { ensureActive() })
                                        } catch (e: Exception) {
                                            ensureActive()
                                            Result.failure(IllegalStateException(e.russianMessage("Не удалось распознать вопрос на телефоне. Повторите вопрос или выберите OpenAI в настройках"), e))
                                        }
                                    } else null
                                    onClip(VoiceClip(wav, transcript))
                                }
                                continue
                            }
                            ring.add(buffer, read)
                            val ended = recognizer.acceptWaveForm(buffer, read)
                            val text = JSONObject(if (ended) recognizer.result else recognizer.partialResult)
                                .optString(if (ended) "text" else "partial")
                            onHypothesis(text)
                            val now = android.os.SystemClock.elapsedRealtime()
                            val candidate = if (now <= carryUntil) "$carry $text" else text
                            if (WakePhrases.matches(candidate)) {
                                clip = ClipRecorder(ring.snapshot(), maxOf(250.0, noise * 2.5))
                                carry = ""
                                onTrigger()
                            } else {
                                val energy = rms(buffer, read)
                                if (energy < noise * 2 || noise < 100) noise = noise * 0.98 + energy * 0.02
                                if (ended) { carry = text.split(' ').takeLast(2).joinToString(" "); carryUntil = now + 2000 }
                            }
                        }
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
