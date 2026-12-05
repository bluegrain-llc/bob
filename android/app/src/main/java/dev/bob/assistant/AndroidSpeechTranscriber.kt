package dev.bob.assistant

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.*
import kotlinx.coroutines.*
import java.util.Locale

data class AndroidSpeechAvailability(val ready: Boolean, val canDownload: Boolean, val message: String)

/** Native on-device dictation of Bob's existing clip; never opens a second microphone. */
object AndroidSpeechTranscriber {
    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")

    private fun unavailable(context: Context): String? = when {
        Build.VERSION.SDK_INT < 33 -> "Для распознавания Android в Бобе нужен Android 13 или новее. Выберите Vosk или OpenAI"
        !SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> "На телефоне нет встроенного офлайн-распознавания Android. Выберите Vosk или OpenAI"
        else -> null
    }

    suspend fun availability(context: Context): AndroidSpeechAvailability = withContext(Dispatchers.Main.immediate) {
        unavailable(context)?.let { return@withContext AndroidSpeechAvailability(false, false, it) }
        if (Build.VERSION.SDK_INT < 33) error("Недоступная версия Android")
        val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            val result = CompletableDeferred<AndroidSpeechAvailability>()
            engine.checkRecognitionSupport(intent(), context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    fun List<String>.russian() = any { Locale.forLanguageTag(it).language == "ru" }
                    val ready = support.installedOnDeviceLanguages.russian()
                    val downloadable = support.supportedOnDeviceLanguages.russian() || support.pendingOnDeviceLanguages.russian()
                    result.complete(AndroidSpeechAvailability(ready, !ready && downloadable, when {
                        ready -> "Русский язык Android установлен. Аудио распознаётся на устройстве"
                        downloadable -> "Загрузите русский язык Android для офлайн-распознавания"
                        else -> "Офлайн-распознавание Android не поддерживает русский язык на этом телефоне. Выберите Vosk или OpenAI"
                    }))
                }
                override fun onError(error: Int) { result.complete(AndroidSpeechAvailability(false, false, errorMessage(error))) }
            })
            try { withTimeout(15_000) { result.await() } }
            catch (_: TimeoutCancellationException) { AndroidSpeechAvailability(false, false, "Android не ответил при проверке русского языка. Повторите проверку или выберите Vosk") }
        } finally { engine.destroy() }
    }

    /** Returns false when the system scheduled a download rather than finishing it now. */
    suspend fun downloadRussian(context: Context, progress: (Int) -> Unit = {}): Boolean = withContext(Dispatchers.Main.immediate) {
        unavailable(context)?.let { error(it) }
        if (Build.VERSION.SDK_INT < 33) error("Недоступная версия Android")
        val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val result = CompletableDeferred<Boolean>()
                engine.triggerModelDownload(intent(), context.mainExecutor, object : ModelDownloadListener {
                    override fun onProgress(completedPercent: Int) { progress(completedPercent) }
                    override fun onSuccess() { result.complete(true) }
                    override fun onScheduled() { result.complete(false) }
                    override fun onError(error: Int) { result.completeExceptionally(IllegalStateException(errorMessage(error))) }
                })
                try { withTimeout(180_000) { result.await() } }
                catch (_: TimeoutCancellationException) { error("Загрузка русского языка Android ещё не завершена. Повторите проверку после подключения к интернету") }
            } else {
                engine.triggerModelDownload(intent())
                false
            }
        } finally { engine.destroy() }
    }

    suspend fun transcribe(context: Context, wav: ByteArray): String = withContext(Dispatchers.Main.immediate) {
        unavailable(context)?.let { error(it) }
        if (Build.VERSION.SDK_INT < 33) error("Недоступная версия Android")
        check(wav.size > 44) { "Аудиовопрос пуст. Повторите вопрос" }
        val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val pipe = ParcelFileDescriptor.createPipe()
        var writer: Job? = null
        try {
            val result = CompletableDeferred<String>()
            val segments = mutableListOf<String>()
            fun best(bundle: Bundle?) = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            fun finish(text: String) {
                if (text.isBlank()) result.completeExceptionally(IllegalStateException("Android не расслышал вопрос. Повторите его или выберите Vosk"))
                else result.complete(text)
            }
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onError(error: Int) { result.completeExceptionally(IllegalStateException(errorMessage(error))) }
                override fun onSegmentResults(segmentResults: Bundle) { best(segmentResults).takeIf { it.isNotBlank() }?.let(segments::add) }
                override fun onEndOfSegmentedSession() { finish(segments.joinToString(" ")) }
                override fun onResults(results: Bundle?) {
                    // Non-segmented implementations report only this callback; don't duplicate segments.
                    finish(if (segments.isEmpty()) best(results) else segments.joinToString(" "))
                }
            })
            val request = intent()
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            engine.startListening(request)
            writer = launch(Dispatchers.IO) {
                try { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(wav, 44, wav.size - 44) } }
                catch (e: Exception) {
                    ensureActive()
                    result.completeExceptionally(IllegalStateException("Android не смог прочитать аудиовопрос. Повторите вопрос или выберите Vosk", e))
                }
            }
            try { withTimeout(45_000) { result.await() } }
            catch (_: TimeoutCancellationException) { error("Распознавание Android заняло слишком много времени. Повторите вопрос или выберите Vosk") }
        } finally {
            engine.cancel(); engine.destroy()
            pipe.forEach { runCatching { it.close() } }
            writer?.cancel()
        }
    }

    private fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Android не поддерживает русский язык в этом режиме. Выберите Vosk"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Русский язык Android не установлен. Загрузите его в настройках Боба"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Разрешите доступ к микрофону в настройках Android"
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Android не расслышал вопрос. Повторите его или выберите Vosk"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Распознавание Android занято. Повторите вопрос чуть позже"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "Служба Android не может проверить поддержку русского языка. Выберите Vosk или обновите службу распознавания"
        else -> "Распознавание Android недоступно (код $error). Повторите вопрос или выберите Vosk"
    }
}
