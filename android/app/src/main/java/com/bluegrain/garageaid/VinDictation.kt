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
    val active: Boolean get() = sink != null
    fun offer(pcm: ShortArray, length: Int): Boolean {
        val channel = sink ?: return false
        channel.trySend(pcm.copyOf(length))
        return true
    }
    suspend fun listen(context: Context, stop: AtomicBoolean, partial: (String) -> Unit): String = coroutineScope {
        check(sink == null) { "VIN dictation is already running" }
        val frames = Channel<ShortArray>(32)
        sink = frames
        var microphone: AndroidVoiceMicrophone? = null
        var reader: Job? = null
        try {
            val shared = GarageAidRuntime.state.value.let { it.running && !it.textOnly && !it.voiceMissing }
            if (!shared) {
                microphone = AndroidVoiceMicrophone(context) { stop.set(true) }
                val input = microphone!!
                input.start()
                reader = launch(Dispatchers.IO) {
                    val buffer = ShortArray(1600)
                    while (isActive) { val length = input.read(buffer); check(length > 0) { "Microphone unavailable" }; frames.trySend(buffer.copyOf(length)) }
                }
            }
            val path = VoiceEngine.unpackModel(context)
            withContext(Dispatchers.Default) {
                Model(path).use { model ->
                    Recognizer(model, 16000f, JSONArray(VinText.spokenWords + "[unk]").toString()).use { recognizer ->
                        val phrases = mutableListOf<String>()
                        val start = android.os.SystemClock.elapsedRealtime()
                        while (!stop.get() && android.os.SystemClock.elapsedRealtime() - start < 30_000) {
                            ensureActive()
                            val pcm = withTimeoutOrNull(250) { frames.receive() } ?: continue
                            if (recognizer.acceptWaveForm(pcm, pcm.size)) phrases += JSONObject(recognizer.result).optString("text")
                            partial((phrases + JSONObject(recognizer.partialResult).optString("partial")).filter(String::isNotBlank).joinToString(" "))
                        }
                        phrases += JSONObject(recognizer.finalResult).optString("text")
                        phrases.filter(String::isNotBlank).joinToString(" ")
                    }
                }
            }
        } finally {
            if (sink === frames) sink = null
            withContext(NonCancellable) {
                microphone?.stop()
                reader?.cancelAndJoin()
                microphone?.close()
                frames.close()
            }
        }
    }
}
