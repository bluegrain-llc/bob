package com.bluegrain.garageaid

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

/** Native on-device dictation of GarageAid's existing clip; never opens a second microphone. */
object AndroidSpeechTranscriber {
    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")

    private fun unavailable(context: Context): String? = when {
        Build.VERSION.SDK_INT < 33 -> "GarageAid needs Android 13 or later for Android speech recognition. Choose Vosk or OpenAI"
        !SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> "This phone has no Android on-device speech recognition. Choose Vosk or OpenAI"
        else -> null
    }

    suspend fun availability(context: Context): AndroidSpeechAvailability = withContext(Dispatchers.Main.immediate) {
        unavailable(context)?.let { return@withContext AndroidSpeechAvailability(false, false, it) }
        if (Build.VERSION.SDK_INT < 33) error("Unsupported Android version")
        val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            val result = CompletableDeferred<AndroidSpeechAvailability>()
            engine.checkRecognitionSupport(intent(), context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    fun List<String>.english() = any { Locale.forLanguageTag(it).language == "en" }
                    val ready = support.installedOnDeviceLanguages.english()
                    val downloadable = support.supportedOnDeviceLanguages.english() || support.pendingOnDeviceLanguages.english()
                    result.complete(AndroidSpeechAvailability(ready, !ready && downloadable, when {
                        ready -> "Android English is installed. Audio is transcribed on your phone"
                        downloadable -> "Download Android English for on-device recognition"
                        else -> "Android on-device recognition does not support English on this phone. Choose Vosk or OpenAI"
                    }))
                }
                override fun onError(error: Int) { result.complete(AndroidSpeechAvailability(false, false, errorMessage(error))) }
            })
            try { withTimeout(15_000) { result.await() } }
            catch (_: TimeoutCancellationException) { AndroidSpeechAvailability(false, false, "Android did not respond when checking English. Check again or choose Vosk") }
        } finally { engine.destroy() }
    }

    /** Returns false when the system scheduled a download rather than finishing it now. */
    suspend fun downloadEnglish(context: Context, progress: (Int) -> Unit = {}): Boolean = withContext(Dispatchers.Main.immediate) {
        unavailable(context)?.let { error(it) }
        if (Build.VERSION.SDK_INT < 33) error("Unsupported Android version")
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
                catch (_: TimeoutCancellationException) { error("The Android English model download is incomplete. Connect to the internet and check again") }
            } else {
                engine.triggerModelDownload(intent())
                false
            }
        } finally { engine.destroy() }
    }

    suspend fun transcribe(context: Context, wav: ByteArray, allowEmpty: Boolean = false): String = withContext(Dispatchers.Main.immediate) {
        unavailable(context)?.let { error(it) }
        if (Build.VERSION.SDK_INT < 33) error("Unsupported Android version")
        check(wav.size > 44) { "The audio question is empty. Repeat your question" }
        val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val pipe = ParcelFileDescriptor.createPipe()
        var writer: Job? = null
        try {
            val result = CompletableDeferred<String>()
            val segments = mutableListOf<String>()
            fun best(bundle: Bundle?) = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            fun finish(text: String) {
                if (text.isBlank() && !allowEmpty) result.completeExceptionally(IllegalStateException("Android could not hear your question. Repeat it or choose Vosk"))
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
                override fun onError(error: Int) {
                    if (allowEmpty && error in setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) finish(segments.joinToString(" "))
                    else result.completeExceptionally(IllegalStateException(errorMessage(error)))
                }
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
                    result.completeExceptionally(IllegalStateException("Android could not read the audio question. Repeat it or choose Vosk", e))
                }
            }
            try { withTimeout(45_000) { result.await() } }
            catch (_: TimeoutCancellationException) { error("Android recognition timed out. Repeat your question or choose Vosk") }
        } finally {
            engine.cancel(); engine.destroy()
            pipe.forEach { runCatching { it.close() } }
            writer?.cancel()
        }
    }

    private fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Android does not support English in this mode. Choose Vosk"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "The Android English model is not installed. Download it in GarageAid settings"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow microphone access in Android settings"
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Android could not hear your question. Repeat it or choose Vosk"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Android recognition is busy. Repeat your question shortly"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "Android cannot check English support. Choose Vosk or update the speech service"
        else -> "Android recognition is unavailable (code $error). Repeat your question or choose Vosk"
    }
}
