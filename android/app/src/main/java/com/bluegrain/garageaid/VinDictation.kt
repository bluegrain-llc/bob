package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.atomic.AtomicBoolean

/** A foreground, local-only consumer of the assistant's microphone, or its own input. */
internal object VinDictation {
    @Volatile private var sink: Channel<ShortArray>? = null
    @Volatile private var sourceOwner: Any? = null
    val sharedMicrophoneAvailable: Boolean get() = sourceOwner != null
    @Synchronized fun sourceStarted(owner: Any) { sourceOwner = owner }
    @Synchronized fun sourceEnded(owner: Any) { if (sourceOwner === owner) { sourceOwner = null; sink?.close() } }
    @Synchronized private fun claim(frames: Channel<ShortArray>): Boolean {
        check(sink == null) { "VIN dictation is already running" }
        sink = frames
        return sharedMicrophoneAvailable
    }
    fun offer(pcm: ShortArray, length: Int): Boolean {
        val channel = sink ?: return false
        channel.trySend(pcm.copyOf(length))
        return true
    }
    suspend fun listen(context: Context, stop: AtomicBoolean, microphoneFactory: () -> VoiceMicrophone = { AndroidVoiceMicrophone(context) { stop.set(true) } }, partial: (String) -> Unit): String = coroutineScope {
        val frames = Channel<ShortArray>(32)
        val shared = claim(frames)
        var microphone: VoiceMicrophone? = null
        var reader: Job? = null
        suspend fun endInput() {
            synchronized(this@VinDictation) { if (sink === frames) sink = null; frames.close() }
            withContext(NonCancellable) {
                val input = microphone; microphone = null
                val reading = reader; reader = null
                try { reading?.cancel(); input?.stop(); reading?.join() }
                finally { input?.close() }
            }
        }
        try {
            if (!shared) {
                microphone = microphoneFactory()
                val input = microphone!!
                input.start()
                reader = launch(Dispatchers.IO) {
                    val buffer = ShortArray(1600)
                    while (isActive) { val length = input.read(buffer); ensureActive(); check(length > 0) { "Microphone unavailable" }; frames.trySend(buffer.copyOf(length)) }
                }
            }
            val path = VoiceEngine.unpackModel(context)
            withContext(Dispatchers.Default) {
                Model(path).use { model ->
                    Recognizer(model, 16000f, JSONArray(VinText.spokenWords + "[unk]").toString()).use { recognizer ->
                        val phrases = mutableListOf<String>()
                        fun accept(pcm: ShortArray) {
                            if (recognizer.acceptWaveForm(pcm, pcm.size)) phrases += JSONObject(recognizer.result).optString("text")
                            partial((phrases + JSONObject(recognizer.partialResult).optString("partial")).filter(String::isNotBlank).joinToString(" "))
                        }
                        val start = android.os.SystemClock.elapsedRealtime()
                        while (!stop.get() && android.os.SystemClock.elapsedRealtime() - start < 30_000) {
                            ensureActive()
                            val pcm = withTimeoutOrNull(250) { frames.receive() } ?: continue
                            accept(pcm)
                        }
                        endInput()
                        for (pcm in frames) { ensureActive(); accept(pcm) }
                        phrases += JSONObject(recognizer.finalResult).optString("text")
                        phrases.filter(String::isNotBlank).joinToString(" ")
                    }
                }
            }
        } finally {
            endInput()
        }
    }
}
