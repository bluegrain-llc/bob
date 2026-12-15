package com.bluegrain.garageaid

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** UI state survives activity recreation; durable choices live in private preferences. */
data class GarageAidState(
    val helperName: String = AssistantName.DEFAULT,
    val voiceFallback: Boolean = false,
    val uiProtocolAvailable: Boolean = false,
    val uiProtocolAccount: String = "",
    val textOnly: Boolean = false,
    val recovery: RecoveryRequest? = null,
    val recoveryHistory: List<RecoveryRequest> = emptyList(),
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
    val importingAttachments: Boolean = false,
    val needsScreenConsent: Boolean = false,
    val needsCameraPermission: Boolean = false,
    val pendingConfirmation: Boolean = false,
    val status: String = "Choose what GarageAid can see",
    val agentStatus: AgentStatus? = null,
    val transcript: String = "",
    val answer: String = "",
    val needsResume: Boolean = false,
    val voiceMissing: Boolean = false,
    val preview: Bitmap? = null,
    val audioLevel: Float = 0f,
    val voiceInput: VoiceInputPhase = VoiceInputPhase.OFF,
    val voiceInputUnclear: Boolean = false,
    val transcribingForTurn: Boolean = false,
    val photoSource: String = "",
    val videoSource: String = "",
)

data class AgentStatus(val requestId: String, val viewRevision: Long, val short: String, val detail: String?) {
    companion object {
        internal fun fromEvent(event: JSONObject, requestId: String, viewRevision: Long): AgentStatus? {
            if (event.optString("request_id") != requestId) return null
            val short = line(event.opt("short"), 32) ?: return null
            return AgentStatus(requestId, viewRevision, short, line(event.opt("detail"), 72))
        }

        private fun line(value: Any?, limit: Int): String? {
            val text = value as? String ?: return null
            return text.takeIf {
                it.isNotBlank() && it.codePointCount(0, it.length) <= limit &&
                    it.none { char -> char.isISOControl() || (char.isWhitespace() && char != ' ') }
            }?.trim()
        }
    }
}

enum class VoiceInputPhase {
    OFF, STARTING, LISTENING, HEARING_AUDIO, TRANSCRIBING, PAUSED, UNAVAILABLE
}

internal enum class VoiceChatPhase {
    OFF, STARTING, WAKE_PHRASE, LISTENING, LISTENING_WITH_VOSK, HEARING_AUDIO, TRANSCRIBING, THINKING, REPLYING,
    TRY_AGAIN, PAUSED_FOR_VIN, PAUSED_FOR_CAPTURE, UNAVAILABLE, RECORDING, SAVING_VIDEO, STOPPING
}

internal fun GarageAidState.voiceChatPhase(capturePaused: Boolean = false): VoiceChatPhase = when {
    capturePaused -> VoiceChatPhase.PAUSED_FOR_CAPTURE
    activity == InteractionActivity.THINKING ->
        if (transcribingForTurn) VoiceChatPhase.TRANSCRIBING else VoiceChatPhase.THINKING
    activity == InteractionActivity.SPEAKING -> VoiceChatPhase.REPLYING
    activity == InteractionActivity.RECORDING -> VoiceChatPhase.RECORDING
    activity == InteractionActivity.FINALIZING ->
        if (voiceInput == VoiceInputPhase.OFF) VoiceChatPhase.STOPPING else VoiceChatPhase.SAVING_VIDEO
    else -> when (voiceInput) {
        VoiceInputPhase.OFF -> VoiceChatPhase.OFF
        VoiceInputPhase.STARTING -> VoiceChatPhase.STARTING
        VoiceInputPhase.LISTENING -> when {
            mode == ListeningMode.ASLEEP -> VoiceChatPhase.WAKE_PHRASE
            voiceInputUnclear -> VoiceChatPhase.TRY_AGAIN
            voiceFallback -> VoiceChatPhase.LISTENING_WITH_VOSK
            else -> VoiceChatPhase.LISTENING
        }
        VoiceInputPhase.HEARING_AUDIO -> VoiceChatPhase.HEARING_AUDIO
        VoiceInputPhase.TRANSCRIBING -> VoiceChatPhase.TRANSCRIBING
        VoiceInputPhase.PAUSED -> VoiceChatPhase.PAUSED_FOR_VIN
        VoiceInputPhase.UNAVAILABLE -> VoiceChatPhase.UNAVAILABLE
    }
}

