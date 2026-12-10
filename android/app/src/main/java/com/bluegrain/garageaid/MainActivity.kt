package com.bluegrain.garageaid

import org.json.JSONObject

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    private lateinit var prefs: GarageAidPreferences
    private var cameras by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var headsets by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var headsetPermissionPending = false
    private var selected by mutableStateOf("")
    private var showHelperSetup by mutableStateOf(false)
    private var showSettings by mutableStateOf(false)
    private var selectedVideo by mutableStateOf("")
    private var cameraPermissionPending = false
    private var initialLaunch = true
    private var page by mutableStateOf("dialog")
    private var pageHistory by mutableStateOf<List<String>>(emptyList())
    private var pendingFileAccount: String? = null
    private var pendingFileDialog: String? = null
    private var afterStop: Job? = null
    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val account = pendingFileAccount
        val dialog = pendingFileDialog
        pendingFileAccount = null; pendingFileDialog = null
        if (uris.isNotEmpty() && account != null) {
            GarageAidRuntime.state.update { it.copy(importingAttachments = true) }
            lifecycleScope.launch {
                var importedSession: String? = null
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        check(prefs.accountKey == account) { "Account changed. Select your files again." }
                        LocalLibrary(this@MainActivity, prefs, account).use { library ->
                            val target = dialog?.let { library.index.session(it) } ?: if (dialog == null) library.newSession() else error("Dialog unavailable")
                            check(!target.closed && !target.configuration) { "Choose an open conversation before attaching files" }
                            importedSession = target.id
                            FileAttachments.import(this@MainActivity, library, uris, target.id)
                            target.id
                        }
                    }
                    if (prefs.accountKey == account) {
                        GarageAidRuntime.status("Files attached locally. Send a question to share them with GarageAid.")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { GarageAidRuntime.status(e.message ?: "Could not attach files. Try another file.") }
                finally {
                    if (prefs.accountKey == account) {
                        if (!GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.selectedDialog == null && dialog == null && importedSession != null) {
                            prefs.moveNewDraft(importedSession!!, account)
                            prefs.selectedDialog = importedSession
                        }
                        refreshFiles(importedSession.takeIf { dialog == null })
                    }
                    GarageAidRuntime.state.update { it.copy(importingAttachments = false) }
                }
            }
        }
    }
    private fun pickFiles() {
        val state = GarageAidRuntime.state.value
        if (state.importingAttachments || state.activity != InteractionActivity.IDLE) return
        pendingFileAccount = prefs.accountKey; pendingFileDialog = state.selectedDialog
        try { filePicker.launch(arrayOf("*/*")) }
        catch (_: android.content.ActivityNotFoundException) { pendingFileAccount = null; pendingFileDialog = null; GarageAidRuntime.status("Install or enable an Android file picker to attach files") }
    }
    private fun openFiles() {
        val uri = android.provider.DocumentsContract.buildRootUri(LibraryDocumentsProvider.AUTHORITY, LibraryDocumentsProvider.owner(prefs))
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, android.provider.DocumentsContract.Root.MIME_TYPE_ITEM)) }
        catch (_: android.content.ActivityNotFoundException) { GarageAidRuntime.status("Open Android Files and choose GarageAid to manage saved files") }
    }
    private fun refreshFiles(newSession: String? = null) {
        if (GarageAidRuntime.state.value.running) {
            startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.FILES_CHANGED).putExtra("session", newSession))
        } else LocalLibrary(this, prefs).use { library ->
            val id = prefs.selectedDialog?.takeIf { library.index.session(it) != null }
            GarageAidRuntime.state.update { it.copy(sessions = library.index.sessions(), media = library.index.media(), selectedDialog = id,
                history = id?.let { library.index.messages(it) }.orEmpty(),
                attachments = library.index.media().filter { it.staged && it.stagedSession == id }.map { it.label },
                dialogPreviews = library.index.sessions().associate { it.id to library.index.messages(it.id).lastOrNull()?.text.orEmpty().take(160) }) }
        }
    }
    private fun detachFile(item: LibraryDatabase.Media) {
        LocalLibrary(this, prefs).use { library ->
            val current = library.index.media(item.id) ?: return
            library.stage(listOf(current.id), current.stagedSession ?: return, false)
        }
        refreshFiles()
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (headsetPermissionPending) { headsetPermissionPending = false; listHeadsets() }
        else if (cameraPermissionPending) { cameraPermissionPending = false; listCameras(); GarageAidRuntime.state.update { it.copy(needsCameraPermission = false) } }
        else if (hasRequiredPermissions()) startChosen()
        else { queuedCommand = null; GarageAidRuntime.status("Allow microphone and selected source access in Android settings, then tap Continue") }
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.SCREEN_CONSENT).putExtra(GarageAidService.PROJECTION, result.data))
            GarageAidRuntime.status("Screen access granted. Repeat the photo command")
        }
        else { GarageAidRuntime.status("Screen access was denied. Tap Continue to try again"); GarageAidRuntime.state.update { it.copy(needsResume = true) } }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ObdScriptUpdateWorker.schedule(this)
        requestedOrientation = resources.getInteger(R.integer.garageaid_screen_orientation)
        volumeControlStream = GarageAidSpeechAudio.volumeStream
        prefs = GarageAidPreferences(this)
        CarKnowledgeWorker.schedule(this, prefs.accountKey)
        pendingFileAccount = savedInstanceState?.getString("file-account")
        pendingFileDialog = savedInstanceState?.getString("file-dialog")
        cameraPermissionPending = savedInstanceState?.getBoolean("camera-permission-pending") ?: false
        headsetPermissionPending = savedInstanceState?.getBoolean("headset-permission-pending") ?: false
        showHelperSetup = !prefs.setupComplete
        GarageAidRuntime.state.update { it.copy(helperName = prefs.helperName, recoveryHistory = prefs.recoveries()) }
        selected = prefs.source
        selectedVideo = prefs.videoSource
        page = savedInstanceState?.getString("garageaid-page")?.takeUnless { it == "media" } ?: if (selected.isEmpty()) "devices" else "dialog"
        pageHistory = savedInstanceState?.getStringArrayList("garageaid-page-history")?.toList().orEmpty()
        typing = savedInstanceState?.getBoolean("garageaid-typing") ?: false
        setting = savedInstanceState?.getString("garageaid-setting")
        metricSession = savedInstanceState?.getString("garageaid-metric-session")
        showSettings = prefs.serverUrl.isBlank() || prefs.token.isBlank()
        enableEdgeToEdge()
        setContent { GarageAidTheme { GarageAidScreen() } }
        listCameras()
        resumeAfterStop()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("file-account", pendingFileAccount)
        outState.putString("file-dialog", pendingFileDialog)
        outState.putBoolean("camera-permission-pending", cameraPermissionPending)
        outState.putBoolean("headset-permission-pending", headsetPermissionPending)
        outState.putString("garageaid-setting", setting)
        outState.putString("garageaid-metric-session", metricSession)
        outState.putString("garageaid-page", page); outState.putBoolean("garageaid-typing", typing)
        outState.putStringArrayList("garageaid-page-history", ArrayList(pageHistory))
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        selected = prefs.photoSource
        selectedVideo = prefs.videoSource
        listHeadsets()
        listCameras()
        refreshFiles()
        // Rotation and background/foreground transitions attach to the same running service.
        if (initialLaunch) {
            initialLaunch = false
            val state = GarageAidRuntime.state.value
            if (prefs.wanted && !state.running && selected.isNotEmpty() && !showHelperSetup && !showSettings && !state.needsResume) requestStart()
        }
    }
    private fun hasRequiredPermissions(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        (!prefs.source.startsWith("headset:") || headsetPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED })
    private fun requestStart() {
        if (!prefs.setupComplete) { showHelperSetup = true; return }
        if (prefs.serverUrl.isBlank() || prefs.token.isBlank()) { queuedCommand = null; showSettings = true; return }
        if (selected.isEmpty()) { queuedCommand = null; navigate("devices"); return }
        prefs.wanted = true
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        if (prefs.source.startsWith("headset:")) needed += headsetPermissions()
        val missing = needed.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray()) else startChosen()
    }
    private fun startChosen() {
        if (GarageAidRuntime.state.value.running || selected.isEmpty()) return
        launchGarageAid(null)
    }
    private fun requestScreenConsent() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val consent = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent()
        projection.launch(consent)
    }
    private fun command(text: String) {
        startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text))
    }

    private fun launchGarageAid(data: Intent?) {
        try {
            val intent = Intent(this, GarageAidService::class.java).apply { if (data != null) putExtra(GarageAidService.PROJECTION, data) }
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) { GarageAidRuntime.status("Open GarageAid and tap Continue to allow recording") }
    }
    private fun stop() { stopFor(null) }
    private fun stopFor(action: PendingStopAction?) {
        afterStop?.cancel(); afterStop = null
        prefs.pendingStopAction = action
        queuedCommand = null
        prefs.wanted = false
        if (GarageAidRuntime.state.value.running) {
            startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.STOP)
                .putExtra(GarageAidService.HANDOFF_STOP, action != null))
        } else GarageAidRuntime.state.update { it.copy(needsResume = true, status = "GarageAid stopped") }
    }
    private fun stopThen(action: PendingStopAction) {
        stopFor(action)
        resumeAfterStop()
    }
    private fun resumeAfterStop() {
        val action = prefs.pendingStopAction ?: return
        afterStop?.cancel()
        afterStop = lifecycleScope.launch {
            GarageAidRuntime.state.first { !it.running }
            if (!prefs.completeStopAction(action)) return@launch
            if (action.kind == "voice") requestStart()
            else {
                settingsRevision++
                if (action.kind == "server" || action.kind == "all") {
                    refreshFiles()
                    GarageAidRuntime.state.update { it.copy(answer = "", transcript = "") }
                }
            }
        }
    }
    private fun saveSettings(kind: String?, server: String?, token: String, recognition: TranscriptionEngine) {
        showSettings = false; setting = null
        stopThen(PendingStopAction(prefs.accountKey, kind ?: "all", server.orEmpty(), token, recognition))
    }
    private fun headsetPermissions(): List<String> = buildList {
        if (BuildConfig.HEADSET_ENABLED && Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    private fun listHeadsets() { headsets = HeadsetConnection.devices(this) }
    private fun requestHeadsets() {
        if (!BuildConfig.HEADSET_ENABLED) return
        val missing = headsetPermissions().filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { headsetPermissionPending = true; permissions.launch(missing.toTypedArray()) }
        else listHeadsets()
    }
    private fun listCameras() {
        lifecycleScope.launch {
            try { cameras = CameraSource.cameras(this@MainActivity) + UsbCameraSource.cameras(this@MainActivity) }
            catch (_: Exception) { GarageAidRuntime.status("Could not list cameras. Connect a camera and try again") }
        }
    }
    private var setting by mutableStateOf<String?>(null)
    private var metricSession by mutableStateOf<String?>(null)
    private var settingsRevision by mutableIntStateOf(0)
    private var typing by mutableStateOf(false)
    private var queuedCommand: String? = null

    private fun navigate(destination: String) {
        if (destination == "obd-metrics" || destination.startsWith("obd-metrics:")) {
            metricSession = destination.substringAfter(':', "").takeIf { it.isNotBlank() }
            setting = "obd-metrics"
            return
        }
        if (destination == "media" || destination == "files") { openFiles(); return }
        if (destination in setOf("voice-check", "camera-recovery", "storage", "connections")) { setting = destination; return }
        if (destination.startsWith("obd-ask:")) {
            val id = destination.substringAfter(':')
            setting = null; navigate("typing")
            if (GarageAidRuntime.state.value.running) awakeCommand("@select:$id")
            else LocalLibrary(this, prefs).use { library ->
                if (library.index.session(id) != null) {
                    prefs.selectedDialog = id
                    GarageAidRuntime.state.update { it.copy(selectedDialog=id,history=library.index.messages(id),sessions=library.index.sessions()) }
                }
            }
            return
        }
        if (destination == "obd") {
            setting = "obd"
            return
        }
        val target = if (destination == "typing") "dialog" else destination
        if (target == "dialog") pageHistory = emptyList()
        else if (target != page) pageHistory = pageHistory + page
        if (destination == "typing") { setting = null; page = "dialog"; typing = true } else { page = destination; typing = false }
        if (destination == "devices") { listCameras(); listHeadsets() }
    }
    private fun goBack() {
        if (typing) { typing = false; return }
        page = pageHistory.lastOrNull() ?: "dialog"
        pageHistory = pageHistory.dropLast(1)
        if (page == "devices") { listCameras(); listHeadsets() }
    }
    private fun awakeCommand(text: String) {
        val state = GarageAidRuntime.state.value
        if (!state.running && (typing || text.startsWith("@check:") || text.startsWith("@retry:"))) {
            ContextCompat.startForegroundService(this, Intent(this, GarageAidService::class.java).putExtra(GarageAidService.TYPED_ONLY, true).putExtra(GarageAidService.TEXT, text))
        }
        else if (!state.running) { queuedCommand = text; requestStart() }
        else {
            if (state.mode == ListeningMode.ASLEEP) command("${prefs.helperName}, wake up")
            command(text)
        }
    }
    private fun createDialog(title: String) {
        val id = LocalLibrary(this, prefs).use { library ->
            library.newSession(title.trim().ifBlank { "New dialog" }).id
        }
        if (GarageAidRuntime.state.value.running) {
            startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.OPEN_DIALOG).putExtra("session", id))
        } else {
            prefs.moveNewDraft(id)
            prefs.selectedDialog = id
            prefs.selectionRevision += 1
            GarageAidRuntime.state.update { it.copy(answer = "", transcript = "", pendingConfirmation = false, recovery = null) }
            refreshFiles()
        }
        navigate("dialog")
    }
    private fun railAction(action: String) {
        when (action) {
            "voice" -> if (GarageAidRuntime.state.value.textOnly) {
                if (GarageAidRuntime.state.value.activity != InteractionActivity.IDLE) { GarageAidRuntime.status("Wait for the current action before enabling voice"); return }
                stopThen(PendingStopAction(prefs.accountKey, "voice"))
            } else if (!GarageAidRuntime.state.value.running) requestStart() else command(if (GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP) "${prefs.helperName}, wake up" else "${prefs.helperName}, sleep")
            "attach" -> pickFiles()
            "photo" -> awakeCommand("${prefs.helperName}, photo")
            "video" -> awakeCommand(if (GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING) "${prefs.helperName}, stop video" else "${prefs.helperName}, video")
            else -> navigate(action)
        }
    }
    @Composable private fun GarageAidScreen() {
        if (showHelperSetup) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { SetupGuide(prefs) {
                showHelperSetup = false; selected = prefs.source; selectedVideo = prefs.videoSource
                GarageAidRuntime.state.update { it.copy(helperName = prefs.helperName, needsResume = true) }
                page = "dialog"; settingsRevision++
            } }
            return
        }
        val state by GarageAidRuntime.state.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }
        val navigation = rememberDrawerState(DrawerValue.Closed)
        val navigationScope = rememberCoroutineScope()
        val openNavigation: () -> Unit = { navigationScope.launch { navigation.open() } }
        val closeNavigation: () -> Unit = { navigationScope.launch { navigation.close() } }
        val navigationOpen = navigation.isOpen || navigation.targetValue == DrawerValue.Open
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(navigationOpen) { if (navigationOpen) keyboard?.hide() }
        var deleteDialog by remember { mutableStateOf<LibraryDatabase.Session?>(null) }
        androidx.activity.compose.BackHandler(page != "dialog" || typing) {
            goBack()
        }
        LaunchedEffect(state.photoSource, state.videoSource, state.running) {
            if (state.running) { selected = state.photoSource; selectedVideo = state.videoSource }
        }
        LaunchedEffect(state.navigationRequest) {
            state.navigationRequest?.let { request ->
                navigation.close()
                if (request.destination == "obd-guide") ObdGuide.invite(prefs.accountKey)
                if (request.destination == "vin-scanner") {
                    if (setting != "vehicle-picker") { setting = null; showSettings = false; deleteDialog = null; navigate("vehicles") }
                } else navigate(if (request.destination == "obd-guide") "obd" else request.destination)
                GarageAidRuntime.state.update { if (it.navigationRequest?.id == request.id) it.copy(navigationRequest = null) else it }
            }
        }
        LaunchedEffect(state.running, state.status) {
            if (state.running && (state.status.startsWith("Asleep") || state.status.startsWith("Listening"))) {
                queuedCommand?.let { queued -> queuedCommand = null; awakeCommand(queued) }
            }
        }
        LaunchedEffect(state.running, state.needsResume) {
            if (!state.running && state.needsResume) queuedCommand = null
        }
        LaunchedEffect(state.status) {
            val normal = listOf("Asleep", "Listening", "Loading", "Taking a photo", "Recording video", "Cleaning", "Thinking", "Speaking")
            if (state.status.isNotBlank() && normal.none { state.status.startsWith(it) } && !state.pendingConfirmation && !state.needsResume) {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(state.status)
            }
        }
        DialogNavigation(state, page, navigation, ::navigate, closeNavigation, { if (state.running) stop() else requestStart() }) {
            BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                val expanded = maxWidth >= 840.dp
                Row(Modifier.fillMaxSize()) {
                    if (expanded) NavigationRail {
                        navigationDestinations.forEach { destination ->
                            NavigationRailItem(selected = page == destination.id, onClick = { navigate(destination.id) }, icon = { GarageAidIcon(destination.icon, destination.label) }, label = { Text(destination.label) })
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        val title = when (page) {
                            "sessions" -> "Dialogs"; "media" -> "Media"; "configuration" -> "Settings"; "devices" -> "Devices"; else -> "GarageAid"
                        }
                        if (page !in setOf("dialog", "vehicles")) PageBar(title, ::goBack) {
                            if (page == "devices") {
                                GarageAidIconButton(R.drawable.ui_plus, "Add device", { setting = "add-device" })
                            }
                        }
                        ObdMonitoringIndicator(prefs) { id ->
                            if(state.running) { navigate("dialog"); awakeCommand("@select:$id") }
                            else LocalLibrary(this@MainActivity,prefs).use { library ->
                                if(library.index.session(id)!=null) {
                                    prefs.selectedDialog=id
                                    GarageAidRuntime.state.update { it.copy(selectedDialog=id,history=library.index.messages(id)) }
                                    navigate("dialog")
                                }
                            }
                        }
                        if (state.pendingConfirmation) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(state.answer, style = MaterialTheme.typography.bodyMedium)
                                Row { TextButton(onClick = { command("Confirm deletion") }) { Text("Confirm deletion") }; TextButton(onClick = { command("${prefs.helperName}, cancel") }) { Text("Cancel") } }
                            }
                        }
                        if (state.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (state.activity == InteractionActivity.RECORDING) "Recording video with audio" else "Saving video…", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { command("${prefs.helperName}, stop video") }, enabled = state.activity == InteractionActivity.RECORDING) { Text("Finish") }
                            }
                        }
                        if (page !in listOf("media", "vehicles") && !typing && (state.needsCameraPermission || state.needsScreenConsent || state.needsResume || !state.running && page !in listOf("configuration", "devices") || state.running && state.mode == ListeningMode.ASLEEP && page == "sessions")) {
                            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(when { state.needsCameraPermission -> "Camera access needed"; state.needsScreenConsent -> "Screen access needed"; !state.running -> if (state.needsResume) state.status else "GarageAid stopped"; else -> "Wake GarageAid to perform actions" }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { when { state.needsCameraPermission -> requestCameras(); state.needsScreenConsent -> requestScreenConsent(); state.running -> command("${prefs.helperName}, wake up"); else -> requestStart() } }) { Text(if (state.running && state.mode == ListeningMode.ASLEEP) "Wake" else "Continue") }
                            }
                        }
                        if (state.voiceMissing) TextButton(onClick = { runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) } }) { Text("Install an English voice") }
                        Box(Modifier.weight(1f).fillMaxWidth().navigationSwipe(enabled = page == "dialog", towardsLeft = true, onSwipe = openNavigation)) {
                            when (page) {
                                "configuration" -> Configuration(prefs, settingsRevision) { key -> if (key == "devices") navigate("devices") else if (key == "voice-config") { navigate("dialog"); awakeCommand("${prefs.helperName}, setup") } else setting = key }
                                "vehicles" -> VehiclesScreen(prefs, ::goBack, {},
                                    foreground = setting == null && !showSettings && deleteDialog == null && !navigationOpen)
                                "devices" -> DevicesScreen(state)
                                "sessions" -> Dialogs(state, { id -> navigate("dialog"); awakeCommand("@select:$id") }, ::createDialog, { id -> awakeCommand("@close-session:$id") }, { id -> deleteDialog = state.sessions.firstOrNull { it.id == id } }, { query -> awakeCommand("Find a dialog about $query") })
                                else -> Conversation(state) { request ->
                                    when (request.task) {
                                        RecoveryTask.OBD -> if (prefs.obdTransport in setOf("classic", "ble")) BluetoothAccessCard(prefs) { navigate("obd") }
                                            else RecoveryCard("Connect OBD dongle", "Review your selected ${if (prefs.obdTransport == "usb") "USB adapter and access" else "Wi-Fi adapter network and address"}. Opening setup starts no scan, read or upload.", "Continue dongle setup", onAction = { navigate("obd") })
                                        else -> RecoveryCard(when (request.task) {
                                            RecoveryTask.CAMERA -> "Check the selected camera"
                                            RecoveryTask.STORAGE -> "Check recording space"
                                            RecoveryTask.VOICE -> "Check voice"
                                            else -> "Check connections"
                                        }, "Your conversation and accepted work are kept. Restoring access never repeats the requested action.", "Open recovery", onAction = {
                                            setting = when (request.task) { RecoveryTask.CAMERA -> "camera-recovery"; RecoveryTask.STORAGE -> "storage"; RecoveryTask.VOICE -> "voice-check"; else -> "connections" }
                                        })
                                    }
                                }
                            }
                        }
                        if (page == "dialog") {
                            AttachmentTray(state, state.importingAttachments, ::detachFile)
                            if (typing) Composer(state, prefs, ::awakeCommand)
                            else ActionRail(state, ::railAction, hintsEnabled = !navigationOpen)
                        }
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (page == "dialog" && !typing) 138.dp else 16.dp))
                NavigationHandle(openNavigation, Modifier.align(Alignment.CenterEnd))
            }
        }
        deleteDialog?.let { item -> AlertDialog(onDismissRequest = { deleteDialog = null }, title = { Text("Delete dialog?") }, text = { Text("«${item.title}»\n\nThe conversation will be deleted. Photos and videos will remain in Media.") }, confirmButton = { TextButton(onClick = { deleteDialog = null; awakeCommand("@delete-session:${item.id}") }) { Text("Continue") } }, dismissButton = { TextButton(onClick = { deleteDialog = null }) { Text("Cancel") } }) }
        if (setting == "helper-name") HelperNameDialog()
        else if (showSettings && !showHelperSetup) SettingsDialog()
        val obdPageState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        LaunchedEffect(setting) { if (setting !in setOf("obd", "vehicle-picker")) obdPageState.removeState("obd") }
        setting?.let { key ->
            if (key == "helper-name") Unit
            else if (key in listOf("recognition", "server")) FocusedSettings(key)
            else if (key == "obd") obdPageState.SaveableStateProvider("obd") { SettingSheet(key, state) }
            else SettingSheet(key, state)
        }
    }

    @Composable private fun HelperNameDialog() {
        var chosen by remember { mutableStateOf(prefs.helperName) }
        val state by GarageAidRuntime.state.collectAsStateWithLifecycle()
        val firstRun = !prefs.helperNameConfigured
        val editable = state.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)
        AlertDialog(
            onDismissRequest = { if (!firstRun) { showHelperSetup = false; setting = null } },
            title = { Text(if (firstRun) "Welcome to GarageAid" else "Helper name") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AssistantNameInput(chosen, { chosen = it }, enabled = editable)
                    if (!editable) Text("Stop and save the video before changing the helper name.")
                    else if (state.running) Text("Listening will stop when you save the new name.")
                }
            },
            confirmButton = { TextButton(enabled = editable && AssistantName.valid(chosen), onClick = {
                if (GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TextButton
                if (GarageAidRuntime.state.value.running) stop()
                prefs.helperName = chosen
                GarageAidRuntime.state.update { it.copy(helperName = prefs.helperName, recoveryHistory = prefs.recoveries()) }
                settingsRevision++; showHelperSetup = false; setting = null
            }) { Text(if (firstRun) "Continue" else "Save") } },
            dismissButton = { if (!firstRun) TextButton(onClick = { showHelperSetup = false; setting = null }) { Text("Cancel") } },
        )
    }

    @Composable private fun DevicesScreen(state: GarageAidState) {
        var picking by remember { mutableStateOf(false) }
        var activeCamera by remember { mutableStateOf(prefs.source) }
        LaunchedEffect(state.photoSource) {
            while (true) { activeCamera = prefs.source; kotlinx.coroutines.delay(1000) }
        }
        val editable = !state.running || state.activity == InteractionActivity.IDLE
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
            SectionTitle("Camera")
            SettingRow(R.drawable.ui_photo, "Photo and video camera", sourceLabel(prefs.configuredCamera), { picking = true }, editable)
            Text("Active camera: ${sourceLabel(activeCamera)}", style = MaterialTheme.typography.titleMedium)
            Text("One configured default for photos and video. Ask to switch to the front, rear or a connected camera. A used camera is remembered for two minutes after its last use.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { requestCameras() }) { Text("Find cameras") }
            if (selected.startsWith("usb:")) TextButton(onClick = { if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) requestCameras() else runCatching { UsbCameraSource.requestPermission(this@MainActivity, selected) } }) { Text("USB camera access") }
            Text("Phone and USB cameras are supported. Wireless/IP cameras and parked headset integrations are not currently connected.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(32.dp)); SectionTitle("OBD")
            SettingRow(R.drawable.ui_metrics_graph, "OBD metrics", "Selected readings, focused views and history", { navigate("obd-metrics") })
            SettingRow(R.drawable.ui_obd, "Connect OBD dongle", "Bluetooth, Wi-Fi or USB · Pairing help", { navigate("obd") })
        }
        if (picking) {
            var chosen by remember { mutableStateOf(prefs.configuredCamera) }
            AlertDialog(onDismissRequest = { picking = false }, title = { Text("Photo and video camera") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    (cameras + headsets).forEach { (id, label) ->
                        Row(Modifier.fillMaxWidth().selectable(chosen == id, enabled = editable, role = Role.RadioButton, onClick = { chosen = id }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(chosen == id, null); Text(label) }
                    }
                }
            }, confirmButton = { TextButton(enabled = editable && (cameras + headsets).any { it.first == chosen }, onClick = { saveCaptureSources(chosen, chosen.takeIf(::supportsVideo).orEmpty()); picking = false }) { Text("Save camera") } }, dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } })
        }
    }

    private fun sourceLabel(id: String): String = when {
        id.isEmpty() -> "Disabled"
        id == "screen" -> "Screen"
        else -> (cameras + headsets).firstOrNull { it.first == id }?.second
            ?: if (id.startsWith("usb:")) "USB-camera (${id.removePrefix("usb:")})" else if (id.startsWith("headset:")) "E12 headset (${id.removePrefix("headset:")})" else "Camera ${id.removePrefix("camera:")}"
    }
    private fun requestCameras() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionPending = true; permissions.launch(arrayOf(Manifest.permission.CAMERA))
        } else listCameras()
    }
    private fun saveCaptureSources(photo: String, video: String) {
        if (GarageAidRuntime.state.value.running) {
            startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.CAPTURE_SOURCES)
                .putExtra(GarageAidService.PHOTO_SOURCE, photo).putExtra(GarageAidService.VIDEO_SOURCE, video))
        } else {
            prefs.setCaptureSources(photo, video)
            selected = photo; selectedVideo = video
            GarageAidRuntime.state.update { it.copy(photoSource = photo, videoSource = video, status = "Photo and video sources saved") }
        }
    }
    @Composable private fun FocusedSettings(kind: String) { SettingsDialog(kind) }
    @Composable private fun SettingSheet(key: String, state: GarageAidState) {
        if (key == "obd-metrics") {
            ObdMetricsWorkspace(prefs, initialSession = metricSession, dismiss = { setting = null }, openConnection = { setting = "obd" })
            return
        }
        if (key == "obd") {
            ObdSettings(prefs, dismiss = { setting = null }, openVehicles = { setting = "vehicle-picker" }, readStarted = { id ->
                setting = null
                GarageAidRuntime.state.update { it.copy(selectedDialog = id) }
                refreshFiles()
                navigate("dialog")
                metricSession = ObdMonitoringService.active.value ?: ObdTelemetry(this@MainActivity,prefs.accountKey).use { store -> store.views(id).lastOrNull()?.optString("session_id") }
                setting = "obd-metrics"
            })
            return
        }
        if (key == "vehicle-picker") {
            RecoveryPage({ setting = "obd" }) {
                VehiclesScreen(prefs, onBack = { setting = "obd" }, onSelected = { setting = "obd" })
            }
            return
        }
        if (key in setOf("voice-check", "camera-recovery", "storage", "connections")) {
            fun finishRecovery() { setting = null }
            RecoveryPage(::finishRecovery) {
                when (key) {
                    "voice-check" -> VoiceCheck(prefs, state, { prefs.reviewRecoveries(RecoveryTask.VOICE, state.selectedDialog); finishRecovery(); navigate("typing") }, ::finishRecovery)
                    "camera-recovery" -> CameraRecovery(prefs, state, ::finishRecovery)
                    "storage" -> StorageRecovery(prefs, { setting = null; navigate("media") }, {
                        setting = null; navigate("dialog"); awakeCommand("${prefs.helperName}, start recording")
                    }, { setting = null })
                    else -> Column(Modifier.fillMaxSize()) { PageBar("Connections", ::finishRecovery); Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { ConnectionHealth(prefs) } }
                }
            }
            return
        }
        var voiceProvider by remember { mutableStateOf(prefs.voiceProvider) }
        var liveAvailable by remember { mutableStateOf<Boolean?>(null) }
        var liveStatus by remember { mutableStateOf("Checking the AI service…") }
        LaunchedEffect(key) {
            if (key == "tts") {
                val client = BackendClient(prefs)
                try {
                    liveAvailable = JSONObject(client.json("/v1/voice")).getJSONObject("gemini_live").getBoolean("available")
                    liveStatus = if (liveAvailable == true) "The AI service is configured on the server" else "The AI service is not configured. Contact the server administrator"
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    liveStatus = e.userMessage("Could not check the AI service. Check the server connection")
                } finally { client.close() }
            }
        }
        var rate by remember { mutableFloatStateOf(prefs.ttsRate) }
        var seconds by remember { mutableIntStateOf(prefs.recordingSeconds) }
        var mib by remember { mutableIntStateOf(prefs.recordingMiB) }
        val title = when(key) { "tts" -> "GarageAid voice"; "limits" -> "Video limits"; "obd" -> "OBD-II"; else -> "Add device" }
        AlertDialog(onDismissRequest={setting=null},title={Text(title)},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                when(key) {
                    "tts" -> {
                        VoiceProvider.entries.forEach { provider ->
                            Row(Modifier.fillMaxWidth().selectable(selected = voiceProvider == provider, role = Role.RadioButton, onClick = { voiceProvider = provider }), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = voiceProvider == provider, onClick = null)
                                Text(provider.label)
                            }
                        }
                        if (voiceProvider == VoiceProvider.GEMINI_LIVE) {
                            Text("The AI service transcribes speech, prepares an answer, and speaks. Audio goes through the server. Usage is paid and requires internet.")
                            Text(liveStatus, color = if (liveAvailable == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Wake detection and device commands run on your phone.", style = MaterialTheme.typography.bodySmall)
                        } else {
                        Text("English · Android system voice")
                        Text("Speech rate: ${"%.1f".format(rate)}×")
                        Slider(value=rate,onValueChange={rate=it},valueRange=0.5f..2f,steps=14)
                        TextButton(onClick={runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }.onFailure { GarageAidRuntime.status("Open Android text-to-speech settings") }}){Text("Voice in Android settings")}
                        }
                        if(state.running)Text("GarageAid will stop before applying changes.",style=MaterialTheme.typography.bodySmall)
                    }
                    "limits" -> {
                        Text("Recording stops when either limit is reached.")
                        Text("Duration: $seconds seconds")
                        Slider(seconds.toFloat(),{seconds=it.toInt()},valueRange=5f..120f,steps=114)
                        Text("File size: $mib MB")
                        Slider(mib.toFloat(),{mib=it.toInt()},valueRange=5f..200f,steps=194)
                        if(state.activity!=InteractionActivity.IDLE)Text("Wait for the current action to finish.",style=MaterialTheme.typography.bodySmall)
                    }
                    else -> {
                        SettingRow(R.drawable.ui_video,"Connect camera","USB or phone camera",{setting=null;requestCameras()})
                        SettingRow(R.drawable.ui_obd,"Connect OBD dongle","Bluetooth, Wi-Fi or USB · Pairing help",{navigate("obd")})
                    }
                }
            }
        },confirmButton={
            TextButton(enabled=(key!="limits"||state.activity==InteractionActivity.IDLE)&&(key!="tts"||state.activity !in setOf(InteractionActivity.RECORDING,InteractionActivity.FINALIZING))&&(key!="tts"||voiceProvider!=VoiceProvider.GEMINI_LIVE||liveAvailable==true),onClick={
                if (key == "tts" && GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TextButton
                when(key) { "tts"->{if(state.running)stop();prefs.ttsRate=rate;prefs.voiceProvider=voiceProvider};"limits"->{prefs.recordingSeconds=seconds;prefs.recordingMiB=mib} }
                settingsRevision++;setting=null
            }){Text(if(key in listOf("tts","limits"))if(key=="tts"&&state.running)"Stop and apply" else "Apply" else "Close")}
        },dismissButton={if(key in listOf("tts","limits"))TextButton(onClick={setting=null}){Text("Cancel")}})
    }

    @Composable private fun SettingsDialog(kind: String? = null) {
        val liveState by GarageAidRuntime.state.collectAsStateWithLifecycle()
        var url by remember { mutableStateOf(prefs.serverUrl) }
        var token by remember { mutableStateOf(prefs.token) }
        var transcriptionEngine by remember { mutableStateOf(prefs.transcriptionEngine) }
        var androidAvailability by remember { mutableStateOf<AndroidSpeechAvailability?>(null) }
        var androidBusy by remember { mutableStateOf(false) }
        var androidStatus by remember { mutableStateOf("") }
        val dialogScope = rememberCoroutineScope()
        LaunchedEffect(Unit) {
            try { androidAvailability = AndroidSpeechTranscriber.availability(this@MainActivity) }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                androidAvailability = AndroidSpeechAvailability(false, false, e.userMessage("The Android speech service is unavailable. Choose Vosk or OpenAI"))
            }
        }
        fun checkAndroid(download: Boolean) {
            dialogScope.launch {
                androidBusy = true
                try {
                    if (download) {
                        androidStatus = "Downloading Android English…"
                        val finished = AndroidSpeechTranscriber.downloadEnglish(this@MainActivity) { androidStatus = "Downloading Android English: $it%" }
                        androidStatus = if (finished) "Android English downloaded" else "Download scheduled. Connect to the internet and check again"
                    }
                    androidAvailability = AndroidSpeechTranscriber.availability(this@MainActivity)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    androidStatus = e.userMessage("Could not check or download Android English. Try again")
                } finally { androidBusy = false }
            }
        }
        var error by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showSettings = false; setting = null }, title = { Text(if (kind == "server") "Server" else if (kind == "recognition") "Speech recognition" else "GarageAid settings") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (kind != "server") {
                Text("Speech recognition", style = MaterialTheme.typography.titleMedium)
                TranscriptionEngine.entries.forEach { engine ->
                    val enabled = engine != TranscriptionEngine.ANDROID || androidAvailability?.let { it.ready || it.canDownload } == true
                    Row(Modifier.fillMaxWidth().selectable(selected = transcriptionEngine == engine, enabled = enabled, role = Role.RadioButton, onClick = { transcriptionEngine = engine }), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = transcriptionEngine == engine, enabled = enabled, onClick = null)
                        Text(engine.label)
                    }
                    if (engine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) Text(androidAvailability?.message ?: "Checking Android availability…", style = MaterialTheme.typography.bodySmall)
                }
                if (transcriptionEngine == TranscriptionEngine.ANDROID) {
                    if (androidAvailability?.canDownload == true) OutlinedButton(enabled = !androidBusy, onClick = { checkAndroid(true) }) { Text("Download Android English") }
                    TextButton(enabled = !androidBusy, onClick = { checkAndroid(false) }) { Text("Check Android") }
                    if (androidStatus.isNotBlank()) Text(androidStatus)
                }
                Text(when (transcriptionEngine) {
                    TranscriptionEngine.VOSK -> "Audio stays on your phone. Your question and photo are sent to the server for an answer. Part names may be transcribed incorrectly."
                    TranscriptionEngine.ANDROID -> "Android on-device speech recognition. Audio stays on your phone; your question and photo go to the server for an answer."
                    TranscriptionEngine.OPENAI -> "Your audio question goes to OpenAI through the server. Transcription is paid; the API key stays on the server."
                })
                }
                if (kind != "recognition") {
                Text("Enter the server HTTPS address and access token. Public HTTPS addresses need no Tailscale app. For a private 100.x.x.x HTTP address, connect Tailscale. AI keys stay on the server.")
                OutlinedTextField(url, { url = it }, label = { Text("Server address (HTTPS)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, label = { Text("Access token") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
                if (liveState.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) Text("Stop and save the video first.", style = MaterialTheme.typography.bodySmall)
                else if (liveState.running) Text("GarageAid will stop before applying changes.", style = MaterialTheme.typography.bodySmall)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { TextButton(enabled = liveState.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING), onClick = {
            if (GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TextButton
            val parsed = ServerAddress.normalize(url)
            if (kind != "server" && transcriptionEngine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) error = androidAvailability?.message ?: "Wait for the Android English check to finish"
            else if (kind != "recognition" && parsed == null) error = "Use HTTPS or a Tailscale HTTP address (100.64–127.x.x), without query parameters, fragments, or passwords"
            else if (kind != "recognition" && token.trim().length < 32) error = "The token must contain at least 32 characters"
            else {
                saveSettings(kind, parsed, token, transcriptionEngine)
            }
        }) { Text(if (liveState.running) "Stop and save" else "Save") } }, dismissButton = { TextButton(onClick = { showSettings = false; setting = null }) { Text("Cancel") } })
    }
}
