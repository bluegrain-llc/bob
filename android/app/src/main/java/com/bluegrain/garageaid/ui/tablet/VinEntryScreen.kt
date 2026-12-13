package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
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

@Composable internal fun VinReview(value: String, source: String, current: String, change: (String) -> Unit, apply: () -> Unit, rescan: () -> Unit, cancel: () -> Unit) {
    UiLocation("${LocalUiBasePath.current}/vin-review", "Review VIN", "Review and correct recognized VIN characters before explicitly applying them.")
    var acknowledged by remember(value) { mutableStateOf(false) }
    val warning = VinText.warning(value)
    androidx.activity.compose.BackHandler(onBack = cancel)
    Column(Modifier.fillMaxSize()) {
        PageBar("Review VIN", cancel, onUp = cancel)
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
        }
        EditorFooter {
            EditorAction(cancel, label = "Cancel")
            EditorAction(rescan, label = "Rescan")
            val enabled = VinText.valid(value) && (warning == null || acknowledged)
            if (current.isNotBlank() && current != value) {
                EditorAction(apply, label = "Replace VIN in draft", text = "Replace VIN", enabled = enabled,
                    style = EditorActionStyle.Primary)
            } else {
                EditorAction(apply, label = "Use VIN in draft", text = "Use VIN", enabled = enabled,
                    style = EditorActionStyle.Primary)
            }
        }
    }
}

@Composable internal fun VinScannerScreen(
    prefs: GarageAidPreferences, candidate: (String, String) -> Unit, cancel: () -> Unit, photoOnly: Boolean = false,
) {
    UiLocation("${LocalUiBasePath.current}/vin-scanner", if (photoOnly) "Read VIN from image" else "Scan VIN", "Live local VIN scanner and image review. Opening starts the shared camera; Android access and applying characters remain local.")
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var running by remember { mutableStateOf(false) }
    var readingPhoto by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf("Keep all 17 VIN characters inside the frame.") }
    var session by remember { mutableStateOf<VinCamera?>(null) }
    var opening by remember { mutableStateOf<Job?>(null) }
    var photoJob by remember { mutableStateOf<Job?>(null) }
    var delivered by remember { mutableStateOf(false) }
    var sharedCamera by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }
    var resumeOnStart by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf(false) }
    fun stopCamera() { opening?.cancel(); opening = null; session?.close(); session = null; running = false; frame = null }
    fun stop() { stopCamera(); photoJob?.cancel(); photoJob = null; readingPhoto = false }
    fun deliver(vin: String, source: String) {
        if (delivered) return
        delivered = true
        view.announceForAccessibility("VIN detected. Review the characters.")
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).also { tone -> tone.startTone(ToneGenerator.TONE_PROP_ACK, 180); android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tone.release() }, 250) } }
        stop(); candidate(vin, source)
    }
    fun startCamera() {
        stop()
        delivered = false; running = true; cameraError = false
        message = "Hold the VIN steady inside the frame."
        opening = scope.launch {
            try {
                val camera = VinCamera(context, lifecycle, prefs, { frame = it }, { message = it },
                    { deliver(it, "Camera scan") }, { stopCamera(); cameraError = true; message = it })
                session = camera; camera.start()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                stopCamera(); cameraError = true
                message = e.userMessage("Could not open the camera. Retry or go back to the VIN field to choose an image or type it.")
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else {
            cameraError = true
            message = "Camera access denied. Allow camera access below, or go back to the VIN field to choose an image or type it."
        }
    }
    fun requestScan() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) { cancel() } else {
            photoError = false
            stopCamera(); delivered = false; readingPhoto = true
            message = "Reading VIN from your photo…"
            val account = prefs.accountKey
            photoJob = scope.launch {
                try {
                    val vin = recognizeVinPhoto(context, uri)
                    if (prefs.accountKey == account) deliver(vin, "Selected photo")
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    photoError = true
                    message = if (e is IllegalStateException) e.message.orEmpty() else "Could not read this photo. Choose another photo or enter the VIN manually."
                } finally { readingPhoto = false }
            }
        }
    }
    LaunchedEffect(Unit) { if (photoOnly) photo.launch(arrayOf("image/*")) else requestScan() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { resumeOnStart = running && !photoOnly; stop(); message = "Scan paused. Your car draft is kept." }
            if (event == Lifecycle.Event.ON_START && resumeOnStart) { resumeOnStart = false; requestScan() }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); stop() }
    }
    androidx.activity.compose.BackHandler { stop(); cancel() }
    val runtime by GarageAidRuntime.state.collectAsState()
    if (sharedCamera) { CameraRecovery(prefs, runtime) { sharedCamera = false }; return }
    Column(Modifier.fillMaxSize()) {
        val leave = { stop(); cancel() }
        PageBar(if(photoOnly) "Read VIN from image" else "Scan VIN", leave, onUp = leave)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if(!photoOnly) Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).border(1.dp, MaterialTheme.colorScheme.outline), contentAlignment = Alignment.Center) {
                val guideColor = MaterialTheme.colorScheme.primary
                frame?.let { bitmap ->
                    Image(bitmap.asImageBitmap(), "Live camera preview", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Canvas(Modifier.fillMaxSize()) {
                        val guide = VinCrop.guide(bitmap.width, bitmap.height, size.width, size.height)
                        drawRect(guideColor, Offset(guide.left, guide.top), Size(guide.width, guide.height), style = Stroke(2.dp.toPx()))
                    }
                }
                if (frame == null) Text(if (running) "Opening camera…" else "Camera is off", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (readingPhoto) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("VIN text is read on this phone. Scanner photos are not saved or uploaded. Google receives SDK usage metrics.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (photoError) TaskAction({ photo.launch(arrayOf("image/*")) }, label = "Choose another image", primary = true, icon = R.drawable.ui_media)
            if (cameraError) {
                TaskAction(::requestScan, label = "Retry camera", primary = true, icon = R.drawable.ui_play)
                TaskAction({ stop(); sharedCamera = true }, modifier = Modifier.heightIn(min = 48.dp), label = "Shared camera and access", primary = false)
                CameraAccessRow(prefs.source)
            }
        }
    }
}
