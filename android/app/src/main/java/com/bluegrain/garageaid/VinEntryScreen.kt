package com.bluegrain.garageaid

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

@Composable internal fun VinReview(value: String, source: String, current: String, change: (String) -> Unit, apply: () -> Unit, rescan: () -> Unit, cancel: () -> Unit) {
    var acknowledged by remember(value) { mutableStateOf(false) }
    val warning = VinText.warning(value)
    androidx.activity.compose.BackHandler(onBack = cancel)
    Column(Modifier.fillMaxSize()) {
        PageBar("Review VIN", cancel)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Check every character", style = MaterialTheme.typography.headlineSmall)
            Text("$source. This is text you supplied, not verified vehicle or ECU identity.")
            OutlinedTextField(value, { change(VinText.normalize(it)) }, label = { Text("Detected or entered VIN") }, singleLine = true, isError = !VinText.valid(value), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "VIN candidate" })
            if (warning != null) Text(warning, color = MaterialTheme.colorScheme.error)
            if (warning != null && VinText.valid(value)) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(acknowledged, { acknowledged = it }); Text("I checked the VIN against the original marking", modifier = Modifier.weight(1f))
            }
            if (current.isNotBlank() && current != value) Text("Current VIN: $current. Confirming replaces it in your draft.")
            Text("Save car applies the draft to your saved profile. Existing OBD sessions keep their original identity.", style = MaterialTheme.typography.bodySmall)
            Button(apply, enabled = VinText.valid(value) && (warning == null || acknowledged), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (current.isNotBlank() && current != value) "Replace VIN in draft" else "Use VIN in draft") }
            OutlinedButton(rescan, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Rescan") }
            TextButton(cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel") }
        }
    }
}

@Composable internal fun VinScannerScreen(prefs: GarageAidPreferences, candidate: (String, String) -> Unit, manual: () -> Unit, cancel: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var running by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf("Point at the dashboard VIN plate or door label. Keep all 17 characters inside the frame.") }
    var session by remember { mutableStateOf<VinCamera?>(null) }
    var opening by remember { mutableStateOf<Job?>(null) }
    var delivered by remember { mutableStateOf(false) }
    var sharedCamera by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = if (granted) "Camera access allowed. Tap Start scanning when ready." else "Camera access denied. Allow it in Android settings, or enter the VIN manually."
    }
    fun stop() { opening?.cancel(); opening = null; session?.close(); session = null; running = false }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { stop(); message = "Scan paused. Your car draft is kept. Tap Start scanning to continue." } }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); stop() }
    }
    androidx.activity.compose.BackHandler { stop(); cancel() }
    val runtime by GarageAidRuntime.state.collectAsState()
    if (sharedCamera) { CameraRecovery(prefs, runtime) { sharedCamera = false }; return }
    Column(Modifier.fillMaxSize()) {
        PageBar("Scan VIN", { stop(); cancel() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Frame the VIN", style = MaterialTheme.typography.headlineSmall)
            Text("Camera text is processed on this phone with bundled ML Kit. Scanner images and video are not saved or uploaded. Google receives SDK performance and usage metrics.")
            Text("Uses your shared photo/video camera. Change it in Shared camera and access.", style = MaterialTheme.typography.bodySmall)
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).border(1.dp, MaterialTheme.colorScheme.outline), contentAlignment = Alignment.Center) {
                frame?.let { Image(it.asImageBitmap(), "Live camera preview", Modifier.fillMaxSize()) }
                Box(Modifier.fillMaxWidth(0.9f).fillMaxHeight(1f / 3f).border(2.dp, MaterialTheme.colorScheme.primary))
                if (frame == null) Text("Camera preview", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton({ stop(); message = "Scan paused. Your car draft is kept." }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Pause scanning") }
            } else Button({
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.CAMERA)
                else {
                    delivered = false; running = true; message = "Scanning. Hold the VIN steady inside the frame."
                    opening = scope.launch {
                        try {
                            val camera = VinCamera(context, lifecycle, prefs, { frame = it }, { message = it }, { vin ->
                                if (!delivered) {
                                    delivered = true
                                    view.announceForAccessibility("VIN detected. Review the characters.")
                                    runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).also { tone -> tone.startTone(ToneGenerator.TONE_PROP_ACK, 180); android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tone.release() }, 250) } }
                                    candidate(vin, "Camera scan")
                                }
                            }, { message = it; running = false })
                            session = camera; camera.start()
                        } catch (e: Exception) { currentCoroutineContext().ensureActive(); stop(); message = e.userMessage("Could not open the camera. Check access or enter the VIN manually.") }
                    }
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Start scanning") }
            TextButton({ stop(); sharedCamera = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Shared camera and access") }
            TextButton({ openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Android camera permissions") }
            OutlinedButton({ stop(); manual() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Enter VIN manually") }
            TextButton({ stop(); cancel() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        }
    }
}

@Composable internal fun VinEntryTools(prefs: GarageAidPreferences, candidate: (String, String) -> Unit, scan: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var explainSpeech by remember { mutableStateOf(false) }
    var dictating by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val stop = remember { AtomicBoolean(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed -> message = if (allowed) "Microphone access allowed. Tap Start dictation when ready." else "Microphone access denied. Type or paste your VIN, or allow access in Android settings." }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { job?.cancel(); dictating = false } }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); job?.cancel() }
    }
    OutlinedButton(scan, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Scan VIN with camera") }
    OutlinedButton({
        val text = clipboard.getText()?.text.orEmpty()
        if (text.isBlank()) message = "The clipboard has no text. Copy a VIN first." else if (text.length > 256) message = "Clipboard text is too long for a VIN. Copy just the 17 characters." else candidate(VinText.normalize(text), "Pasted text")
    }, enabled = !dictating, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Paste VIN") }
    OutlinedButton({ explainSpeech = !explainSpeech }, enabled = !dictating, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Dictate VIN") }
    if (explainSpeech) {
        Text("Dictation uses bundled Vosk on this phone. Audio is not saved or sent. Say one character at a time; use Alpha, Bravo, Charlie for letters and Zero to Nine for digits. Check every character afterwards.")
        if (dictating) {
            Text(transcript.ifBlank { "Listening for VIN characters…" }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Button({ stop.set(true) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Finish dictation") }
            TextButton({ job?.cancel(); dictating = false; message = "Dictation cancelled. Your VIN is unchanged." }) { Text("Cancel dictation") }
        } else Button({
            if (GarageAidRuntime.state.value.activity != InteractionActivity.IDLE) { message = "Wait for the assistant to finish its current action before dictating."; return@Button }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.RECORD_AUDIO)
            else {
                val account = prefs.accountKey
                stop.set(false); dictating = true; transcript = ""; message = ""
                job = scope.launch {
                    try {
                        val spoken = VinDictation.listen(context, stop) { partial -> scope.launch { transcript = partial } }
                        if (prefs.accountKey == account) {
                            val value = VinText.dictated(spoken)
                            if (value == null) message = "Some words were unclear. Try again, or type/paste the VIN. Heard: $spoken"
                            else candidate(value, "Local dictation")
                        }
                    } catch (e: Exception) { currentCoroutineContext().ensureActive(); message = e.userMessage("Dictation unavailable. Type or paste the VIN, or try again.") }
                    finally { dictating = false }
                }
            }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Start dictation") }
        TextButton({ openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) { Text("Android microphone permissions") }
    }
    if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