internal fun VoiceChatPhase.label(helperName: String): String = when (this) {
    VoiceChatPhase.OFF -> "Tap mic to talk"
    VoiceChatPhase.STARTING -> "Starting microphone…"
    VoiceChatPhase.WAKE_PHRASE -> "Say “$helperName, wake up”"
    VoiceChatPhase.LISTENING -> "Listening"
    VoiceChatPhase.LISTENING_WITH_VOSK -> "Listening with Vosk"
    VoiceChatPhase.HEARING_AUDIO -> "Capturing audio"
    VoiceChatPhase.TRANSCRIBING -> "Transcribing…"
    VoiceChatPhase.THINKING -> "Thinking"
    VoiceChatPhase.REPLYING -> "Replying"
    VoiceChatPhase.TRY_AGAIN -> "Say it again or type"
    VoiceChatPhase.PAUSED_FOR_VIN -> "Microphone in use for VIN"
    VoiceChatPhase.PAUSED_FOR_CAPTURE -> "Voice paused for capture"
    VoiceChatPhase.UNAVAILABLE -> "Mic unavailable. Tap to retry"
    VoiceChatPhase.RECORDING -> "Say “$helperName, stop recording”"
    VoiceChatPhase.SAVING_VIDEO -> "Saving video…"
    VoiceChatPhase.STOPPING -> "Stopping microphone…"
}

