package com.bluegrain.garageaid

import android.Manifest
import android.content.Intent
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

/** Real AI questions use a separate read-only device context, never the running assistant. */
internal class SetupGuideClient(private val prefs: GarageAidPreferences, private val title: String = "First-run setup guide") : AutoCloseable {
    private val backend = BackendClient(prefs)
    private val availability = VoiceAvailability()
    private val device = UUID.randomUUID().toString()
    private val session = UUID.randomUUID().toString()
    private var initialized = false
    suspend fun available() = availability.check(true, android.os.SystemClock.elapsedRealtime()) {
        JSONObject(backend.json("/v1/voice")).getJSONObject("gemini_live").getBoolean("available")
    }
    suspend fun ask(question: String, step: Int, gemini: Boolean, context: JSONObject): String {
        return askContext(question, gemini, JSONObject().put("step", step).put("step_title", setupPages[step].title)
            .put("explanation", setupPages[step].explanation).put("draft_settings", context))
    }
    suspend fun askContext(question: String, gemini: Boolean, context: JSONObject): String {
        if (!initialized) {
            backend.json("/v1/sessions", JSONObject().put("id", session).put("title", title).put("configuration", true))
            backend.json("/v1/device-events", JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", device).put("revision", 1).put("selected_session_id", session).put("kind", "select").put("expires_at", System.currentTimeMillis() / 1000 + 30))
            initialized = true
        }
        val payload = JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", device).put("session_id", session).put("revision", 1)
            .put("text", question).put("audio", JSONObject.NULL).put("attachments", JSONArray())
            .put("device_context", context.put("setup_guide", true).put("capabilities", JSONObject()))
        if (gemini) payload.put("voice_provider", VoiceProvider.GEMINI_LIVE.name)
        return try { backend.turn(payload, {}) { error("Setup guidance cannot execute device actions") }.getString("answer") }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); if (gemini) availability.failed(android.os.SystemClock.elapsedRealtime()); throw e }
    }
    override fun close() = backend.close()
}

@Composable internal fun SetupGuide(prefs: GarageAidPreferences, onComplete: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(prefs.setupStep) }
    var name by remember { mutableStateOf(prefs.setupNameDraft) }
    var camera by remember { mutableStateOf(prefs.configuredCamera) }
    var seconds by remember { mutableIntStateOf(prefs.recordingSeconds) }
    var mib by remember { mutableIntStateOf(prefs.recordingMiB) }
    var cameras by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var gemini by remember { mutableStateOf<Boolean?>(null) }
    var question by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var questionJob by remember { mutableStateOf<Job?>(null) }
    var questionRevision by remember { mutableIntStateOf(0) }
    var speakerReady by remember { mutableStateOf(false) }
    var accessRevision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val guideScroll = rememberScrollState()
    LaunchedEffect(step, reply) {
        if (reply.isBlank()) guideScroll.scrollTo(0)
        else snapshotFlow { guideScroll.maxValue }.collectLatest { guideScroll.animateScrollTo(it) }
    }
    val client = remember { SetupGuideClient(prefs) }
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
        if (camera.isBlank()) camera = cameras.firstOrNull { it.second.startsWith("Rear") }?.first ?: cameras.firstOrNull()?.first.orEmpty()
        gemini = client.available()
    }
    fun cancelQuestion() { questionRevision++; questionJob?.cancel(); questionJob = null; busy = false }
    fun move(next: Int) { cancelQuestion(); step = next.coerceIn(0, 5); prefs.setupStep = step; reply = "" }
    androidx.activity.compose.BackHandler(step > 0) { move(step - 1) }
    val page = setupPages[step]
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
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
                        RadioButton(camera == id, { camera = id; prefs.setConfiguredCamera(id) }); Text(label)
                    } }
                    if (cameras.isEmpty()) Text("No camera is available yet. Connect a camera or allow camera access. You can continue with text.")
                    OutlinedButton(onClick = { launcher.launch(arrayOf(Manifest.permission.CAMERA)) }) { Text("Find and allow cameras") }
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
                    Text("Questions sent to Gemini include their audio; wake recognition stays local. You can change access later in Android settings.", style = MaterialTheme.typography.bodySmall)
                }
                4 -> {
                    Text("Maximum clip length")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(30, 60, 120).forEach { value -> FilterChip(seconds == value, { seconds = value; prefs.recordingSeconds = value }, { Text("$value sec") }) } }
                    Text("Maximum file size")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(50, 100, 200).forEach { value -> FilterChip(mib == value, { mib = value; prefs.recordingMiB = value }, { Text("$value MiB") }) } }
                }
                5 -> {
                    listOf("Helper" to name, "Voice" to "Gemini AI with Vosk fallback", "Photo & video camera" to (cameras.firstOrNull { it.first == camera }?.second ?: "Choose later"), "Recording" to "$seconds seconds / $mib MiB", "Server" to "Preconfigured").forEach { (label, value) -> Text("$label: $value") }
                    TextButton(onClick = { move(1) }) { Text("Review helper name") }
                    Text(if (microphoneAllowed) "Microphone: Allowed" else "Microphone: Not allowed · use text or allow access later")
                    TextButton(onClick = { move(3) }) { Text("Review microphone access") }
                    Text("Say: $name, wake up.", style = MaterialTheme.typography.titleMedium)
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
            OutlinedTextField(question, { question = it.take(1000) }, modifier = Modifier.fillMaxWidth(), label = { Text("Ask your setup guide") }, singleLine = false, trailingIcon = {
                IconButton(enabled = question.isNotBlank() && !busy, onClick = {
                    val asked = question; question = ""; busy = true
                    val askedStep = step; val revision = ++questionRevision
                    val draft = JSONObject().put("helper_name", name).put("camera", camera).put("recording_seconds", seconds).put("recording_mib", mib)
                    questionJob = scope.launch {
                        try {
                            val available = client.available()
                            if (questionRevision == revision) gemini = available
                            val answer = client.ask(asked, askedStep, available, draft)
                            if (questionRevision == revision) reply = answer
                        }
                        catch (_: Exception) { currentCoroutineContext().ensureActive(); if (questionRevision == revision) { gemini = false; reply = "AI guidance is unavailable. Local guide: ${setupPages[askedStep].explanation} You can continue with the choices above. No action was repeated." } }
                        finally { if (questionRevision == revision) { busy = false; questionJob = null } }
                    }
                }) { if (busy) CircularProgressIndicator(Modifier.size(20.dp)) else GarageAidIcon(R.drawable.ui_send, "Ask guide") }
            })
        }
    }
    }
}
