package dev.bob.assistant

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

class RussianSpeaker(private val context: Context) : AutoCloseable {
    private var tts: TextToSpeech? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    suspend fun initialize() {
        val ready = CompletableDeferred<Int>()
        tts = TextToSpeech(context) { ready.complete(it) }
        val initialized = try { withTimeout(15_000) { ready.await() } } catch (_: TimeoutCancellationException) { error("Русский синтез речи не ответил. Проверьте голос в настройках Android и нажмите «Продолжить»") }
        check(initialized == TextToSpeech.SUCCESS) { "Не удалось запустить синтез речи. Установите русский голос в настройках Android" }
        val engine = tts!!
        val locale = Locale.forLanguageTag("ru-RU")
        val available = engine.isLanguageAvailable(locale)
        check(available >= TextToSpeech.LANG_AVAILABLE && engine.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) { "Нет русского голоса. Откройте настройки синтеза речи и установите русский (Россия)" }
        val voice = preferredRussianVoice(engine.voices)
        check(voice != null) { "Русский голос не установлен. Загрузите русский (Россия) в настройках синтеза речи" }
        engine.voice = voice
        engine.setAudioAttributes(BobSpeechAudio.attributes)
    }
    fun configure(voice: String, rate: Float) {
        val engine = checkNotNull(tts)
        if (voice.isNotEmpty()) engine.voice = checkNotNull(engine.voices.firstOrNull { it.name == voice && it.locale.language == "ru" }) { "Русский голос недоступен" }
        check(engine.setSpeechRate(rate) == TextToSpeech.SUCCESS) { "Не удалось применить скорость голоса" }
    }
    suspend fun speak(text: String) {
        val engine = checkNotNull(tts)
        check(audioManager.getStreamVolume(BobSpeechAudio.volumeStream) > 0 && !audioManager.isStreamMute(BobSpeechAudio.volumeStream)) { "Громкость ответа выключена. Прибавьте звук кнопкой громкости и повторите вопрос" }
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
                        .setAudioAttributes(BobSpeechAudio.attributes)
                        .setOnAudioFocusChangeListener { change ->
                            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                finish(IllegalStateException("Озвучивание прервано"))
                            }
                        }.build()
                    focus = request
                    if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                        finish(IllegalStateException("Звук занят другим приложением")); return@suspendCancellableCoroutine
                    }
                    val chunks = text.chunked(TextToSpeech.getMaxSpeechInputLength() - 1)
                    val prefix = "bob-${UUID.randomUUID()}-"
                    val lastId = "$prefix${chunks.lastIndex}"
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { if (utteranceId == lastId) finish() }
                        @Deprecated("Android callback") override fun onError(utteranceId: String?) { if (utteranceId?.startsWith(prefix) == true) finish(IllegalStateException("Не удалось произнести ответ. Проверьте русский голос")) }
                    })
                    continuation.invokeOnCancellation { completed.set(true); engine.stop() }
                    chunks.forEachIndexed { index, chunk ->
                        if (completed.get() || !continuation.isActive) return@suspendCancellableCoroutine
                        if (engine.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$prefix$index") == TextToSpeech.ERROR) {
                            finish(IllegalStateException("Ошибка русского синтеза речи"))
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            error("Озвучивание заняло слишком много времени. Ответ доступен на экране. Повторите вопрос")
        } finally { engine.stop(); focus?.let { audioManager.abandonAudioFocusRequest(it) }; focus = null }
    }
    override fun close() { tts?.stop(); tts?.shutdown(); tts = null; focus?.let { audioManager.abandonAudioFocusRequest(it) }; focus = null }
}

internal object BobSpeechAudio {
    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    // OEM routing can give assistant speech its own stream; use the same mapping for controls/checks.
    val volumeStream: Int get() = attributes.volumeControlStream.takeIf { it >= 0 } ?: AudioManager.STREAM_MUSIC
}

internal fun preferredRussianVoice(voices: Set<android.speech.tts.Voice>?): android.speech.tts.Voice? =
    voices.orEmpty().filter { it.locale.language == "ru" && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
        .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.country != "RU" })).firstOrNull()
