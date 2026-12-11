package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class SetupPage(val title: String, val explanation: String)
internal val setupPages = listOf(
    SetupPage("Let’s get you ready.", "I’m your setup guide. I’ll explain each choice and help you work hands-free. Gemini is selected automatically, with Vosk recognition on your phone when Gemini is unavailable. Your server access is already set up."),
    SetupPage("What should I answer to?", "Give me a name of your own for wake phrases and voice hints. Speech and replies use English. You can change the name later in Settings."),
    SetupPage("Show me your point of view.", "Choose one camera for both photos and video. The rear camera is suggested for parts and markings. Captures stay on your phone; sending them for analysis is a separate action. Change your default later in Devices."),
    SetupPage("Let’s set up microphone access.", "Allow the microphone for wake phrases, spoken questions and video narration. Allowing access does not start listening. You’ll start GarageAid yourself after setup."),
    SetupPage("Keep the useful moments.", "Video includes your phone’s microphone audio. Recording ends at the first of the two limits below. Ready clips stay in Media until you send or delete them. You can change these limits later in Settings."),
    SetupPage("All set. Let’s get to work.", "Review what we chose together. Finishing setup does not start your microphone or camera. Start listening when you are ready, then say your wake phrase."),
)

/** Keep the complete local conversation; send only recent context within the server's byte limit. */
internal fun setupHistoryContext(conversation: String): JSONObject {
    val history = JSONArray(conversation)
    val recent = mutableListOf<JSONObject>()
    fun envelope() = JSONObject().put("recent_messages", JSONArray(recent)).put("older_messages_omitted", history.length() - recent.size)
    for (index in history.length() - 1 downTo 0) {
        recent.add(0, history.getJSONObject(index))
        if (envelope().toString().toByteArray(Charsets.UTF_8).size > 48_000) {
            recent.removeAt(0)
            break
        }
    }
    return envelope()
}

/** Separate question session: first-run/vehicle help is read-only; dongle help has foreground guide operations only. */
internal class SetupGuideClient(private val androidContext: Context, private val prefs: GarageAidPreferences, private val title: String = "First-run setup guide") : AutoCloseable {
    private val backend = BackendClient(prefs)
    private val availability = VoiceAvailability()
    private val device = UUID.randomUUID().toString()
    private val session = UUID.randomUUID().toString()
    private var initialized = false
    suspend fun available() = prefs.aiAccess && availability.check(true, android.os.SystemClock.elapsedRealtime()) {
        JSONObject(backend.json("/v1/voice")).getJSONObject("gemini_live").getBoolean("available")
    }
    suspend fun ask(question: String, step: Int, gemini: Boolean, context: JSONObject): String {
        return askContext(question, gemini, JSONObject().put("step", step).put("step_title", setupPages[step].title)
            .put("explanation", setupPages[step].explanation).put("draft_settings", context))
    }
    suspend fun askContext(question: String, gemini: Boolean, context: JSONObject, dongle: ObdConnectionState? = null): String {
        check(prefs.aiAccess) { "AI assistance is not enabled. The local guide and controls remain available." }
        if (!initialized) {
            backend.json("/v1/sessions", JSONObject().put("id", session).put("title", title).put("configuration", true))
            backend.json("/v1/device-events", JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", device).put("revision", 1).put("selected_session_id", session).put("kind", "select").put("expires_at", System.currentTimeMillis() / 1000 + 30))
            initialized = true
        }
        val deviceContext = context.put("setup_guide", dongle == null).put("obd_guide_only", dongle != null)
            .put("capabilities", JSONObject().put("obd_guide", dongle != null))
        // Dongle guidance has no camera tools. Do not delay it on unrelated camera enumeration.
        if (dongle == null) {
            val cameras = CameraInventory.context(androidContext, prefs)
            val selected = cameras.getString("selected")
            deviceContext.put("cameras", cameras).put("settings", JSONObject().put("source", selected).put("photo_source", selected)
                .put("video_source", selected.takeIf(::supportsVideo).orEmpty()))
        }
        val payload = JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", device).put("session_id", session).put("revision", 1)
            .put("text", question).put("audio", JSONObject.NULL).put("attachments", JSONArray()).put("device_context", deviceContext)
        if (gemini) payload.put("voice_provider", VoiceProvider.GEMINI_LIVE.name)
        var changed = false
        return try { backend.turn(payload, {}) { action ->
            checkNotNull(dongle) { "Initial setup guidance cannot execute device actions" }
            check(action.getString("name") == "obd.guide" && action.getLong("revision") == 1L &&
                action.getLong("expires_at") >= System.currentTimeMillis() / 1000) { "Guide request expired or unavailable" }
            val arguments = action.getJSONObject("arguments")
            val editing = arguments.optString("operation") != "status"
            if (editing && changed) JSONObject().put("error", "One guide step per question. Explain the current page and wait.")
            else {
                if (editing) changed = true
                try { ObdGuide.execute(prefs, action.getString("id"), arguments) }
                catch (e: Exception) { currentCoroutineContext().ensureActive(); JSONObject().put("error", e.userMessage("The guide changed. Review this page and ask again.")) }
            }
        }.getString("answer") }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); if (gemini) availability.failed(android.os.SystemClock.elapsedRealtime()); throw e }
    }
    override fun close() = backend.close()
}
