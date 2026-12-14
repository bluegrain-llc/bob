package com.bluegrain.garageaid.ui.phone

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

@Composable internal fun MediaCaptureScreen(
    prefs: GarageAidPreferences, video: Boolean, cameraLabel: String,
    back: () -> Unit, changeCamera: () -> Unit, browse: () -> Unit, saved: (LibraryDatabase.Media) -> Boolean, reviewSpace: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var capture by remember { mutableStateOf<LocalMediaCapture?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    val revision = readinessRevision()
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val cameraAllowed = remember(revision) { granted(Manifest.permission.CAMERA) }
    val microphoneAllowed = remember(revision) { granted(Manifest.permission.RECORD_AUDIO) }
    LaunchedEffect(owner, generation, cameraAllowed, prefs.accountKey) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!granted(Manifest.permission.CAMERA)) { awaitCancellation() }
            val current = LocalMediaCapture(context, owner, prefs, saved)
            capture = current
            try { current.start(); awaitCancellation() }
            finally { current.close(); if (capture === current) capture = null }
        }
    }
    val current = capture
    val locked = current?.busy == true || current?.recording == true
    fun startVideo() {
        if (TaskReadiness.storage(context, prefs).ready) current?.startVideo()
        else reviewSpace()
    }
    BackHandler { back() } // Leaving finalizes an accepted recording locally, including system Back.
    val title = if (!video) "Take photo" else if (context.usesPhoneActivities()) "Video" else "Record video"
    UiLocation(if (video) "/capture/video" else "/capture/photo", title, "Local camera viewfinder. Capture requires an explicit touch; files stay on this phone.")
    if (video && context.usesPhoneActivities()) {
        PhoneVideoViewfinder(prefs, cameraLabel, current, cameraAllowed, microphoneAllowed,
            back, changeCamera, browse, { generation++ }, ::startVideo)
        return
    }
    WorkspacePage(title, back) {
        Text(cameraLabel, style = MaterialTheme.typography.titleMedium)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val previewHeight = (maxWidth * .75f).coerceIn(180.dp, 360.dp)
            Box(Modifier.fillMaxWidth().height(previewHeight).clipToBounds()
                .background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                val frame = current?.preview
                if (frame != null) Image(frame.asImageBitmap(), "Live camera preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Text(if (!granted(Manifest.permission.CAMERA)) "Camera access required" else if(current?.error == true) "Camera unavailable" else if(current?.message?.startsWith("Video saved") == true) "Recording saved" else "Opening camera…", Modifier.padding(24.dp))
            }
        }
        if (current != null) Text(current.message, color = if(current.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
        CameraAccessRow(prefs.source, !locked)
        if(video) PermissionAccessRow("Microphone", "Audio is included only after you start recording.", Manifest.permission.RECORD_AUDIO, R.drawable.ui_mic, !locked)
        if(cameraAllowed && video) {
            var elapsed by remember { mutableLongStateOf(0L) }
            LaunchedEffect(current?.recording, current?.startedAt) {
                while (current?.recording == true) { elapsed = (android.os.SystemClock.elapsedRealtime() - current.startedAt) / 1000; delay(250) }
            }
            if(current?.recording == true) Text("Recording · ${elapsed / 60}:${(elapsed % 60).toString().padStart(2, '0')} · Limit ${prefs.recordingSeconds}s", style = MaterialTheme.typography.titleMedium)
            TaskAction({
                if (current?.recording == true) current.stopVideo()
                else if (microphoneAllowed) startVideo()
            }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = current != null && !current.busy && (current.recording || current.ready && microphoneAllowed), label = if (current?.recording == true) "Stop recording" else "Start recording", primary = true)
            Text("Video includes microphone audio. Leaving this screen stops and saves the recording.", style = MaterialTheme.typography.bodyMedium)
        } else if(cameraAllowed) {
            TaskAction({ current?.takePhoto() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = current?.ready == true && !current.busy, label = "Capture photo", primary = true)
        }
        if(granted(Manifest.permission.CAMERA) && current != null && !current.ready && !locked)
            TaskAction({ generation++ }, Modifier.fillMaxWidth().heightIn(min = 48.dp), label = "Reopen camera", primary = false)
        SettingRow(R.drawable.ui_photo, "Shared camera", cameraLabel, changeCamera, !locked)
    }
}

@Composable
private fun PhoneVideoViewfinder(
    prefs: GarageAidPreferences, cameraLabel: String, capture: LocalMediaCapture?,
    cameraAllowed: Boolean, microphoneAllowed: Boolean, back: () -> Unit,
    changeCamera: () -> Unit, browse: () -> Unit, retry: () -> Unit, startVideo: () -> Unit,
) {
    val recording = capture?.recording == true
    val saving = capture?.savingVideo == true
    val busy = capture?.busy == true
    var elapsed by remember { mutableLongStateOf(0) }
    LaunchedEffect(recording, capture?.startedAt) {
        if (recording) while (true) {
            elapsed = (android.os.SystemClock.elapsedRealtime() - capture.startedAt) / 1000
            delay(250)
        } else elapsed = 0
    }
    Column(Modifier.fillMaxSize()) {
        PageBar("Video", back)
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center) {
                val frame = capture?.preview
                when {
                    saving -> CircularProgressIndicator(Modifier.size(32.dp))
                    frame != null -> Image(frame.asImageBitmap(), "Live camera preview",
                        Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    !cameraAllowed -> Text("Camera access required", Modifier.padding(16.dp))
                    capture?.error != true -> Text(if (busy) "Starting camera…" else "Opening camera…", Modifier.padding(16.dp))
                }
                if (recording) Surface(Modifier.align(Alignment.TopCenter).padding(12.dp),
                    shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.inverseSurface) {
                    Text("%02d:%02d".format(elapsed / 60, elapsed % 60),
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.inverseOnSurface)
                }
            }
            if (!recording && !saving) {
                if (capture?.error == true) Text(capture.message, color = MaterialTheme.colorScheme.error)
                if (!cameraAllowed || prefs.source.startsWith("usb:") && capture?.error == true) {
                    CameraAccessRow(prefs.source, !busy)
                }
                if (cameraAllowed && !microphoneAllowed) PermissionAccessRow("Microphone",
                    "Allow microphone access to record video with audio.", Manifest.permission.RECORD_AUDIO, R.drawable.ui_mic)
                if (cameraAllowed && capture?.error == true) {
                    TaskAction(retry, label = "Reopen camera", primary = false)
                    SettingRow(R.drawable.ui_photo, "Shared camera", cameraLabel, changeCamera)
                }
            }
            if (cameraAllowed && microphoneAllowed && !saving) {
                // A labeled full-width button is the only active recording control.
                val label = if (recording) "Stop recording" else "Start recording"
                Button(onClick = { if (recording) capture?.stopVideo() else startVideo() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .uiHelp("$label on this phone.", localConsent = true, name = label)
                        .semantics { contentDescription = label },
                    enabled = capture != null && !busy && (recording || capture.ready),
                    colors = if (recording) ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) else ButtonDefaults.buttonColors()) {
                    Text(label)
                }
            }
            if (!recording && !saving && capture?.message?.startsWith("Video saved") == true) {
                TaskAction(browse, label = "Browse saved files", primary = false)
            }
        }
    }
}
