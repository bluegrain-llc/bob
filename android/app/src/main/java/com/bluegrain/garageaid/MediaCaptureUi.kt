package com.bluegrain.garageaid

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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

@Composable internal fun MediaCaptureScreen(
    prefs: GarageAidPreferences, video: Boolean, cameraLabel: String,
    back: () -> Unit, changeCamera: () -> Unit, browse: () -> Unit, saved: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var capture by remember { mutableStateOf<LocalMediaCapture?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var permissionRevision by remember { mutableIntStateOf(0) }
    var permissionMessage by remember { mutableStateOf("") }
    var pendingRecord by remember { mutableStateOf(false) }
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionMessage = ""
        if (Manifest.permission.CAMERA in result) permissionRevision++
        if (result[Manifest.permission.CAMERA] == false) permissionMessage = "Camera access is off. Allow it here or in Android settings to see the live view."
        else if (pendingRecord && result[Manifest.permission.RECORD_AUDIO] == true) capture?.startVideo()
        else if (pendingRecord) permissionMessage = "Microphone access is off. Allow it to record video with audio."
        pendingRecord = false
    }
    LaunchedEffect(owner, generation, permissionRevision, prefs.accountKey) {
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
    BackHandler { back() } // Leaving finalizes an accepted recording locally, including system Back.
    UiLocation(if(video) "/capture/video" else "/capture/photo", "Local camera viewfinder. Capture requires an explicit touch; files stay on this phone.")
    WorkspacePage(if (video) "Record video" else "Take photo", back) {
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
        if (permissionMessage.isNotBlank()) Text(permissionMessage, color = MaterialTheme.colorScheme.error)
        if (!granted(Manifest.permission.CAMERA)) {
            Button({ permissions.launch(arrayOf(Manifest.permission.CAMERA)) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Allow camera access") }
        } else if (video) {
            var elapsed by remember { mutableLongStateOf(0L) }
            LaunchedEffect(current?.recording, current?.startedAt) {
                while (current?.recording == true) { elapsed = (android.os.SystemClock.elapsedRealtime() - current.startedAt) / 1000; delay(250) }
            }
            if(current?.recording == true) Text("Recording · ${elapsed / 60}:${(elapsed % 60).toString().padStart(2, '0')} · Limit ${prefs.recordingSeconds}s", style = MaterialTheme.typography.titleMedium)
            Button({
                if (current?.recording == true) current.stopVideo()
                else if (granted(Manifest.permission.RECORD_AUDIO)) current?.startVideo()
                else { pendingRecord = true; permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
            }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = current != null && !current.busy && (current.recording || current.ready)) {
                Text(if (current?.recording == true) "Stop recording" else "Start recording")
            }
            Text("Video includes microphone audio. Leaving this screen stops and saves the recording.", style = MaterialTheme.typography.bodyMedium)
        } else {
            Button({ current?.takePhoto() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = current?.ready == true && !current.busy) { Text("Capture photo") }
        }
        if(granted(Manifest.permission.CAMERA) && current != null && !current.ready && !locked)
            OutlinedButton({ generation++ }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Reopen camera") }
        if(permissionMessage.isNotBlank()) OutlinedButton({
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Open Android settings") }
        OutlinedButton(changeCamera, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !locked) { Text("Change shared camera") }
        OutlinedButton(browse, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !locked) { Text("Browse saved files") }
    }
}
