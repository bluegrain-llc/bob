package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.ceil

private const val VoiceTestSeconds = 5
private const val VoiceTestIntervalMs = 100L
private const val VoiceInputThreshold = 0.015f

private enum class VoiceInputResult(val label: String, val detail: String? = null, val error: Boolean = false) {
    UNTESTED("Not tested"),
    LISTENING("Listening for input…", "Speak at your normal volume."),
    DETECTED("Input detected", "This test only measures sound level."),
    QUIET("No input detected", "Move closer to the phone and try again.", true),
    STOPPED("Test stopped", "You can run it again at any time."),
    UNAVAILABLE("Input unavailable", "Check Android microphone access, then try again.", true),
}

private enum class VoicePlaybackResult(val detail: String) {
    UNTESTED("Play a short sample of the app’s voice."),
    PLAYING("Playing sample…"),
    PLAYED("Sample played. Check the volume if you heard nothing."),
    UNAVAILABLE("Playback unavailable. Check the Android English voice and volume."),
}

@Composable internal fun VoiceCheck(prefs: GarageAidPreferences, state: GarageAidState, typeInstead: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val revision = readinessRevision()
    val scope = rememberCoroutineScope()
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val permission = remember(revision) { runCatching { TaskReadiness.microphoneAllowed(context) }.getOrNull() }
    val muted = remember(revision) { runCatching { audio.isMicrophoneMute }.getOrNull() }
    val access = AccessStatus.from(when {
        permission == false || muted == true -> false
        permission == true && muted == false -> true
        else -> null
    })
    val outputMuted = remember(revision) {
        audio.isStreamMute(GarageAidSpeechAudio.volumeStream) || audio.getStreamVolume(GarageAidSpeechAudio.volumeStream) == 0
    }
    var result by rememberSaveable { mutableStateOf(VoiceInputResult.UNTESTED) }
    var playback by rememberSaveable { mutableStateOf(VoicePlaybackResult.UNTESTED) }
    var peak by rememberSaveable { mutableFloatStateOf(0f) }
    var testing by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var level by remember { mutableFloatStateOf(0f) }
    var secondsLeft by remember { mutableIntStateOf(VoiceTestSeconds) }
    val latest by rememberUpdatedState(state)
    val recording = state.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)

    LaunchedEffect(state.activity, access, outputMuted) {
        val inputInterrupted = testing && (recording || access != AccessStatus.CONFIGURED)
        val playbackInterrupted = speaking && (state.activity != InteractionActivity.IDLE || outputMuted)
        if (inputInterrupted || playbackInterrupted) job?.cancel()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) job?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            job?.cancel()
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageBar("Check voice", dismiss)
        Column(
            Modifier.weight(1f).widthIn(max = 480.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            val detail = when {
                muted == true -> "Android microphone access is off. Turn it on in Privacy settings."
                permission == false -> "Allow microphone access in Android settings to run the test."
                access == AccessStatus.UNKNOWN -> "Check microphone permission in Android settings, then return here."
                else -> ""
            }
            Column {
                DeviceAccessRow("Microphone access", detail, access, R.drawable.ui_mic, enabled = !testing && !speaking) {
                    openRecoverySettings(context, if (muted == true) Settings.ACTION_PRIVACY_SETTINGS else Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                }
            }
            val visibleResult = if (testing) VoiceInputResult.LISTENING else result
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Microphone test", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("Speak for up to 5 seconds. No audio is uploaded.", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Input level", style = MaterialTheme.typography.labelMedium)
                        if (testing) Text("$secondsLeft s", style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                    VoiceInputMeter(if (access != AccessStatus.CONFIGURED) 0f else if (testing) level else peak)
                    if (access == AccessStatus.CONFIGURED) {
                        Column(Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                            Text(visibleResult.label, style = MaterialTheme.typography.bodyMedium,
                                color = if (visibleResult.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            visibleResult.detail?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (recording) Text("Finish recording to test the microphone.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            if (testing) job?.cancel()
                            else {
                                peak = 0f
                                level = 0f
                                secondsLeft = VoiceTestSeconds
                                result = VoiceInputResult.STOPPED
                                testing = true
                                job = scope.launch {
                                    try {
                                        val deadline = SystemClock.elapsedRealtime() + VoiceTestSeconds * 1000L
                                        fun sample(value: Float) {
                                            level = value
                                            peak = maxOf(peak, value)
                                            secondsLeft = ceil((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L) / 1000.0).toInt()
                                        }
                                        if (latest.running && !latest.textOnly) {
                                            // Observe the service's existing stream without opening another microphone.
                                            while (SystemClock.elapsedRealtime() < deadline) {
                                                check(latest.running && !latest.textOnly)
                                                sample(latest.audioLevel)
                                                delay(VoiceTestIntervalMs)
                                            }
                                        } else measureVoiceInput(context, deadline, { latest.running && !latest.textOnly }, ::sample)
                                        result = if (peak > VoiceInputThreshold) VoiceInputResult.DETECTED else VoiceInputResult.QUIET
                                    } catch (e: CancellationException) {
                                        peak = 0f
                                        throw e
                                    } catch (_: Exception) {
                                        peak = 0f
                                        result = VoiceInputResult.UNAVAILABLE
                                    } finally {
                                        testing = false
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        enabled = testing || access == AccessStatus.CONFIGURED && !speaking && !recording,
                    ) {
                        GarageAidIcon(if (testing) R.drawable.ui_stop else R.drawable.ui_mic, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(when {
                            testing -> "Stop test"
                            result == VoiceInputResult.UNTESTED -> "Test microphone"
                            else -> "Test again"
                        })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GarageAidIcon(R.drawable.ui_volume, modifier = Modifier.size(24.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Speech output", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    val visiblePlayback = if (speaking) VoicePlaybackResult.PLAYING else playback
                    Text(
                        if (outputMuted) "Speech volume is muted." else visiblePlayback.detail,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (outputMuted || visiblePlayback == VoicePlaybackResult.UNAVAILABLE) {
                            MaterialTheme.colorScheme.error
                        } else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    if (outputMuted) OutlinedButton(
                        onClick = { openRecoverySettings(context, Settings.ACTION_SOUND_SETTINGS) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = !testing && !speaking,
                    ) {
                        GarageAidIcon(R.drawable.ui_settings, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open sound settings")
                    } else OutlinedButton(
                        onClick = {
                            speaking = true
                            job = scope.launch {
                                val speaker = EnglishSpeaker(context)
                                try {
                                    speaker.initialize()
                                    speaker.configure(prefs.ttsVoice, prefs.ttsRate)
                                    speaker.speak("GarageAid voice test.")
                                    playback = VoicePlaybackResult.PLAYED
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    playback = VoicePlaybackResult.UNAVAILABLE
                                } finally {
                                    speaker.close()
                                    speaking = false
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = !testing && !speaking && state.activity == InteractionActivity.IDLE,
                    ) {
                        GarageAidIcon(R.drawable.ui_play, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(when {
                            speaking -> "Playing sample…"
                            playback == VoicePlaybackResult.PLAYED -> "Play again"
                            else -> "Play test voice"
                        })
                    }
                    if (!outputMuted && state.activity != InteractionActivity.IDLE) {
                        Text("Wait for the current voice or recording activity to finish.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (state.voiceFallback) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Local voice commands", style = MaterialTheme.typography.titleSmall)
                Text("Gemini is unavailable. Vosk can run local commands. AI answers resume when Gemini reconnects.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider()
        Box(Modifier.widthIn(max = 480.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 4.dp)) {
            TextButton(onClick = { job?.cancel(); typeInstead() }, modifier = Modifier.heightIn(min = 48.dp)) {
                GarageAidIcon(R.drawable.ui_keyboard, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Type instead")
            }
        }
    }
}

@Composable private fun VoiceInputMeter(level: Float) {
    val active = MaterialTheme.colorScheme.primary
    val track = active.copy(alpha = 0.26f)
    Canvas(Modifier.fillMaxWidth().height(30.dp)) {
        val segments = 24
        val gap = 3.dp.toPx().coerceAtMost(size.width / (segments * 2))
        val width = (size.width - gap * (segments - 1)) / segments
        val lit = ceil(level.coerceIn(0f, 1f) * segments).toInt()
        val corners = CornerRadius(2.dp.toPx().coerceAtMost(width / 2))
        repeat(segments) { index ->
            val height = size.height * (0.33f + 0.67f * index / (segments - 1))
            drawRoundRect(
                color = if (index < lit) active else track,
                topLeft = Offset(index * (width + gap), size.height - height),
                size = Size(width, height),
                cornerRadius = corners,
            )
        }
    }
}

private suspend fun measureVoiceInput(
    context: android.content.Context,
    deadline: Long,
    sharedInputStarted: () -> Boolean,
    sample: (Float) -> Unit,
) = withContext(Dispatchers.IO) {
    AndroidVoiceMicrophone(context) {}.use { microphone ->
        microphone.start()
        val samples = ShortArray(1600)
        while (isActive && SystemClock.elapsedRealtime() < deadline) {
            check(!sharedInputStarted())
            val count = microphone.read(samples)
            check(count > 0)
            val amplitude = (0 until count).maxOf { abs(samples[it].toInt()) } / 32768f
            withContext(Dispatchers.Main) { sample(amplitude) }
        }
    }
}
