package com.bluegrain.garageaid

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class EnglishSpeaker(private val context: Context) : AutoCloseable {
    private val playback = SpeechPlayback()
    private var tts: TextToSpeech? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    suspend fun initialize() {
        val ready = CompletableDeferred<Int>()
        tts = TextToSpeech(context) { ready.complete(it) }
        val initialized = try { withTimeout(15_000) { ready.await() } } catch (_: TimeoutCancellationException) { error("English speech synthesis did not respond. Check the voice in Android settings and tap Continue") }
        check(initialized == TextToSpeech.SUCCESS) { "Could not start speech synthesis. Install an English voice in Android settings" }
        val engine = tts!!
        val locale = Locale.forLanguageTag("en-US")
        val available = engine.isLanguageAvailable(locale)
        check(available >= TextToSpeech.LANG_AVAILABLE && engine.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) { "No English voice is available. Install English (United States) in Android text-to-speech settings" }
        val voice = preferredEnglishVoice(engine.voices)
        check(voice != null) { "Download English (United States) in Android text-to-speech settings" }
        engine.voice = voice
        engine.setAudioAttributes(GarageAidSpeechAudio.attributes)
    }
    fun configure(voice: String, rate: Float) {
        val engine = checkNotNull(tts)
        if (voice.isNotEmpty()) engine.voice = checkNotNull(engine.voices.firstOrNull { it.name == voice && it.locale.language == "en" }) { "The English voice is unavailable" }
        check(engine.setSpeechRate(rate) == TextToSpeech.SUCCESS) { "Could not apply the speech rate" }
    }
    suspend fun speak(text: String) = playback.replace {
        val engine = checkNotNull(tts)
        check(audioManager.getStreamVolume(GarageAidSpeechAudio.volumeStream) > 0 && !audioManager.isStreamMute(GarageAidSpeechAudio.volumeStream)) { "Speech volume is muted. Your written answer is kept; turn up the speech volume" }
        try {
            withTimeout(90_000) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val completed = AtomicBoolean(false)
                    fun finish(error: Exception? = null) {
                        if (completed.compareAndSet(false, true) && continuation.isActive) {
                            if (error == null) continuation.resume(Unit)
                            else { engine.stop(); continuation.resumeWithException(error) }
                        }
                    }
                    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(GarageAidSpeechAudio.attributes)
                        .setOnAudioFocusChangeListener { change ->
                            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                finish(IllegalStateException("Speech playback interrupted"))
                            }
                        }.build()
                    focus = request
                    if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                        finish(IllegalStateException("Another app is using audio")); return@suspendCancellableCoroutine
                    }
                    val chunks = text.chunked(TextToSpeech.getMaxSpeechInputLength() - 1)
                    val prefix = "garageaid-${UUID.randomUUID()}-"
                    val lastId = "$prefix${chunks.lastIndex}"
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { if (utteranceId == lastId) finish() }
                        @Deprecated("Android callback") override fun onError(utteranceId: String?) { if (utteranceId?.startsWith(prefix) == true) finish(IllegalStateException("Could not speak the answer. Check the English voice")) }
                    })
                    continuation.invokeOnCancellation { completed.set(true); engine.stop() }
                    chunks.forEachIndexed { index, chunk ->
                        if (completed.get() || !continuation.isActive) return@suspendCancellableCoroutine
                        if (engine.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$prefix$index") == TextToSpeech.ERROR) {
                            finish(IllegalStateException("English speech synthesis error"))
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            error("Speech playback timed out. The answer is on screen. Repeat your question")
        } finally { engine.stop(); focus?.let { audioManager.abandonAudioFocusRequest(it) }; focus = null }
    }
    override fun close() { playback.cancel(); tts?.stop(); tts?.shutdown(); tts = null; focus?.let { audioManager.abandonAudioFocusRequest(it) }; focus = null }
}

internal object GarageAidSpeechAudio {
    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    // OEM routing can give assistant speech its own stream; use the same mapping for controls/checks.
    val volumeStream: Int get() = attributes.volumeControlStream.takeIf { it >= 0 } ?: AudioManager.STREAM_MUSIC
}

internal fun preferredEnglishVoice(voices: Set<android.speech.tts.Voice>?): android.speech.tts.Voice? =
    voices.orEmpty().filter { it.locale.language == "en" && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
        .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.country != "US" })).firstOrNull()
