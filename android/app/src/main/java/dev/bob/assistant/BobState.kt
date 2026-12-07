package dev.bob.assistant

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** UI state survives activity recreation; durable choices live in private preferences. */
data class BobState(
    val navigationRequest: NavigationRequest? = null,
    val running: Boolean = false,
    val mode: ListeningMode = ListeningMode.ASLEEP,
    val activity: InteractionActivity = InteractionActivity.IDLE,
    val selectedDialog: String? = null,
    val sessions: List<LibraryDatabase.Session> = emptyList(),
    val dialogPreviews: Map<String, String> = emptyMap(),
    val dialogSearchQuery: String = "",
    val dialogSearchMatches: List<String> = emptyList(),
    val history: List<LibraryDatabase.Message> = emptyList(),
    val media: List<LibraryDatabase.Media> = emptyList(),
    val attachments: List<String> = emptyList(),
    val needsScreenConsent: Boolean = false,
    val needsCameraPermission: Boolean = false,
    val pendingConfirmation: Boolean = false,
    val status: String = "Выберите, что будет видеть Боб",
    val transcript: String = "",
    val answer: String = "",
    val needsResume: Boolean = false,
    val voiceMissing: Boolean = false,
    val preview: Bitmap? = null,
    val audioLevel: Float = 0f,
    val photoSource: String = "",
    val videoSource: String = "",
)
data class NavigationRequest(val destination: String, val id: String = java.util.UUID.randomUUID().toString())
object BobRuntime {
    @Volatile internal var voiceDiagnostics: ((String) -> Unit)? = null
    val state = MutableStateFlow(BobState())
    fun status(text: String) { state.update { it.copy(status = text) } }
}
enum class TranscriptionEngine(val label: String, val statusLabel: String) {
    VOSK("На телефоне (Vosk)", "на телефоне (Vosk)"),
    ANDROID("Android (на устройстве)", "Android (на устройстве)"),
    OPENAI("Через OpenAI (платно)", "через OpenAI"),
}
enum class VoiceProvider(val label: String) {
    LOCAL("Локальный голос"),
    GEMINI_LIVE("AI-сервис (платно)"),
}
class BobPreferences(context: Context) {
    private val data = context.getSharedPreferences("bob", Context.MODE_PRIVATE)
    init {
        ServerAddress.migrate(data, BuildConfig.DEFAULT_SERVER_URL, BuildConfig.PREVIOUS_SERVER_URLS.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
        if (!data.contains("video_source")) {
            val previous = data.getString("source", "").orEmpty()
            data.edit().putString("video_source", previous.takeIf { it.startsWith("camera:") }.orEmpty()).apply()
        }
        val previous = data.getString("source", "").orEmpty()
        if (!BuildConfig.HEADSET_ENABLED && previous.startsWith("headset:")) {
            data.edit().putString("parked_headset_source", previous).putString("source", "camera:0").apply()
        }
    }
    internal val accountKey: String get() = ServerAddress.accountKey(data, serverUrl, token)
    private fun draftKey(session: String?): String {
        return "draft:$accountKey:${session ?: "new"}"
    }
    fun draft(session: String?) = data.getString(draftKey(session), "") ?: ""
    fun draft(session: String?, text: String) { data.edit().putString(draftKey(session), text).apply() }
    var deviceId: String
        get() = data.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also { data.edit().putString("device_id", it).commit() }
        set(value) { data.edit().putString("device_id", value).commit() }
    var selectedDialog: String?
        get() = data.getString("selected_dialog", null)
        set(value) { data.edit().putString("selected_dialog", value).commit() }
    var selectionRevision: Long
        get() = data.getLong("selection_revision", 0)
        set(value) { data.edit().putLong("selection_revision", value).commit() }
    var previousDialog: String?
        get() = data.getString("previous_dialog", null)
        set(value) { data.edit().putString("previous_dialog", value).commit() }
    var ttsRate: Float
        get() = data.getFloat("tts_rate", 1f)
        set(value) { data.edit().putFloat("tts_rate", value).apply() }
    var voiceProvider: VoiceProvider
        get() = VoiceProvider.entries.firstOrNull { it.name == data.getString("voice_provider", null) } ?: VoiceProvider.LOCAL
        set(value) { data.edit().putString("voice_provider", value.name).apply() }
    var ttsVoice: String
        get() = data.getString("tts_voice", "") ?: ""
        set(value) { data.edit().putString("tts_voice", value).apply() }
    var recordingSeconds: Int
        get() = data.getInt("recording_seconds", 120)
        set(value) { data.edit().putInt("recording_seconds", value).apply() }
    var recordingMiB: Int
        get() = data.getInt("recording_mib", 200)
        set(value) { data.edit().putInt("recording_mib", value).apply() }
    var source: String
        get() = data.getString("source", "") ?: ""
        set(value) {
            require(BuildConfig.HEADSET_ENABLED || !value.startsWith("headset:")) { "Поддержка гарнитуры отключена" }
            data.edit().putString("source", value).apply()
        }
    // Keep the existing key and accessor for older app versions and configuration actions.
    var photoSource: String
        get() = source
        set(value) { source = value }
    var videoSource: String
        get() = data.getString("video_source", "").orEmpty()
        set(value) {
            require(value.isEmpty() || supportsVideo(value)) { "Этот источник не поддерживает видео" }
            data.edit().putString("video_source", value).apply()
        }
    fun setCaptureSources(photo: String, video: String) {
        require(photo == "screen" || supportsVideo(photo) || BuildConfig.HEADSET_ENABLED && Regex("headset:(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}").matches(photo)) { "Выберите источник фото" }
        require(video.isEmpty() || supportsVideo(video)) { "Этот источник не поддерживает видео" }
        data.edit().putString("source", photo).putString("video_source", video).apply()
    }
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
    var obdHost: String
        get() = data.getString("obd_host", "").orEmpty()
        set(value) { data.edit().putString("obd_host", value).apply() }
    var obdPort: Int
        get() = data.getInt("obd_port", 35000)
        set(value) { data.edit().putInt("obd_port", value).apply() }
    var obdDataset: String
        get() = data.getString("obd_dataset", "Ford-F-150").orEmpty()
        set(value) { data.edit().putString("obd_dataset", value).apply() }
    var obdYear: Int
        get() = data.getInt("obd_year", 2000)
        set(value) { data.edit().putInt("obd_year", value).apply() }
    var serverUrl: String
        get() = data.getString("server", BuildConfig.DEFAULT_SERVER_URL) ?: ""
        set(value) { data.edit().putString("server", value.trim().trimEnd('/')).apply() }
    var token: String
        get() = data.getString("token", BuildConfig.DEFAULT_BEARER_TOKEN) ?: ""
        set(value) { data.edit().putString("token", value.trim()).apply() }
}

internal fun Exception.russianMessage(fallback: String): String = message?.takeIf { text -> text.any { it in 'А'..'я' || it == 'ё' } } ?: fallback