data class NavigationRequest(val destination: String, val explicit: Boolean = true, val id: String = java.util.UUID.randomUUID().toString(), val viewRevision: Long? = null)
object GarageAidRuntime {
    @Volatile internal var voiceDiagnostics: ((String) -> Unit)? = null
    val state = MutableStateFlow(GarageAidState())
    fun status(text: String) { state.update { it.copy(status = text) } }
}
enum class TranscriptionEngine(val label: String, val statusLabel: String) {
    VOSK("On phone (Vosk)", "on phone (Vosk)"),
    ANDROID("Android (on device)", "Android (on device)"),
    OPENAI("OpenAI (paid)", "via OpenAI"),
}
enum class VoiceProvider(val label: String) {
    LOCAL("Local voice"),
    GEMINI_LIVE("AI service (paid)"),
}
internal data class ServerConnection(val url: String, val token: String)
class GarageAidPreferences(private val context: Context) {
    private companion object {
        val cameraProcessOwner = java.util.UUID.randomUUID().toString()
        val cameraLock = Any()
        val stopActionLock = Any()
    }
    private val data = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
    init {
        if (!data.contains("setup_complete")) data.edit().putBoolean("setup_complete", data.contains("helper_name")).commit()
        ServerAddress.migrate(data, BuildConfig.DEFAULT_SERVER_URL, BuildConfig.PREVIOUS_SERVER_URLS.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()) { previous ->
            val owner = ServerAddress.accountKey(data, previous, BuildConfig.DEFAULT_BEARER_TOKEN).take(24)
            context.getDatabasePath("library-$owner.db").exists() || java.io.File(context.filesDir, "library/$owner").exists()
        }
        if (!data.contains("video_source")) {
            val previous = data.getString("source", "").orEmpty()
            data.edit().putString("video_source", previous.takeIf { it.startsWith("camera:") }.orEmpty()).apply()
        }
        val previous = data.getString("source", "").orEmpty()
        if (!BuildConfig.HEADSET_ENABLED && previous.startsWith("headset:")) {
            data.edit().putString("parked_headset_source", previous).putString("source", "camera:0").apply()
        }
    }
    fun recoveries(): List<RecoveryRequest> = runCatching {
        val rows = org.json.JSONArray(data.getString("recoveries:$accountKey", "[]"))
        (0 until rows.length()).map { rows.getJSONObject(it) }.map { row -> RecoveryRequest(
            RecoveryTask.valueOf(row.getString("task")), row.optString("target"), row.getString("id"),
            row.optString("session").takeIf(String::isNotBlank), row.optString("message").takeIf(String::isNotBlank),
            row.getLong("checked_at"), row.optBoolean("reviewed")) }
    }.getOrDefault(emptyList())
    fun saveRecoveries(rows: List<RecoveryRequest>) {
        val json = org.json.JSONArray()
        rows.takeLast(50).forEach { row -> json.put(org.json.JSONObject().put("id", row.id).put("task", row.task.name)
            .put("target", row.target).put("session", row.session.orEmpty()).put("message", row.message.orEmpty())
            .put("checked_at", row.checkedAt).put("reviewed", row.reviewed)) }
        check(data.edit().putString("recoveries:$accountKey", json.toString()).commit())
    }
    fun reviewRecoveries(task: RecoveryTask, session: String?) {
        saveRecoveries(recoveries().map { if (it.task == task && it.session == session) it.copy(reviewed = true) else it })
        GarageAidRuntime.state.update { it.copy(recoveryHistory = recoveries()) }
    }
    val helperNameConfigured: Boolean get() = data.contains("helper_name")
    var helperName: String
        get() = data.getString("helper_name", AssistantName.DEFAULT)?.takeIf(AssistantName::valid) ?: AssistantName.DEFAULT
        set(value) { require(AssistantName.valid(value)); data.edit().putString("helper_name", AssistantName.normalize(value)).commit() }
    var setupNameDraft: String
        get() = data.getString("setup_name_draft", null) ?: if (helperNameConfigured) helperName else ""
        set(value) { data.edit().putString("setup_name_draft", value).commit() }
    var setupQuestionDraft: String
        get() = data.getString("setup_question_draft", "").orEmpty()
        set(value) { data.edit().putString("setup_question_draft", value).apply() }
    var setupCameraDraft: String
        get() = data.getString("setup_camera_draft", configuredCamera).orEmpty()
        set(value) { data.edit().putString("setup_camera_draft", value).commit() }
    val setupConversation: String get() = data.getString("setup_conversation", "[]").orEmpty()
    fun beginSetupQuestion(id: String, question: String, step: Int) {
        val history = org.json.JSONArray(setupConversation).put(org.json.JSONObject().put("id", id)
            .put("question", question).put("step", step).put("answer", "Answer not confirmed. This question will not be sent again automatically. You can continue with the local guide."))
        check(data.edit().putString("setup_conversation", history.toString()).putString("setup_question_draft", "").commit())
    }
    fun answerSetupQuestion(id: String, answer: String) {
        val history = org.json.JSONArray(setupConversation)
        (0 until history.length()).map { history.getJSONObject(it) }.firstOrNull { it.optString("id") == id }?.put("answer", answer)
        check(data.edit().putString("setup_conversation", history.toString()).commit())
    }
    internal val connection: ServerConnection get() {
        val snapshot = data.all
        return ServerAddress.connection(
            ServerConnection(BuildConfig.DEFAULT_SERVER_URL, BuildConfig.DEFAULT_BEARER_TOKEN),
            snapshot["server"] as? String, snapshot["token"] as? String,
            allowTestOverride = BuildConfig.DEBUG && snapshot["test_server_override"] == true,
        )
    }
    // Mock server fixtures can override the connection in debuggable builds.
    internal fun saveServer(url: String, token: String) {
        check(data.edit().putString("server", url.trim().trimEnd('/')).putString("token", token.trim())
            .putBoolean("test_server_override", true).commit())
    }
    internal var pendingStopAction: PendingStopAction?
        get() = synchronized(stopActionLock) {
            data.getString("pending_stop_action", null)?.let { runCatching { PendingStopAction.decode(it) }.getOrNull() }
        }
        set(value) = synchronized(stopActionLock) {
            check(data.edit().putString("pending_stop_action", value?.encode()).commit())
        }
    internal fun completeStopAction(action: PendingStopAction): Boolean = synchronized(stopActionLock) {
        if (pendingStopAction?.id != action.id) return@synchronized false
        val edit = data.edit().remove("pending_stop_action")
        val current = accountKey == action.account
        if (current && action.kind == "recognition") edit.putString("transcription_engine", action.recognition.name)
        check(edit.commit())
        current
    }
    internal val accountKey: String get() = connection.let { ServerAddress.accountKey(data, it.url, it.token) }
    private fun draftKey(session: String?): String {
        return "draft:$accountKey:${session ?: "new"}"
    }
    fun draft(session: String?) = data.getString(draftKey(session), "") ?: ""
    fun draft(session: String?, text: String) { data.edit().putString(draftKey(session), text).apply() }
    internal fun consumeDraft(session: String?, expected: String, expectedAccount: String = accountKey) {
        val key = "draft:$expectedAccount:${session ?: "new"}"
        if (data.getString(key, "") == expected) check(data.edit().putString(key, "").commit())
    }
    internal fun moveNewDraft(session: String, expectedAccount: String = accountKey) {
        check(accountKey == expectedAccount) { "Account changed. Your question is saved in its original account" }
        val from = "draft:$expectedAccount:new"; val to = "draft:$expectedAccount:$session"
        val text = data.getString(from, "").orEmpty()
        if (text.isNotEmpty() && data.getString(to, "").isNullOrEmpty()) {
            check(data.edit().putString(to, text).remove(from).commit())
        }
    }
    internal val appViewRevision: Long get() = data.getLong("app_view_revision:$accountKey", 0)
    internal var appView: AppView?
        get() = AppView.entries.firstOrNull { it.name == data.getString("app_view:$accountKey", null) }
        set(value) {
            if (value == appView) return
            check(!ObdMonitoringService.sourceBusy) { "Stop the active vehicle recording before switching app views." }
            check(currentAdapterSettings().usbPending == null) { "Review unresolved USB access before switching app views." }
            VinEntryStore(context, accountKey, appView ?: value)
            val edit = data.edit()
            retainAdapterSettings(edit)
            val incoming = if (value == AppView.WORKSHOP) workshopAdapters.firstOrNull { it.id == selectedWorkshopAdapter }?.settings else
                data.getString("obd_personal:$accountKey", null)?.let { DongleDraft.from(it) }
            writeAdapterSettings(edit, (incoming ?: if (appView == null) currentAdapterSettings() else DongleDraft()).copy(wifiAcknowledged = false))
            check(edit.putString("app_view:$accountKey", value?.name)
                .putLong("app_view_revision:$accountKey", appViewRevision + 1).commit())
            AppViewPolicy.changed()
            PhoneObdLink.clearSelection(context, accountKey)
        }
    internal var aiAccess: Boolean
        get() = data.getBoolean("ai_access:$accountKey", false)
        set(value) { check(data.edit().putBoolean("ai_access:$accountKey", value).commit()) }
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
    var appearance: String
        get() = data.getString("appearance", "system")?.takeIf { it in setOf("system", "light", "dark") } ?: "system"
        set(value) { require(value in setOf("system", "light", "dark")); check(data.edit().putString("appearance", value).commit()) }
    var ttsRate: Float
        get() = data.getFloat("tts_rate", 1f)
        set(value) { data.edit().putFloat("tts_rate", value).apply() }
    var voiceProvider: VoiceProvider
        get() = VoiceProvider.entries.firstOrNull { it.name == data.getString("voice_provider", null) } ?: VoiceProvider.GEMINI_LIVE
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
        get() = data.getString("recording_camera", null)?.takeIf { data.getString("recording_camera_owner", null) == cameraProcessOwner }
            ?: CameraSelection.resolve(configuredCamera, data.getString("active_camera", "").orEmpty(), data.getLong("camera_last_use", 0), data.getBoolean("camera_pending", false), System.currentTimeMillis())
        set(value) { setConfiguredCamera(value) }
    val configuredCamera: String get() = data.getString("source", "").orEmpty()
    var photoSource: String
        get() = source
        set(value) { setConfiguredCamera(value) }
    var videoSource: String
        get() = source.takeIf(::supportsVideo).orEmpty()
        set(value) { if (value.isNotEmpty()) setConfiguredCamera(value) }
    val cameraRevision: Long get() = data.getLong("camera_revision", 0)
    fun setConfiguredCamera(value: String) = synchronized(cameraLock) {
        require(value.isEmpty() || value == "screen" || supportsVideo(value) || BuildConfig.HEADSET_ENABLED && value.startsWith("headset:")) { "Source unavailable" }
        check(data.edit().putLong("camera_revision", cameraRevision + 1).putString("source", value).putString("video_source", value.takeIf(::supportsVideo).orEmpty())
            .remove("active_camera").remove("camera_pending").remove("camera_last_use").commit())
    }
    fun selectCamera(value: String) = synchronized(cameraLock) {
        require(value.isNotBlank())
        check(data.edit().putLong("camera_revision", cameraRevision + 1).putString("active_camera", value).putBoolean("camera_pending", true).commit())
    }
    fun cameraUsedIfCurrent(value: String, revision: Long, now: Long = System.currentTimeMillis()): Boolean = synchronized(cameraLock) {
        if (cameraRevision != revision) false else { cameraUsed(value, now); true }
    }
    fun cameraUsed(value: String, now: Long = System.currentTimeMillis()) = synchronized(cameraLock) {
        check(data.edit().putString("active_camera", value).putLong("camera_last_use", now).putBoolean("camera_pending", false).commit())
    }
    internal fun pinRecordingCamera(value: String?) {
        val edit = data.edit()
        if (value == null) edit.remove("recording_camera").remove("recording_camera_owner")
        else edit.putString("recording_camera", value).putString("recording_camera_owner", cameraProcessOwner)
        check(edit.commit())
    }
    fun setCaptureSources(photo: String, video: String) { setConfiguredCamera(photo.ifEmpty { video }) }
    var setupStep: Int
        get() = data.getInt("setup_step", 0).coerceIn(0, 5)
        set(value) { data.edit().putInt("setup_step", value.coerceIn(0, 5)).commit() }
    val setupComplete: Boolean get() = data.getBoolean("setup_complete", data.contains("helper_name"))
    fun finishSetup() { check(data.edit().putBoolean("setup_complete", true).putInt("setup_step", 0).remove("setup_name_draft").remove("setup_camera_draft").remove("setup_question_draft").commit()) }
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
    internal var workingVehicleId: String
        get() = data.getString("working_vehicle:$accountKey", "").orEmpty()
        set(value) { check(data.edit().putString("working_vehicle:$accountKey", value).commit()) }
    internal var obdGuideActions: String
        get() = data.getString("obd_guide_actions:$accountKey", "[]").orEmpty()
        set(value) { check(data.edit().putString("obd_guide_actions:$accountKey", value).commit()) }
    internal var obdSetupDraft: String
        get() = data.getString("obd_setup:$accountKey", "").orEmpty()
        set(value) { check(data.edit().putString("obd_setup:$accountKey", value).commit()) }
    internal val obdUsbIdentity get() = DongleDraft.from(obdSetupDraft).usbSelected
    internal val workshopAdapters: List<ObdAdapterRegistration>
        get() = org.json.JSONArray(data.getString("obd_adapters:$accountKey", "[]")).let { rows ->
            (0 until rows.length()).map { ObdAdapterRegistration.from(rows.getJSONObject(it)) }
        }
    internal val selectedWorkshopAdapter: String get() = data.getString("obd_adapter:$accountKey", "").orEmpty()
    internal val obdScope: String get() = "$accountKey:${appView}:${if (appView == AppView.WORKSHOP) selectedWorkshopAdapter else "personal"}"
    private fun currentAdapterSettings(): DongleDraft {
        val active = DongleDraft(transport = if (obdTransport == "tcp" && obdHost.isBlank() && obdBluetoothAddress.isBlank()) "classic" else obdTransport, address = obdBluetoothAddress, host = obdHost,
            port = obdPort.toString(), baud = obdUsbBaud)
        val restored = DongleDraft.from(obdSetupDraft, active)
        return if (runCatching { org.json.JSONObject(obdSetupDraft).optBoolean("direct_settings") }.getOrDefault(false)) restored
        else restored.copy(transport = active.transport, address = active.address, host = active.host, port = active.port,
            baud = active.baud, adapter = restored.receipt?.adapter.orEmpty(), receipt = null)
    }
    private fun writeAdapterSettings(edit: android.content.SharedPreferences.Editor, settings: DongleDraft) {
        edit.putString("obd_transport", settings.transport).putString("obd_bluetooth_address", settings.address)
            .putString("obd_host", settings.host).putInt("obd_port", settings.port.toIntOrNull() ?: 35000)
            .putInt("obd_usb_baud", settings.baud).putString("obd_setup:$accountKey", settings.json().toString())
    }
    private fun retainAdapterSettings(edit: android.content.SharedPreferences.Editor, settings: DongleDraft = currentAdapterSettings()) {
        if (appView == AppView.WORKSHOP) {
            val rows = workshopAdapters.map { if (it.id == selectedWorkshopAdapter) it.copy(settings = settings) else it }
            edit.putString("obd_adapters:$accountKey", org.json.JSONArray(rows.map { it.json() }).toString())
        } else edit.putString("obd_personal:$accountKey", settings.json().toString())
    }
    internal fun applyObdConnection(settings: DongleDraft) {
        val previous = currentAdapterSettings()
        val edit = data.edit()
        writeAdapterSettings(edit, settings)
        retainAdapterSettings(edit, settings)
        check(edit.commit())
        if (previous.target != settings.target || previous.usbSelected != settings.usbSelected) {
            PhoneObdLink.clearSelection(context, accountKey)
        }
    }
    internal fun migrateWorkshopAdapter() {
        if (appView != AppView.WORKSHOP || data.contains("obd_adapters:$accountKey")) return
        val current = currentAdapterSettings()
        val configured = when (current.transport) {
            "tcp", "udp" -> current.host.isNotBlank()
            "usb" -> current.adapter.isNotBlank() || obdTransport == "usb"
            else -> current.address.isNotBlank()
        }
        val edit = data.edit()
        if (configured) {
            val id = java.util.UUID.randomUUID().toString()
            val row = ObdAdapterRegistration(id, current.adapter.ifBlank { DongleTransport.from(current.transport).title + " adapter" }, current)
            edit.putString("obd_adapters:$accountKey", org.json.JSONArray().put(row.json()).toString()).putString("obd_adapter:$accountKey", id)
            writeAdapterSettings(edit, current)
        } else edit.putString("obd_adapters:$accountKey", "[]")
        check(edit.commit())
    }
    internal fun registerWorkshopAdapter(transport: DongleTransport): String {
        check(appView == AppView.WORKSHOP)
        val names = workshopAdapters.map { it.name }.toSet()
        val base = if (transport == DongleTransport.USB) "USB adapter" else "${transport.title} adapter"
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }
            .first { it !in names }
        return registerWorkshopAdapter(name, transport)
    }
    internal fun registerWorkshopAdapter(name: String, transport: DongleTransport? = null): String {
        check(appView == AppView.WORKSHOP)
        check(!ObdMonitoringService.sourceBusy) { "Stop the active vehicle recording before adding an adapter." }
        check(currentAdapterSettings().usbPending == null) { "Review unresolved USB access before adding an adapter." }
        require(name.trim().isNotEmpty() && name.trim().length <= 80)
        val edit = data.edit()
        retainAdapterSettings(edit)
        // Use the retained current settings when assembling the new registry in the same commit.
        val rows = workshopAdapters.map { if (it.id == selectedWorkshopAdapter) it.copy(settings = currentAdapterSettings()) else it }
        val id = java.util.UUID.randomUUID().toString()
        val fresh = if (transport == null) DongleDraft()
        else DongleDraft(transport = transport.id, page = DonglePage.PHYSICAL, transportChosen = true)
        edit.putString("obd_adapters:$accountKey", org.json.JSONArray((rows + ObdAdapterRegistration(id, name.trim(), fresh)).map { it.json() }).toString())
            .putString("obd_adapter:$accountKey", id)
        writeAdapterSettings(edit, fresh)
        check(edit.commit())
        PhoneObdLink.clearSelection(context, accountKey)
        return id
    }
    internal fun renameWorkshopAdapter(id: String, name: String) {
        check(appView == AppView.WORKSHOP && id == selectedWorkshopAdapter)
        val trimmed = name.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 80)
        val rows = workshopAdapters
        check(rows.any { it.id == id })
        val renamed = rows.map { if (it.id == id) it.copy(name = trimmed) else it }
        check(data.edit().putString("obd_adapters:$accountKey", org.json.JSONArray(renamed.map { it.json() }).toString()).commit())
    }
    internal fun selectWorkshopAdapter(id: String) {
        check(appView == AppView.WORKSHOP)
        check(!ObdMonitoringService.sourceBusy) { "Stop the active vehicle recording before switching adapters." }
        check(currentAdapterSettings().usbPending == null) { "Review unresolved USB access before switching adapters." }
        val target = requireNotNull(workshopAdapters.firstOrNull { it.id == id })
        if (id == selectedWorkshopAdapter) return
        val edit = data.edit()
        retainAdapterSettings(edit)
        edit.putString("obd_adapter:$accountKey", id)
        writeAdapterSettings(edit, target.settings.copy(wifiAcknowledged = false, page = DonglePage.OVERVIEW, backStack = emptyList(), status = "", error = false))
        check(edit.commit())
        PhoneObdLink.clearSelection(context, accountKey)
    }
    internal fun removeWorkshopAdapter(id: String) {
        check(appView == AppView.WORKSHOP)
        check(!ObdMonitoringService.sourceBusy) { "Stop the active vehicle recording before removing an adapter." }
        val remaining = workshopAdapters.filterNot { it.id == id }
        val active = selectedWorkshopAdapter == id
        check(!active || currentAdapterSettings().usbPending == null) {
            "Finish or dismiss the Android USB prompt, then check USB access before deleting this registration."
        }
        val edit = data.edit().putString("obd_adapters:$accountKey", org.json.JSONArray(remaining.map { it.json() }).toString())
        if (active) {
            edit.remove("obd_adapter:$accountKey")
            // Pairing stays device-scoped so registering the same device cannot replay an Android prompt.
            writeAdapterSettings(edit, DongleDraft())
        }
        check(edit.commit())
        if (active) PhoneObdLink.clearSelection(context, accountKey)
    }
    var obdTransport: String
        get() = data.getString("obd_transport", "tcp")?.takeIf { value -> DongleTransport.available.any { it.id == value } } ?: "tcp"
        set(value) { data.edit().putString("obd_transport", value).apply() }
    var obdBluetoothAddress: String
        get() = data.getString("obd_bluetooth_address", "").orEmpty()
        set(value) { data.edit().putString("obd_bluetooth_address", value).apply() }
    var obdPairingPending: String
        get() = data.getString("obd_pairing_pending", "").orEmpty()
        set(value) { check(data.edit().putString("obd_pairing_pending", value).commit()) }
    var obdHost: String
        get() = data.getString("obd_host", "").orEmpty()
        set(value) { data.edit().putString("obd_host", value).apply() }
    var obdPort: Int
        get() = data.getInt("obd_port", 35000)
        set(value) { data.edit().putInt("obd_port", value).apply() }
    var obdUsbBaud: Int
        get() = data.getInt("obd_usb_baud",115200).takeIf { it in ObdUsbProfiles.baudRates } ?: 115200
        set(value) { require(value in ObdUsbProfiles.baudRates); data.edit().putInt("obd_usb_baud",value).apply() }
    var obdDataset: String
        get() = data.getString("obd_dataset", "Ford-F-150").orEmpty()
        set(value) { data.edit().putString("obd_dataset", value).apply() }
    var obdYear: Int
        get() = data.getInt("obd_year", 2000)
        set(value) { data.edit().putInt("obd_year", value).apply() }
    var serverUrl: String
        get() = connection.url
        internal set(value) {
            data.edit().putString("server", value.trim().trimEnd('/')).putBoolean("test_server_override", true).apply()
        }
    var token: String
        get() = connection.token
        internal set(value) { data.edit().putString("token", value.trim()).apply() }
}

