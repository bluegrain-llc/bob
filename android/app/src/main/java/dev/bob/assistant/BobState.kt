package dev.bob.assistant

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** UI state survives activity recreation; durable choices live in private preferences. */
data class BobState(
    val running: Boolean = false,
    val status: String = "Выберите, что будет видеть Боб",
    val transcript: String = "",
    val answer: String = "",
    val needsResume: Boolean = false,
    val voiceMissing: Boolean = false,
    val preview: Bitmap? = null,
    val audioLevel: Float = 0f,
)
object BobRuntime {
    val state = MutableStateFlow(BobState())
    fun status(text: String) { state.update { it.copy(status = text) } }
}
enum class TranscriptionEngine(val label: String, val statusLabel: String) {
    VOSK("На телефоне (Vosk)", "на телефоне (Vosk)"),
    ANDROID("Android (на устройстве)", "Android (на устройстве)"),
    OPENAI("Через OpenAI (платно)", "через OpenAI"),
}
class BobPreferences(context: Context) {
    private val data = context.getSharedPreferences("bob", Context.MODE_PRIVATE)
    var source: String
        get() = data.getString("source", "") ?: ""
        set(value) { data.edit().putString("source", value).apply() }
    var wanted: Boolean
        get() = data.getBoolean("wanted", false)
        set(value) { data.edit().putBoolean("wanted", value).apply() }
    var transcriptionEngine: TranscriptionEngine
        get() {
            val saved = data.getString("transcription_engine", null)
            return if (saved != null) TranscriptionEngine.entries.firstOrNull { it.name == saved } ?: TranscriptionEngine.VOSK
            else if (data.getBoolean("local_transcription", true)) TranscriptionEngine.VOSK else TranscriptionEngine.OPENAI
        }
        set(value) { data.edit().putString("transcription_engine", value.name).apply() }
    var serverUrl: String
        get() = data.getString("server", BuildConfig.DEFAULT_SERVER_URL) ?: ""
        set(value) { data.edit().putString("server", value.trim().trimEnd('/')).apply() }
    var token: String
        get() = data.getString("token", BuildConfig.DEFAULT_BEARER_TOKEN) ?: ""
        set(value) { data.edit().putString("token", value.trim()).apply() }
}

internal fun Exception.russianMessage(fallback: String): String = message?.takeIf { text -> text.any { it in 'А'..'я' || it == 'ё' } } ?: fallback
