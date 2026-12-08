package com.bluegrain.garageaid

import android.Manifest
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.abs

@Composable internal fun VoiceCheck(prefs: GarageAidPreferences, state: GarageAidState, typeInstead: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val revision = readinessRevision()
    val scope = rememberCoroutineScope()
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val allowed = remember(revision) { TaskReadiness.microphoneAllowed(context) }
    val muted = remember(revision) { audio.isMicrophoneMute }
    val outputMuted = remember(revision) { audio.isStreamMute(GarageAidSpeechAudio.volumeStream) || audio.getStreamVolume(GarageAidSpeechAudio.volumeStream) == 0 }
    var result by rememberSaveable { mutableStateOf("Not started") }
    var playback by rememberSaveable { mutableStateOf("Not tested") }
    var denied by rememberSaveable { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var level by remember { mutableFloatStateOf(0f) }
    val latest by rememberUpdatedState(state)
    LaunchedEffect(state.activity) { if (speaking && state.activity != InteractionActivity.IDLE) job?.cancel() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> denied = !granted }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    // Backgrounding or leaving this child screen releases any explicitly requested test.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) job?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxSize()) {
        PageBar("Check voice", dismiss)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Test input and speech separately. A short microphone test stays on this phone and uploads no audio.")
            Text("Microphone permission: ${if (allowed) "Allowed" else "Not allowed"}\nAndroid microphone mute: ${if (muted) "On" else "No mute reported"}\nInput test: $result\nSpeech output: ${if (outputMuted) "Muted" else playback}")
            if (state.voiceFallback) Text("Vosk local commands are active while Gemini is unavailable. Vosk cannot provide offline AI answers. Your Gemini preference and accepted work are kept.")
            if (!allowed) Button(onClick = {
                if (denied) openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) else permission.launch(Manifest.permission.RECORD_AUDIO)
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (denied) "Open app permissions" else "Allow microphone") }
            if (muted) TextButton(onClick = { openRecoverySettings(context, Settings.ACTION_PRIVACY_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open microphone privacy settings") }
            if (testing) {
                LinearProgressIndicator(progress = { level.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("Listening for input · Up to 5 seconds", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Stop test") }
            } else Button(enabled = allowed && !muted && !speaking && state.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING), onClick = {
                testing = true; result = "Listening…"; level = 0f
                job = scope.launch {
                    var detected = false
                    try {
                        if (latest.running && !latest.textOnly) {
                            // Observe the service's existing shared stream; never open a second input.
                            repeat(50) { if (!latest.running || latest.textOnly) error("Voice input stopped. Start a new test when ready."); level = latest.audioLevel; detected = detected || level > 0.015f; delay(100) }
                        } else withContext(Dispatchers.IO) {
                            AndroidVoiceMicrophone(context) {}.use { microphone ->
                                microphone.start()
                                try {
                                    val samples = ShortArray(1600)
                                    val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                                    while (isActive && android.os.SystemClock.elapsedRealtime() < deadline) {
                                        if (latest.running && !latest.textOnly) error("Voice input started. Use its shared stream in a new test.")
                                        val count = microphone.read(samples)
                                        check(count > 0) { "Microphone input unavailable" }
                                        val observed = (0 until count).maxOf { abs(samples[it].toInt()) } / 32768f
                                        withContext(Dispatchers.Main) { level = observed; detected = detected || observed > 0.015f }
                                    }
                                } finally { microphone.stop() }
                            }
                        }
                        result = if (detected) "Input detected · Speech accuracy not tested" else "No input detected · Try speaking closer to the phone"
                    } catch (e: CancellationException) { result = "Stopped · No audio uploaded"; throw e }
                    catch (_: Exception) { result = "Input unavailable. Check Android microphone access and other apps, then retry." }
                    finally { testing = false; level = 0f }
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Test microphone") }
            OutlinedButton(enabled = !testing && !speaking && state.activity == InteractionActivity.IDLE && !outputMuted, onClick = {
                speaking = true
                job = scope.launch {
                    val speaker = EnglishSpeaker(context)
                    try { speaker.initialize(); speaker.configure(prefs.ttsVoice, prefs.ttsRate); speaker.speak("GarageAid voice test."); playback = "Playback completed" }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { playback = "Playback unavailable · Check English voice and volume" }
                    finally { speaker.close(); speaking = false }
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (speaking) "Playing test voice…" else "Play test voice") }
            if (outputMuted) TextButton(onClick = { openRecoverySettings(context, Settings.ACTION_SOUND_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open sound settings") }
            TextButton(onClick = { job?.cancel(); typeInstead() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Type instead") }
        }
    }
}