/** Only app-authored recovery messages can be shown verbatim. */
internal fun Exception.userMessage(fallback: String): String = message?.takeIf { it in userFacingErrors } ?: fallback

private val userFacingErrors = setOf(
    ObdScriptRuntimeException.MESSAGE,
    "Stop the active adapter operation first.",
    "Adapter or account changed. Reopen adapter setup.",
    "The selected adapter changed. Reopen adapter setup.",
    "The installed package changed. Collect evidence again.",
    "The previous adapter connection is still closing. Start a fresh check.",
    "The OBD adapter is already in use",
    "The phone changed Wi-Fi networks. Start a fresh test.",
    "The private fix expired or was withdrawn.",
    "Could not save this setup on the phone. Retry saving the result.",
    "The private archive could not be verified. Retry sending the same result.",
    "Trial signing trust has not been provisioned",
    CameraAccess.busy,
    CameraAccess.releaseFailed,
    "Enable voice input before recording video with audio",
    "Check recording space before starting video",
    "Saved in Library. Choose an open chat to attach this file.",
    "Speech volume is muted. Your written answer is kept; turn up the speech volume",
    "Action already accepted",
    "Allow camera access using Camera access, then repeat the command",
    "Allow microphone access",
    "Allow nearby devices access for headset Wi-Fi",
    "Allow nearby devices access for the headset",
    "Allow screen capture using Screen access, then repeat the command",
    "Android English is unavailable",
    "Android callback",
    "Android could not hear your question. Repeat it or choose Vosk",
    "Android could not read the audio question. Repeat it or choose Vosk",
    "Android recognition timed out. Repeat your question or choose Vosk",
    "Another app interrupted speech playback",
    "Another app is using audio",
    "Answer playback interrupted",
    "Answer playback stopped",
    "Attachment unavailable",
    "Capture already in progress",
    "Capture canceled",
    "Choose a photo source",
    "Conflicting photo fragments",
    "Connection closed",
    "Connection interrupted. Your draft is saved",
    "Corrupt audio recording",
    "Corrupt headset photo packet",
    "Corrupt headset response",
    "Could not apply the speech rate",
    "Could not connect the headset",
    "Could not enable headset notifications",
    "Could not enable headset responses",
    "Could not extract a video frame",
    "Could not hear your question on the phone. Repeat it or choose OpenAI in settings",
    "Could not open the microphone",
    "Could not read headset services",
    "Could not read the photo",
    "Could not record audio. The video was not saved",
    "Could not record video with audio",
    "Could not save the cleaned video",
    "Could not save the server address",
    "Could not send the headset command",
    "Could not send the question. Your draft is saved",
    "Could not send the result. Your file is saved",
    "Could not speak the answer. Check the English voice",
    "Could not start speech synthesis. Install an English voice in Android settings",
    "Could not start the AI voice service",
    "Dialog not found",
    "Download English (United States) in Android text-to-speech settings",
    "Enable Android location to connect to headset Wi-Fi",
    "Enable Bluetooth",
    "English speech synthesis did not respond. Check the voice in Android settings and tap Continue",
    "English speech synthesis error",
    "File unavailable",
    "Headset Wi-Fi disconnected. Originals are preserved",
    "Headset support is disabled",
    "Invalid AI service audio",
    "Invalid headset packet",
    "Invalid headset packet length",
    "Invalid photo fragment",
    "Invalid photo header",
    "Invalid photo size",
    "Invalid server response",
    "Label saved",
    "Multiple identical USB cameras are connected. Keep only one connected",
    "No English voice is available. Install English (United States) in Android text-to-speech settings",
    "No active video recording",
    "No headset camera channel",
    "No headset camera notifications",
    "No headset photo",
    "No headset response",
    "No matching dialogs",
    "No new headset file",
    "No screen image has arrived yet. Check screen sharing",
    "No valid confirmation is pending. Request deletion again",
    "Pair the headset in Bluetooth settings first",
    "Photo transfer is incomplete",
    "Photos are unavailable during video recording",
    "Playback canceled",
    "Reduce attachment count or size to use the AI voice service",
    "Say the label after a colon",
    "Screen sharing ended",
    "Screen sharing ended. Tap Continue",
    "Search for a dialog first, then say its number from the list",
    "Sending requires an explicit command",
    "Source unavailable",
    "Specify a file: the last photo or its number from the list",
    "Speech playback interrupted",
    "Speech playback timed out. The answer is on screen. Repeat your question",
    "Speech volume is muted. Turn it up using the volume button and repeat your question",
    "The AI service answer is too long",
    "The Android English model download is incomplete. Connect to the internet and check again",
    "The English voice is unavailable",
    "The USB camera disconnected. Connect it and repeat the command",
    "The USB camera does not support resolutions up to 1280\u00d7720",
    "The audio question is empty. Repeat your question",
    "The camera does not support 720p recording",
    "The camera does not support audio synchronization",
    "The device action expired",
    "The dialog changed",
    "The file has no video",
    "The file has not been cleaned yet and cannot be sent",
    "The headset camera is unavailable",
    "The headset created multiple files. Import stopped; originals are preserved",
    "The headset did not provide a file list",
    "The headset file list is too large",
    "The headset file transfer is incomplete",
    "The headset is not connected",
    "The headset packet is too large",
    "The headset photo is corrupt",
    "The headset photo is too large",
    "The headset queue is full",
    "The headset recording is too large",
    "The headset returned an invalid Wi-Fi name",
    "The headset sent an invalid photo",
    "The image is stale. Check the source",
    "The microphone does not support 16 kHz recording",
    "The microphone is in use by another app",
    "The microphone is unavailable. Check permissions and tap Continue",
    "The microphone stopped sending audio",
    "The phone cannot keep up with speech recognition. Restart listening",
    "The previous request was interrupted or is still running. Your draft is saved; ask a new question",
    "The recording exceeds the size limit. The original remains on the headset",
    "The selected camera is unavailable",
    "The selected camera is unavailable. Connect it and tap Continue",
    "The server confirmation expired",
    "The server returned an answer for a different request",
    "The server returned an empty answer",
    "The server returned an invalid response. Try again or contact your administrator",
    "The source did not provide a photo",
    "The video exceeds two minutes",
    "The video has no audio",
    "The video has no frames",
    "This device does not support video with AAC audio",
    "This headset does not support the E12/GlassX camera",
    "This phone does not support the AI voice service",
    "This photo is unavailable in the current dialog. Attach the photo you need",
    "This source does not support video",
    "This source does not support video recording",
    "Too many frames",
    "Too many headset files",
    "Unknown camera timestamps",
    "Unknown device action",
    "Unknown server event",
    "Unsupported AI service audio",
    "Unsupported Android version",
    "Unsupported image format",
    "Unsupported setting",
    "Video exceeded the size limit",
    "Video is already recording",
    "The selected source does not support video. Choose a shared camera in Devices",
    "You can attach up to four files per message",
)
