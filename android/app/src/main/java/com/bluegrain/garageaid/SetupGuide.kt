package com.bluegrain.garageaid

import android.Manifest
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class SetupPage(val title: String, val explanation: String, val panel: Int)
internal val setupPages = listOf(
    SetupPage("Let’s get you ready.", "I’m your setup guide. I’ll explain each choice and help you work hands-free. Gemini is selected automatically, with Vosk recognition on your phone when Gemini is unavailable. Your server access is already set up.", 0),
    SetupPage("What should I answer to?", "Give me a name of your own for wake phrases and voice hints. Speech and replies use English. You can change the name later in Settings.", 1),
    SetupPage("Show me your point of view.", "Choose one camera for both photos and video. The rear camera is suggested for parts and markings. Captures stay on your phone; sending them for analysis is a separate action. Change your default later in Devices.", 2),
    SetupPage("Let’s set up microphone access.", "Allow the microphone for wake phrases, spoken questions and video narration. Allowing access does not start listening. You’ll start GarageAid yourself after setup.", 1),
    SetupPage("Keep the useful moments.", "Video includes your phone’s microphone audio. Recording ends at the first of the two limits below. Ready clips stay in Media until you send or delete them. You can change these limits later in Settings.", 3),
    SetupPage("All set. Let’s get to work.", "Review what we chose together. Finishing setup does not start your microphone or camera. Start listening when you are ready, then say your wake phrase.", 0),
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

@Composable internal fun SetupGuide(prefs: GarageAidPreferences, onComplete: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(prefs.setupStep) }
    var name by remember { mutableStateOf(prefs.setupNameDraft) }
    var camera by remember { mutableStateOf(prefs.setupCameraDraft) }
    var seconds by remember { mutableIntStateOf(prefs.recordingSeconds) }
    var mib by remember { mutableIntStateOf(prefs.recordingMiB) }
    var cameras by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var gemini by remember { mutableStateOf<Boolean?>(null) }
    var question by remember { mutableStateOf(prefs.setupQuestionDraft) }
    var reply by remember { mutableStateOf("") }
    var conversation by remember { mutableStateOf(prefs.setupConversation) }
    var busy by remember { mutableStateOf(false) }
    var questionJob by remember { mutableStateOf<Job?>(null) }
    var questionRevision by remember { mutableIntStateOf(0) }
    var speakerReady by remember { mutableStateOf(false) }
    var accessRevision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val guideScroll = rememberScrollState()
    var displayedStep by remember { mutableIntStateOf(step) }
    var displayedConversation by remember { mutableStateOf(conversation) }
    LaunchedEffect(step, reply, conversation) {
        val changedStep = displayedStep != step
        val changedConversation = displayedConversation != conversation
        displayedStep = step; displayedConversation = conversation
        if (changedStep || !changedConversation && reply.isBlank()) guideScroll.scrollTo(0)
        else snapshotFlow { guideScroll.maxValue }.collectLatest { guideScroll.animateScrollTo(it) }
    }
    val client = remember { SetupGuideClient(context, prefs) }
    val speaker = remember { EnglishSpeaker(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { accessRevision++ }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) accessRevision++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val microphoneAllowed = remember(accessRevision) { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    fun openAccessSettings() { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
    DisposableEffect(Unit) { onDispose { client.close(); speaker.close() } }
    LaunchedEffect(Unit) { speakerReady = runCatching { speaker.initialize(); speaker.configure(prefs.ttsVoice, prefs.ttsRate); true }.getOrDefault(false) }
    LaunchedEffect(Unit, accessRevision) {
        cameras = runCatching { CameraSource.cameras(context) + UsbCameraSource.cameras(context) }.getOrDefault(emptyList())
        if (camera.isBlank()) {
            camera = cameras.firstOrNull { it.second.startsWith("Rear") }?.first ?: cameras.firstOrNull()?.first.orEmpty()
            if (camera.isNotBlank()) prefs.setupCameraDraft = camera
        }
        gemini = client.available()
    }
    fun cancelQuestion() { questionRevision++; questionJob?.cancel(); questionJob = null; busy = false }
    fun move(next: Int) { cancelQuestion(); step = next.coerceIn(0, 5); prefs.setupStep = step; reply = "" }
    androidx.activity.compose.BackHandler(step > 0) { move(step - 1) }
    val page = setupPages[step].let { page -> if(!prefs.aiAccess) when(step) {
        0 -> page.copy(explanation = "I’m your local setup guide. I’ll explain each choice and help you work with touch controls and local voice commands. AI assistance is not enabled for this account. Gemini remains the automatic preference if AI access becomes available; Vosk recognizes local commands on your phone.")
        3 -> page.copy(explanation = "Allow the microphone for local wake phrases, capture commands and video narration. Allowing access does not start listening. You’ll enable local voice commands yourself after setup.")
        else -> page
    } else page }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        WorkspaceTopBar(onBack = if(step > 0) ({ move(step - 1) }) else null)
        PageBar(name.takeIf(AssistantName::valid)?.let(AssistantName::normalize) ?: prefs.helperName, if (step > 0) ({ move(step - 1) }) else null, "Your setup guide") {
            GarageAidIconButton(R.drawable.ui_mic, "Read this step aloud", {
                scope.launch { runCatching { check(speakerReady); speaker.speak(page.explanation) }
                    .onFailure { reply = "Spoken explanation is unavailable. You can read every step here." } }
            })
        }
        LinearProgressIndicator(progress = { (step + 1) / 6f }, modifier = Modifier.fillMaxWidth())
        Text(when (gemini) { true -> "Gemini AI · Vosk on standby"; false -> "Local guide · Vosk available on your phone"; null -> "Checking Gemini · local guide available" },
            style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 24.dp, vertical = 10.dp))
        Column(Modifier.weight(1f).verticalScroll(guideScroll).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val atlas = remember { BitmapFactory.decodeResource(context.resources, R.drawable.setup_atlas) }
            val panel = remember(page.panel) { val w = atlas.width / 2; val h = atlas.height / 2; Bitmap.createBitmap(atlas, page.panel % 2 * w, page.panel / 2 * h, w, h) }
            Image(panel.asImageBitmap(), "Illustration explaining ${page.title.lowercase()}", Modifier.fillMaxWidth().height(160.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp)), contentScale = ContentScale.Fit)
            Text("${step + 1} of 6", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(page.explanation, style = MaterialTheme.typography.bodyMedium)
            when (step) {
                1 -> {
                    AssistantNameInput(name, { name = it; prefs.setupNameDraft = it })
                }
                2 -> {
                    cameras.forEach { (id, label) -> Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(camera == id, { camera = id; prefs.setupCameraDraft = id }); Text(label)
                    } }
                    if (cameras.isEmpty()) Text("No camera is available yet. Connect a camera or allow camera access. You can continue with text.")
                    Text("Setup choice: ${cameras.firstOrNull { it.first == camera }?.second ?: camera.ifBlank { "Not selected" }}. Finish setup applies this default and starts no capture.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { launcher.launch(arrayOf(Manifest.permission.CAMERA)) }) { Text("Find and allow cameras") }
                    TextButton(onClick = ::openAccessSettings) { Text("Manage camera access in Android settings") }
                    Text("One selection is used for photos and video. You can ask to switch cameras later; AI can inspect available views when needed.", style = MaterialTheme.typography.bodySmall)
                }
                3 -> {
                    Text(if (microphoneAllowed) "Microphone: Allowed" else "Microphone: Not allowed", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { launcher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }, enabled = !microphoneAllowed, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (microphoneAllowed) "Microphone allowed" else "Allow microphone")
                    }
                    if (!microphoneAllowed) {
                        Text("You can continue with text. If Android no longer asks for access, open Android settings, then choose Permissions → Microphone.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = ::openAccessSettings) { Text("Open Android settings") }
                    }
                    Text("Camera and notifications", style = MaterialTheme.typography.titleMedium)
                    Text("Camera access lets you take photos and video when you ask. Notifications show when listening is active. You can allow these later.", style = MaterialTheme.typography.bodyMedium)
                    val permissions = buildList { add(Manifest.permission.CAMERA to "Camera"); if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS to "Notifications") }
                    permissions.forEach { (permission, label) ->
                        val granted = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f)); OutlinedButton(onClick = { launcher.launch(arrayOf(permission)) }, enabled = !granted) { Text(if (granted) "Allowed" else "Allow $label") }
                        }
                    }
                    TextButton(onClick = ::openAccessSettings) { Text("Manage app permissions") }
                    Text("Typed questions send text; spoken questions sent to Gemini include their audio. Wake recognition stays local. Only media you attach or explicitly ask AI to inspect is sent. Vosk recognizes speech on your phone; it does not answer AI questions offline. Change access later in Android settings.", style = MaterialTheme.typography.bodySmall)
                }
                4 -> {
                    Text("Current limits: $seconds seconds / $mib MiB. Defaults are 120 seconds and 200 MiB.", style = MaterialTheme.typography.bodySmall)
                    Text("Maximum clip length")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(30, 60, 120).forEach { value -> FilterChip(seconds == value, { seconds = value; prefs.recordingSeconds = value }, { Text("$value sec") }) } }
                    Text("Maximum file size")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(50, 100, 200).forEach { value -> FilterChip(mib == value, { mib = value; prefs.recordingMiB = value }, { Text("$value MiB") }) } }
                }
                5 -> {
                    listOf("Helper" to name, "Voice" to (if(prefs.aiAccess) "Gemini AI with Vosk fallback" else "Vosk local commands"), "Photo & video camera" to (cameras.firstOrNull { it.first == camera }?.second ?: "Choose later"), "Recording" to "$seconds seconds / $mib MiB", "Server" to "Preconfigured").forEach { (label, value) -> Text("$label: $value") }
                    TextButton(onClick = { move(1) }) { Text("Review helper name") }
                    Text(if (microphoneAllowed) "Microphone: Allowed" else "Microphone: Not allowed · use text or allow access later")
                    TextButton(onClick = { move(3) }) { Text("Review microphone access") }
                    Text(if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) "Camera access: Allowed" else "Camera access: Not allowed · allow access before capture")
                    TextButton(onClick = { move(2) }) { Text("Review shared camera") }
                    TextButton(onClick = { move(4) }) { Text("Review recording limits") }
                    Text("Say: $name, wake up.", style = MaterialTheme.typography.titleMedium)
                }
            }
            val history = JSONArray(conversation)
            for (index in 0 until history.length()) {
                val entry = history.getJSONObject(index)
                Text("You asked: ${entry.getString("question")}", style = MaterialTheme.typography.bodyMedium)
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                    Text(entry.getString("answer"), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (reply.isNotBlank()) Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) { Text(reply, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                cancelQuestion()
                if (step == 1) { name = AssistantName.normalize(name); prefs.helperName = name; prefs.setupNameDraft = name }
                if (step == 5) { prefs.helperName = name; if (camera.isNotBlank()) prefs.setConfiguredCamera(camera); prefs.recordingSeconds = seconds; prefs.recordingMiB = mib; prefs.finishSetup(); onComplete() }
                else move(step + 1)
            }, enabled = step !in listOf(1, 5) || AssistantName.valid(name), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text(if (step == 0) "Let’s set up" else if (step == 5) "Finish setup" else if (step == 3 && !microphoneAllowed) "Continue without microphone" else "Continue") }
            OutlinedTextField(question, { question = it.take(1000); prefs.setupQuestionDraft = question }, modifier = Modifier.fillMaxWidth(), label = { Text("Ask your setup guide") }, singleLine = false, trailingIcon = {
                IconButton(enabled = question.isNotBlank() && !busy, onClick = {
                    val asked = question; val questionId = UUID.randomUUID().toString()
                    val previousConversation = setupHistoryContext(conversation)
                    prefs.beginSetupQuestion(questionId, asked, step)
                    conversation = prefs.setupConversation; question = ""; reply = ""; busy = true
                    val askedStep = step; val revision = ++questionRevision
                    val draft = JSONObject().put("helper_name", name).put("camera", camera).put("recording_seconds", seconds).put("recording_mib", mib)
                        .put("microphone_allowed", microphoneAllowed)
                        .put("camera_allowed", ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                        .put("conversation", previousConversation)
                    questionJob = scope.launch {
                        try {
                            val available = client.available()
                            if (questionRevision == revision) gemini = available
                            val answer = client.ask(asked, askedStep, available, draft)
                            prefs.answerSetupQuestion(questionId, answer)
                            if (questionRevision == revision) { conversation = prefs.setupConversation; reply = "" }
                        }
                        catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                            prefs.answerSetupQuestion(questionId, "AI guidance is unavailable. Local guide: ${setupPages[askedStep].explanation} You can continue with the choices above. No action was repeated.")
                            if (questionRevision == revision) { gemini = false; conversation = prefs.setupConversation; reply = "" }
                        }
                        finally { if (questionRevision == revision) { busy = false; questionJob = null } }
                    }
                }) { if (busy) CircularProgressIndicator(Modifier.size(20.dp)) else GarageAidIcon(R.drawable.ui_send, "Ask guide") }
            })
        }
    }
    }
}
