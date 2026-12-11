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
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.SaveableStateHolder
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
    private var page by mutableStateOf("home")
    private var captureMode by mutableStateOf("")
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
        page = savedInstanceState?.getString("garageaid-page")?.takeUnless { it == "media" } ?: "home"
        captureMode = savedInstanceState?.getString("capture-mode").orEmpty()
        pageHistory = savedInstanceState?.getStringArrayList("garageaid-page-history")?.toList().orEmpty()
        typing = savedInstanceState?.getBoolean("garageaid-typing") ?: false
        preferenceEditorRevision = savedInstanceState?.getInt("preference-editor-revision") ?: 0
        setting = savedInstanceState?.getString("garageaid-setting")
        metricSession = savedInstanceState?.getString("garageaid-metric-session")
        if (savedInstanceState?.getString("activity-account") == prefs.accountKey) {
            openedObdSession = savedInstanceState.getString("activity-obd-session")
            val videoId = savedInstanceState.getString("activity-video-id")
            if (videoId != null) openedVideoStatus = PhoneActivities.snapshot(this, prefs.accountKey)
                .firstOrNull { it.kind == PhoneActivity.VIDEO && it.id == videoId }
            for (depth in savedInstanceState.getIntegerArrayList("activity-origins").orEmpty()) {
                savedInstanceState.getBundle("activity-origin-$depth")?.let { data ->
                    pageOrigins[depth] = PageOrigin(data.getString("setting"), data.getBoolean("typing"),
                        data.getString("capture").orEmpty(), data.getString("metrics"))
                }
            }
        }
        showSettings = prefs.serverUrl.isBlank() || prefs.token.isBlank()
        enableEdgeToEdge()
        setContent {
            @Suppress("UNUSED_VARIABLE") val revision = settingsRevision
            val dark = prefs.appearance == "dark" || prefs.appearance == "system" && isSystemInDarkTheme()
            SideEffect {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                )
            }
            GarageAidTheme(prefs.appearance) { GarageAidScreen() }
        }
        listCameras()
        resumeAfterStop()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("file-account", pendingFileAccount)
        outState.putString("file-dialog", pendingFileDialog)
        outState.putBoolean("camera-permission-pending", cameraPermissionPending)
        outState.putBoolean("headset-permission-pending", headsetPermissionPending)
        outState.putString("garageaid-setting", setting)
        outState.putInt("preference-editor-revision", preferenceEditorRevision)
        outState.putString("garageaid-metric-session", metricSession)
        outState.putString("capture-mode", captureMode)
        outState.putString("garageaid-page", page); outState.putBoolean("garageaid-typing", typing)
        outState.putStringArrayList("garageaid-page-history", ArrayList(pageHistory))
        outState.putString("activity-account", prefs.accountKey)
        outState.putString("activity-obd-session", openedObdSession)
        outState.putString("activity-video-id", openedVideoStatus?.id)
        outState.putIntegerArrayList("activity-origins", ArrayList(pageOrigins.keys))
        for ((depth, origin) in pageOrigins) outState.putBundle("activity-origin-$depth", Bundle().apply {
            putString("setting", origin.setting)
            putBoolean("typing", origin.typing)
            putString("capture", origin.capture)
            putString("metrics", origin.metrics)
        })
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        selected = prefs.photoSource
        selectedVideo = prefs.videoSource
        listHeadsets()
        listCameras()
        refreshFiles()
        UiFilesystem.attach(this, prefs.accountKey, {
            if (showHelperSetup) "/setup" else if (page == "video-status") "/capture/video"
            else UiCatalog.forRoute(page, setting)?.path ?: "/$page"
        }, { target ->
            if(target.setting.isNotEmpty()) { setting = null; navigate("configuration"); setting = target.setting }
            else { setting = null; navigate(target.route) }
        })
        // Rotation and background/foreground transitions attach to the same running service.
        if (initialLaunch) {
            initialLaunch = false
            val state = GarageAidRuntime.state.value
            if (prefs.wanted && !state.running && selected.isNotEmpty() && !showHelperSetup && !showSettings && !state.needsResume) requestStart()
        }
    }
    override fun onPause() {
        UiFilesystem.detach(this)
        super.onPause()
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
        val pendingCommand = queuedCommand
        stopFor(action)
        queuedCommand = pendingCommand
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
        closePreference()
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
    private var openedVideoStatus by mutableStateOf<ActivityStatus?>(null)
    private var openedObdSession by mutableStateOf<String?>(null)
    private data class PageOrigin(val setting: String?, val typing: Boolean, val capture: String, val metrics: String?)
    private val pageOrigins = mutableMapOf<Int, PageOrigin>()
    private var settingsRevision by mutableIntStateOf(0)
    private var preferenceEditorRevision by mutableIntStateOf(0)
    private var typing by mutableStateOf(false)
    private var queuedCommand: String? = null

    private fun navigate(destination: String) {
        if (prefs.appView != AppView.WORKSHOP && destination in setOf("clients", "worklog", "adapters")) return
        if(destination in setOf("helper-name", "tts", "playback", "limits", "recognition", "server")) { setting = destination; return }
        if (destination == "media" || destination == "files") { openFiles(); return }
        if (destination.startsWith("obd-ask:")) {
            val id = destination.substringAfter(':')
            navigate("typing")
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
            navigate("obd-connection"); return
        }
        val target = when {
            destination == "typing" -> "dialog"
            destination in setOf("tools", "settings") -> "configuration"
            destination == "obd-metrics" || destination.startsWith("obd-metrics:") -> "metrics"
            else -> destination
        }
        val nextMetricSession = destination.substringAfter(':', "").takeIf { target == "metrics" && it.isNotBlank() }
        if (target != page || target == "metrics" && metricSession != nextMetricSession) {
            pageHistory = pageHistory + page
            pageOrigins[pageHistory.size] = PageOrigin(setting, typing, captureMode, metricSession)
        }
        if (target != "capture") captureMode = ""
        metricSession = nextMetricSession
        setting = null
        page = target
        typing = destination == "typing"
        if (destination == "devices") { listCameras(); listHeadsets() }
    }
    private fun closePreference() { showSettings = false; setting = null; preferenceEditorRevision++ }
    private fun openPreference(key: String) {
        if (key == "voice-config") { showHelperSetup = true; return }
        if (key == "local-voice") {
            queuedCommand = "${prefs.helperName}, wake up"
            val state = GarageAidRuntime.state.value
            if(state.running && !state.textOnly) { queuedCommand = null; command("${prefs.helperName}, wake up") }
            else if(state.textOnly) stopThen(PendingStopAction(prefs.accountKey, "voice")) else requestStart()
            return
        }
        if(key in setOf("helper-name", "recognition", "server", "tts", "playback", "limits")) { setting = key; return }
        navigate(key)
    }
    private fun goBack() {
        if (page == "capture" && captureMode.isNotEmpty()) { captureMode = ""; return }
        if(page in setOf("app-view", "appearance", "devices")) preferenceEditorRevision++
        if (typing) { typing = false; return }
        val previous = pageHistory.indexOfLast { prefs.appView == AppView.WORKSHOP || it !in setOf("clients", "worklog", "adapters") }
        val origin = pageOrigins[previous + 1]
        page = pageHistory.getOrNull(previous) ?: "home"
        trimHistory(previous.coerceAtLeast(0))
        setting = origin?.setting
        typing = origin?.typing ?: false
        captureMode = origin?.capture.orEmpty()
        metricSession = origin?.metrics
        if (page == "devices") { listCameras(); listHeadsets() }
    }
    private fun trimHistory(size: Int) {
        pageHistory = pageHistory.take(size)
        pageOrigins.keys.removeAll { it > size }
    }
    private fun workspaceStateKey(route: String, editor: String? = null, serverEditor: Boolean = false, session: String? = null): String {
        val revision = if (editor != null || serverEditor || route in setOf("app-view", "appearance", "devices")) preferenceEditorRevision else 0
        return "${prefs.accountKey}:$route:${editor.orEmpty()}:$revision:${if (serverEditor) "server" else ""}:${session.orEmpty()}"
    }

    private fun navigateUp(savedPages: SaveableStateHolder) {
        if (showSettings) { closePreference(); return }
        if (setting == "limits") { closePreference(); return }
        val workshop = prefs.appView == AppView.WORKSHOP
        val parent = if (setting == null && page == "metrics" && metricSession != null) "metrics"
            else workspaceParent(setting ?: page, workshop) ?: return
        if (setting != null) {
            closePreference()
            if (page == parent) return
        }
        if (page in setOf("app-view", "appearance", "devices")) preferenceEditorRevision++
        if (parent == "metrics") savedPages.removeState(workspaceStateKey("metrics"))
        val previous = pageHistory.indexOfLast { it == parent }
        if (previous >= 0) trimHistory(previous)
        else {
            pageHistory = generateSequence(workspaceParent(parent, workshop)) { workspaceParent(it, workshop) }.toList().asReversed()
            pageOrigins.clear()
        }
        page = parent
        typing = false
        captureMode = ""
        metricSession = null
    }
    private fun awakeCommand(text: String) {
        val state = GarageAidRuntime.state.value
        if (!state.running) {
            ContextCompat.startForegroundService(this, Intent(this, GarageAidService::class.java).putExtra(GarageAidService.TYPED_ONLY, true).putExtra(GarageAidService.TEXT, text))
        }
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
            "photo" -> { navigate("capture"); captureMode = "photo" }
            "video" -> {
                val assistantVideo = if (usesPhoneActivities()) PhoneActivities.snapshot(this, prefs.accountKey)
                    .firstOrNull { it.kind == PhoneActivity.VIDEO && it.assistant && !it.phase.terminal } else null
                if (assistantVideo != null) openActivity(assistantVideo)
                else { navigate("capture"); captureMode = "video" }
            }
            else -> navigate(action)
        }
    }

    private fun openActivity(item: ActivityStatus) {
        when (item.kind) {
            PhoneActivity.OBD -> {
                openedObdSession = item.id
                navigate("activity-metrics")
            }
            PhoneActivity.BLUETOOTH -> if (page != "obd-bluetooth" || setting != null) navigate("obd-bluetooth")
            PhoneActivity.VIDEO -> {
                if (page == "capture" && captureMode == "video") return
                openedVideoStatus = item
                navigate("video-status")
            }
        }
    }

    @Composable
    private fun VideoStatusPage(item: ActivityStatus) {
        UiLocation("/capture/video", "Control or open the current video recording.")
        val revision by PhoneActivities.revision.collectAsStateWithLifecycle()
        val status = remember(revision, item, prefs.accountKey) {
            PhoneActivities.snapshot(this, prefs.accountKey).firstOrNull { it.kind == item.kind && it.id == item.id }
        }
        WorkspacePage("Video", ::goBack) {
            when (status?.phase ?: item.phase.takeIf { it.terminal }) {
                ActivityPhase.RECORDING -> TaskAction({
                    startService(Intent(this@MainActivity, GarageAidService::class.java)
                        .setAction(GarageAidService.FINISH_VIDEO).putExtra("video", item.id))
                }, label = "Stop recording", primary = true)
                ActivityPhase.SAVING -> CircularProgressIndicator()
                ActivityPhase.SAVED -> {
                    TaskAction({ openSavedVideo(item.id) }, label = "Open saved video", primary = true)
                    TaskAction(::openFiles, label = "Browse saved files", primary = false)
                }
                else -> Text("The recording ended before a video could be saved.")
            }
        }
    }

    private fun openSavedVideo(id: String) {
        val document = "${LibraryDocumentsProvider.owner(prefs)}:$id"
        val uri = android.provider.DocumentsContract.buildDocumentUri(LibraryDocumentsProvider.AUTHORITY, document)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) { openFiles() }
    }
    @Composable private fun GarageAidScreen() {
        val highlight = MaterialTheme.colorScheme.primary.toArgb()
        val highlightSurface = MaterialTheme.colorScheme.surface.toArgb()
        SideEffect { UiFilesystem.highlightColor = highlight; UiFilesystem.highlightSurface = highlightSurface }

        var aiEnabled by remember(prefs.accountKey) { mutableStateOf(prefs.aiAccess) }
        LaunchedEffect(prefs.accountKey) {
            PhoneObdLink.releaseIfChanged(prefs.accountKey, prefs.obdBluetoothAddress)
            val client = BackendClient(prefs)
            val account = prefs.accountKey
            GarageAidRuntime.state.update { it.copy(uiProtocolAvailable = false, uiProtocolAccount = account) }
            try {
                val access = JSONObject(client.json("/v1/access"))
                if(prefs.accountKey != account) return@LaunchedEffect
                prefs.aiAccess = access.getBoolean("ai"); aiEnabled = prefs.aiAccess; settingsRevision++
                val ui = JSONObject(client.json("/v1/ui"))
                val operations = ui.getJSONArray("operations").let { a -> (0 until a.length()).map(a::getString).toSet() }
                check(ui.getInt("protocol") == 1 && ui.getString("tool") == "app.ui" &&
                    operations.containsAll(setOf("list","read","search","open","point","act")) &&
                    (!prefs.aiAccess || ui.getBoolean("enabled")))
                if(prefs.accountKey == account) GarageAidRuntime.state.update { it.copy(uiProtocolAvailable = true, uiProtocolAccount = account) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                if(prefs.accountKey == account) GarageAidRuntime.status("UI assistance could not verify the server. Check the connection or update the server, then reopen GarageAid. Your saved work and touch controls are available.")
            }
            finally { client.close() }
        }
        var view by remember(prefs.accountKey, settingsRevision) { mutableStateOf(prefs.appView) }
        if (view == null) {
            androidx.activity.compose.BackHandler(view != null) { goBack() }
            Surface(Modifier.fillMaxSize().systemBarsPadding()) { AppViewChooser(view, if(view != null) ::goBack else null) { chosen -> prefs.appView = chosen; view = chosen; page = "home"; trimHistory(0) } }
            return
        }
        if (showHelperSetup) {
            Surface(Modifier.fillMaxSize()) { SetupGuide(prefs) { showHelperSetup = false; selected = prefs.source; selectedVideo = prefs.videoSource; page = "home"; settingsRevision++ } }
            return
        }
        val state by GarageAidRuntime.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.running, state.status) { if(state.running && (state.status.startsWith("Asleep") || state.status.startsWith("Listening"))) queuedCommand?.let { queuedCommand = null; awakeCommand(it) } }
        var pinned by rememberSaveable(page) { mutableStateOf(false) }
        var workbenchTask by remember(prefs.accountKey, page) { mutableStateOf("") }
        val protected = page == "configuration" || page.startsWith("settings-") || page.startsWith("storage-") || workbenchTask.isNotBlank() || pinned || setting != null || showSettings || page in setOf("capture", "video-status", "app-view", "appearance", "permissions", "voice-settings", "advanced", "devices", "vehicles", "diagnostics", "saved-scans", "metrics", "activity-metrics", "obd-connection", "obd-bluetooth", "voice-check", "camera-recovery", "storage", "connections", "clients", "worklog", "adapters")
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        DisposableEffect(page, protected, workbenchTask, lifecycle, prefs.accountKey) {
            val owner = prefs.accountKey
            fun sync() { if(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) WorkbenchFocus.set(page, protected, owner, workbenchTask) else WorkbenchFocus.clear(owner) }
            val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> sync() }
            lifecycle.addObserver(observer); sync()
            onDispose { lifecycle.removeObserver(observer); WorkbenchFocus.clear(owner) }
        }
        var deleteDialog by remember { mutableStateOf<LibraryDatabase.Session?>(null) }
        androidx.activity.compose.BackHandler(pageHistory.isNotEmpty() || page != "home" || setting != null || showSettings || typing) { if(showSettings || setting != null) closePreference() else goBack() }
        LaunchedEffect(state.navigationRequest) {
            state.navigationRequest?.let { request ->
                if (request.explicit || !protected) {
                    if (request.destination == "obd-guide") { ObdGuide.invite(prefs.accountKey); navigate("obd-connection") }
                    else navigate(request.destination)
                }
                GarageAidRuntime.state.update { if(it.navigationRequest?.id == request.id) it.copy(navigationRequest = null) else it }
            }
        }
        val snackbar = remember { SnackbarHostState() }
        val phoneActivities = usesPhoneActivities()
        val activities = if (phoneActivities) rememberPhoneActivities(prefs.accountKey) else emptyList()
        val focusedVideo = phoneActivities && (page == "video-status" || page == "capture" && captureMode == "video")
        LaunchedEffect(state.status, focusedVideo) {
            if (focusedVideo) snackbar.currentSnackbarData?.dismiss()
            else if(state.status.isNotBlank() && state.status != "Choose what GarageAid can see" && listOf("Asleep", "Listening", "Loading", "Thinking", "Speaking").none { state.status.startsWith(it) } &&
                !(phoneActivities && state.status.startsWith("Recording video"))) {
                snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(state.status)
            }
        }
        val savedPages = rememberSaveableStateHolder()
        val workspaceTitles = remember(prefs.accountKey, page, setting, showSettings, metricSession) { WorkspaceTitles() }
        val workspaceUp = remember(workspaceTitles) { WorkspaceUp() }
        Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Column(Modifier.fillMaxSize()) {
                WorkspaceTopBar(
                    onBack = workspaceUp.action ?: if(page != "home" || setting != null || showSettings) ({ navigateUp(savedPages) }) else null,
                    pinned = pinned.takeUnless { focusedVideo }, onPin = { pinned = it },
                    title = workspaceTitles.title,
                ) {
                    if(aiEnabled && !focusedVideo) VoiceToolbarButton(state, { if(state.running && !state.textOnly && state.mode == ListeningMode.AWAKE) command("${prefs.helperName}, sleep") else if(state.running && !state.textOnly) command("${prefs.helperName}, wake up") else { queuedCommand = "${prefs.helperName}, wake up"; if(state.textOnly) stopThen(PendingStopAction(prefs.accountKey, "voice")) else requestStart() } }, enabled = captureMode.isBlank())
                }
                if(!phoneActivities && state.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if(state.activity == InteractionActivity.RECORDING) "Recording video with audio" else "Saving video…", Modifier.weight(1f)); TaskAction({ command("${prefs.helperName}, stop video") }, enabled = state.activity == InteractionActivity.RECORDING, label = "Finish", primary = false)
                }
                Box(Modifier.weight(1f)) {
                    // Each workspace retains its own scroll, forms and selected evidence across navigation.
                    CompositionLocalProvider(LocalTaskWorkspace provides true, LocalWorkspaceTitles provides workspaceTitles, LocalWorkspaceUp provides workspaceUp) {
                    SettingsAdaptivePane(prefs, page, setting, ::openPreference, { closePreference(); navigate("configuration") }) {
                    savedPages.SaveableStateProvider(workspaceStateKey(page, setting, showSettings, metricSession)) {
                        if (showSettings) SettingsDialog("server")
                        else if (setting != null) {
                            when(val key = setting!!) {
                                "helper-name" -> HelperNameDialog()
                                "recognition", "server" -> FocusedSettings(key)
                                else -> SettingSheet(key, state)
                            }
                        } else when(page) {
                            "home", "clients", "worklog" -> WorkbenchScreen(prefs, page, ::navigate, ::goBack) { workbenchTask = it }
                            "vehicles" -> VehiclesScreen(prefs, ::goBack, {}, foreground = setting == null && !showSettings)
                            "diagnostics", "saved-scans" -> DiagnosticsWorkspace(prefs, page == "saved-scans", ::navigate, ::goBack)
                            // A retained-session link has separate saved state from the live Metrics menu.
                            "metrics" -> key(metricSession) {
                                ObdMetricsWorkspace(prefs, initialSession = metricSession, dismiss = ::goBack, openConnection = { navigate("obd-connection") })
                            }
                            "activity-metrics" -> key(openedObdSession) {
                                ObdMetricsWorkspace(prefs, initialSession = openedObdSession, dismiss = ::goBack, openConnection = { navigate("obd-connection") })
                            }
                            "obd-connection", "adapters" -> ObdSettings(prefs, ::goBack, { navigate("vehicles") },
                                openBluetooth = if (phoneActivities) ({ navigate("obd-bluetooth") }) else null)
                            "obd-bluetooth" -> PhoneBluetoothPage(prefs, ::goBack, { navigate("obd-connection") })
                            "voice-check", "camera-recovery", "connections" -> SettingSheet(page, state, ::goBack)
                            "storage" -> AppStoragePage(prefs, ::goBack,
                                up = if (pageHistory.lastOrNull() == "capture") ::goBack else null,
                                files = ::openFiles, downloads = { navigate("storage-downloads") },
                                cache = { navigate("storage-cache") }, limits = { openPreference("limits") })
                            "storage-downloads" -> StorageDownloadsPage(prefs, ::goBack)
                            "storage-cache" -> StorageCachePage(::goBack)
                            "devices" -> DevicesScreen(state)
                            "configuration" -> Column { PageBar("Settings", ::goBack); Configuration(prefs, settingsRevision, sourceLabel(prefs.configuredCamera), ::openPreference) }
                            "app-view" -> SettingsWorkspacePage(prefs, ::goBack) { settingsRevision++; goBack() }
                            "appearance" -> SettingsAppearancePage(prefs, ::goBack,
                                openActivities = if (phoneActivities) ({ navigate("settings-activities") }) else null) { settingsRevision++; goBack() }
                            "settings-activities" -> PhoneActivitySettings(::goBack)
                            "permissions" -> SettingsPermissionsPage(::goBack) { navigate("obd-connection") }
                            "voice-settings", "advanced", "settings-help", "about" -> SettingsLinksPage(page, prefs, ::goBack, ::openPreference)
                            "library" -> LibraryWorkspace(state) { destination -> navigate(destination) }
                            "sessions" -> Dialogs(state, { id -> openSavedDialog(id); navigate("dialog") }, ::createDialog, { id -> LocalLibrary(this@MainActivity,prefs).use { lib -> lib.index.session(id)?.let { it.closed = true; lib.index.save(it) } }; refreshFiles() }, { id -> deleteDialog = state.sessions.firstOrNull { it.id == id } }, ::searchSavedDialogs, ::goBack)
                            "capture" -> CaptureWorkspace()
                            "video-status" -> openedVideoStatus?.let { VideoStatusPage(it) }
                                ?: WorkspacePage("Video", ::goBack) {
                                    TaskAction(::openFiles, label = "Browse saved files", primary = false)
                                }
                            "dialog" -> Column {
                                PageBar("Conversation", ::goBack, onUp = if (typing) ({ typing = false }) else null)
                                Box(Modifier.weight(1f)) { Conversation(state) { request ->
                                    if (request.task == RecoveryTask.STORAGE) {
                                        RecoveryCard("Check space for video", "Check available space before recording.", "Review recording", onAction = {
                                            navigate("capture")
                                            captureMode = "video"
                                        })
                                    } else RecoveryCard("Review access", "Your accepted work and conversation are kept.", "Open recovery", onAction = {
                                        navigate(when (request.task) {
                                            RecoveryTask.CAMERA -> "camera-recovery"
                                            RecoveryTask.VOICE -> "voice-check"
                                            else -> "connections"
                                        })
                                    })
                                } }
                                AttachmentTray(state, state.importingAttachments, ::detachFile)
                                if (typing) {
                                    Composer(state, prefs, ::awakeCommand, if (aiEnabled) "Ask GarageAid…" else "Enter a local command…")
                                } else if (aiEnabled) Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TaskAction({ typing = true }, label = "Type a question", primary = false)
                                    TaskAction(::pickFiles, label = "Attach files", primary = false)
                                }
                            }
                            else -> WorkbenchScreen(prefs,"home",::navigate,::goBack) { workbenchTask = it }
                        }
                    }
                    }
                    }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(8.dp))
                }
                if (!showSettings) PhoneActivityBar(activities, ::openActivity)
            }
        }
        }
        if(state.pendingConfirmation) AlertDialog(onDismissRequest = { command("cancel") }, title = { Text("Confirm deletion") }, text = { Text(state.status) }, confirmButton = { TaskAction({ awakeCommand("Confirm deletion") }, label = "Delete", primary = false) }, dismissButton = { TaskAction({ awakeCommand("cancel") }, label = "Cancel", primary = false) })
        deleteDialog?.let { item -> AlertDialog(onDismissRequest = { deleteDialog = null }, title = { Text("Delete dialog?") }, text = { Text("${item.title}\nSaved files remain on your phone.") }, confirmButton = { TaskAction({ deleteDialog = null; awakeCommand("@delete-session:${item.id}") }, label = "Continue", primary = false) }, dismissButton = { TaskAction({ deleteDialog = null }, label = "Cancel", primary = false) }) }
    }

    private fun searchSavedDialogs(query: String) {
        val account = prefs.accountKey
        lifecycleScope.launch {
            val normalized = CommandRouter.normalized(query)
            val matches = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalLibrary(this@MainActivity,prefs,account).use { library -> library.index.sessions().filter { session ->
                    !session.configuration && (session.title.contains(normalized,true) || library.index.messages(session.id).any { it.text.contains(normalized,true) })
                }.map { it.id } }
            }
            if(prefs.accountKey == account) GarageAidRuntime.state.update { it.copy(dialogSearchQuery = normalized, dialogSearchMatches = matches) }
        }
    }
    private fun openSavedDialog(id: String) {
        if(GarageAidRuntime.state.value.running) startService(Intent(this,GarageAidService::class.java).setAction(GarageAidService.OPEN_DIALOG).putExtra("session",id))
        else LocalLibrary(this,prefs).use { library -> library.index.session(id)?.let { prefs.selectedDialog = id; prefs.selectionRevision += 1; refreshFiles() } }
    }
    @Composable private fun LibraryWorkspace(state: GarageAidState, open: (String) -> Unit) {
        WorkspacePage("Library", ::goBack) {
            WorkbenchRow("Files", "Photos, video and documents on this phone") { openFiles() }
            WorkbenchRow("Conversations", "${state.sessions.count { !it.configuration }} saved conversations") { open("sessions") }
        }
    }
    @Composable private fun CaptureWorkspace() {
        if(captureMode.isNotEmpty()) {
            WorkspaceUpHandler { captureMode = "" }
            val video = captureMode == "video"
            var reviewSpace by rememberSaveable(captureMode) {
                mutableStateOf(video && !TaskReadiness.storage(this, prefs).ready)
            }
            if (reviewSpace) {
                RecordingStoragePage(prefs, ::goBack, { navigate("storage") }, ::openFiles) { reviewSpace = false }
                return
            }
            MediaCaptureScreen(prefs, video, sourceLabel(prefs.source), ::goBack,
                { captureMode = ""; navigate("devices") }, ::openFiles, { refreshFiles() }, { reviewSpace = true })
            return
        }
        WorkspacePage("Capture media", ::goBack) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { railAction("photo") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    GarageAidIcon(R.drawable.ui_photo, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Take photo")
                }
                OutlinedButton(
                    onClick = { railAction("video") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    GarageAidIcon(R.drawable.ui_video, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Record video")
                }
            }
            Column(Modifier.padding(top = 8.dp)) {
                SettingRow(R.drawable.ui_photo, "Camera", sourceLabel(prefs.configuredCamera), { navigate("devices") })
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val style = MaterialTheme.typography.bodyMedium
                    val color = MaterialTheme.colorScheme.onSurfaceVariant
                    Text("Captures stay on this phone. Sending is a separate action.", color = color, style = style)
                    Text("Voice pauses while the camera is open.", color = color, style = style)
                }
            }
        }
    }

    @Composable private fun HelperNameDialog() {
        var chosen by rememberSaveable { mutableStateOf(prefs.helperName) }
        val state by GarageAidRuntime.state.collectAsStateWithLifecycle()
        val firstRun = !prefs.helperNameConfigured
        val editable = state.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)
        PreferenceEditor(
            title = "Helper name",
            onBack = ::closePreference,
            text = {
                Column {
                    AssistantNameInput(chosen, { chosen = it }, enabled = editable)
                    if (!editable) Text("Stop and save the video before changing the helper name.")
                    else if (state.running) Text("Listening will stop when you save the new name.")
                }
            },
            confirmButton = { TaskAction(enabled = editable && AssistantName.valid(chosen), onClick = {
                if (GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TaskAction
                if (GarageAidRuntime.state.value.running) stop()
                prefs.helperName = chosen
                GarageAidRuntime.state.update { it.copy(helperName = prefs.helperName, recoveryHistory = prefs.recoveries()) }
                settingsRevision++; showHelperSetup = false; closePreference()
            }, label = if (firstRun) "Continue" else "Save", primary = false) },
            dismissButton = { if (!firstRun) TaskAction(onClick = { showHelperSetup = false; closePreference() }, label = "Cancel", primary = false) },
        )
    }

    @Composable private fun DevicesScreen(state: GarageAidState) {
        var chosen by rememberSaveable { mutableStateOf(prefs.configuredCamera) }
        var activeCamera by remember { mutableStateOf(prefs.source) }
        LaunchedEffect(state.photoSource) { while (true) { activeCamera = prefs.source; kotlinx.coroutines.delay(1000) } }
        val editable = state.activity == InteractionActivity.IDLE
        val available = (cameras + headsets).filter { it.first != "screen" }
        PreferenceEditor("Camera", ::goBack, {
            TaskAction(enabled = editable && available.any { it.first == chosen }, onClick = {
                if(GarageAidRuntime.state.value.activity != InteractionActivity.IDLE) return@TaskAction
                saveCaptureSources(chosen, chosen.takeIf(::supportsVideo).orEmpty()); settingsRevision++; goBack()
            }, label = "Save camera", primary = true)
        }, { TaskAction(::goBack, label = "Cancel", primary = false) }) {
            Text("One default camera for photos and video.")
            CameraAccessRow(chosen, editable)
            PreferenceSection("Default camera")
            available.forEach { (id, label) -> PreferenceChoice(label, "${if(supportsVideo(id)) "Photos and video" else "Photos only"} · ${AccessStatus.from(if(id.startsWith("usb:")) UsbCameraSource.accessAllowed(this@MainActivity,id) else ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED).label}", chosen == id, editable) { chosen = id } }
            if(available.isEmpty()) Text("No available cameras found. Check access or connect a supported USB camera.")
            if(prefs.configuredCamera.isNotBlank() && available.none { it.first == prefs.configuredCamera }) Text("Configured camera: ${sourceLabel(prefs.configuredCamera)} · Not currently available")
            Text("Active camera: ${sourceLabel(activeCamera)}", style = MaterialTheme.typography.titleMedium)
            Text("An explicit selection by you or the assistant takes priority until first use, then for 120 seconds after the last successful use. Recording keeps its camera until it stops. Opening or closing a page never resets the timer.", style = MaterialTheme.typography.bodySmall)
            if(!editable) Text("Finish the current action before changing the camera.")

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
    @Composable private fun SettingSheet(key: String, state: GarageAidState, dismissTask: (() -> Unit)? = null) {
        if (key == "obd-metrics") {
            ObdMetricsWorkspace(prefs, initialSession = metricSession, dismiss = { setting = null }, openConnection = { setting = "obd" })
            return
        }
        if (key == "obd") {
            ObdSettings(prefs, dismiss = { setting = null }, openVehicles = { setting = "vehicle-picker" })
            return
        }
        if (key == "vehicle-picker") {
            RecoveryPage({ setting = "obd" }, onUp = { setting = "obd" }) {
                VehiclesScreen(prefs, onBack = { setting = "obd" }, onSelected = { setting = "obd" })
            }
            return
        }
        if (key in setOf("voice-check", "camera-recovery", "connections")) {
            fun finishRecovery() { if(dismissTask != null) dismissTask() else setting = null }
            RecoveryPage(::finishRecovery) {
                when (key) {
                    "voice-check" -> VoiceCheck(prefs, state, { prefs.reviewRecoveries(RecoveryTask.VOICE, state.selectedDialog); finishRecovery(); navigate("typing") }, ::finishRecovery)
                    "camera-recovery" -> CameraRecovery(prefs, state, ::finishRecovery)
                    else -> Column(Modifier.fillMaxSize()) { PageBar("Connections", ::finishRecovery); Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { ConnectionHealth(prefs) } }
                }
            }
            return
        }
        var voiceProvider by rememberSaveable { mutableStateOf(prefs.voiceProvider) }
        var liveAvailable by remember { mutableStateOf<Boolean?>(null) }
        var liveStatus by remember { mutableStateOf("Checking the AI service…") }
        LaunchedEffect(key) {
            if (key == "tts") {
                val client = BackendClient(prefs)
                try {
                    liveAvailable = JSONObject(client.json("/v1/voice")).getJSONObject("gemini_live").getBoolean("available")
                    liveStatus = if (liveAvailable == true) "The AI service is configured on the server" else "Gemini is unavailable. Vosk local commands remain available; your Gemini preference is kept."
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    liveStatus = e.userMessage("Could not check the AI service. Check the server connection")
                } finally { client.close() }
            }
        }
        var rate by rememberSaveable { mutableFloatStateOf(prefs.ttsRate) }
        var seconds by rememberSaveable { mutableIntStateOf(prefs.recordingSeconds) }
        var mib by rememberSaveable { mutableIntStateOf(prefs.recordingMiB) }
        val title = when(key) { "tts" -> "Voice assistance"; "playback" -> "Local playback"; "limits" -> "Recording limits"; "obd" -> "OBD-II"; else -> "Add device" }
        PreferenceEditor(title = title, onBack = ::closePreference, text={
            Column(verticalArrangement=Arrangement.spacedBy(16.dp)) {
                when(key) {
                    "tts" -> {
                        PreferenceChoice("Automatic · Recommended", "Gemini AI when available. Bundled Vosk local commands take over automatically if AI is unavailable.", voiceProvider == VoiceProvider.GEMINI_LIVE) { voiceProvider = VoiceProvider.GEMINI_LIVE }
                        PreferenceChoice("Local commands only", "Fixed English commands and Android speech playback. No offline AI answers.", voiceProvider == VoiceProvider.LOCAL) { voiceProvider = VoiceProvider.LOCAL }
                        if (voiceProvider == VoiceProvider.GEMINI_LIVE) {
                            Text("The AI service transcribes speech, prepares an answer, and speaks. Audio goes through the server. Usage is paid and requires internet.")
                            Text(liveStatus, color = if (liveAvailable == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Wake detection and device commands run on your phone.", style = MaterialTheme.typography.bodySmall)
                        }
                        if(state.running) Text("Listening stops before applying this change.", style=MaterialTheme.typography.bodySmall)
                    }
                    "playback" -> {
                        Text("English · Android system voice")
                        Text("Speech rate: ${"%.1f".format(rate)}×")
                        Slider(value=rate,onValueChange={rate=it},valueRange=0.5f..2f,steps=14,
                            modifier=Modifier.uiHelp("Set local spoken answer speed from 0.5 to 2 times normal.", "speech-rate", name="Speech rate"))
                        TaskAction(onClick={openRecoverySettings(this@MainActivity,"com.android.settings.TTS_SETTINGS")},label="Open Android speech settings")
                    }
                    "limits" -> {
                        Text("Recording stops when either limit is reached.")
                        Text("Maximum duration · $seconds seconds")
                        Slider(seconds.toFloat(),{seconds=it.toInt()},valueRange=5f..120f,steps=114,
                            modifier=Modifier.uiHelp("Set maximum video recording duration from 5 to 120 seconds. Save changes keeps the change.", "duration", name="Duration"))
                        Text("Maximum file size · $mib MiB")
                        Slider(mib.toFloat(),{mib=it.toInt()},valueRange=5f..200f,steps=194,
                            modifier=Modifier.uiHelp("Set maximum video recording size from 5 to 200 MiB. Save changes keeps the change.", "file-size", name="File size"))
                        Text("Estimated space needed · ${recordingHeadroom(RecordingSpace.required(seconds, mib))}")
                        Text("Recording needs room for temporary audio and video files while it saves the final video.", style = MaterialTheme.typography.bodyMedium)
                        if(state.activity!=InteractionActivity.IDLE)Text("Wait for the current action to finish.",style=MaterialTheme.typography.bodySmall)
                    }
                    else -> {
                        SettingRow(R.drawable.ui_video,"Connect camera","USB or phone camera",{setting=null;requestCameras()})
                        SettingRow(R.drawable.ui_obd,"Connect OBD dongle","Bluetooth, Wi-Fi or USB · Pairing help",{navigate("obd")})
                    }
                }
            }
        },confirmButton={
            TaskAction(enabled=(key!="limits"||state.activity==InteractionActivity.IDLE)&&(key !in setOf("tts","playback")||state.activity !in setOf(InteractionActivity.RECORDING,InteractionActivity.FINALIZING)),onClick={
                if (key in setOf("tts","playback") && GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TaskAction
                if (key == "limits" && GarageAidRuntime.state.value.activity != InteractionActivity.IDLE) return@TaskAction
                when(key) { "tts"->{if(state.running)stop();prefs.voiceProvider=voiceProvider};"playback"->{if(state.running)stop();prefs.ttsRate=rate};"limits"->{prefs.recordingSeconds=seconds;prefs.recordingMiB=mib} }
                settingsRevision++;closePreference()
            }, label = if(key in listOf("tts","playback","limits"))if(key=="tts"&&state.running)"Stop and save" else "Save changes" else "Close", primary = true)
        },dismissButton={if(key in listOf("tts","playback","limits"))TaskAction(onClick=::closePreference, label = "Cancel", primary = false)})
    }

    @Composable private fun SettingsDialog(kind: String? = null) {
        val liveState by GarageAidRuntime.state.collectAsStateWithLifecycle()
        var url by rememberSaveable { mutableStateOf(prefs.serverUrl) }
        var token by remember { mutableStateOf(prefs.token) }
        var transcriptionEngine by rememberSaveable { mutableStateOf(prefs.transcriptionEngine) }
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
        PreferenceEditor(onBack = ::closePreference, title = if (kind == "server") "Server access" else if (kind == "recognition") "Speech recognition" else "Settings", text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (kind != "server") {
                Text("These choices apply to Local commands only. Automatic assistance sends audio through the server to Gemini and uses bundled Vosk when AI is unavailable, regardless of this choice.")
                TranscriptionEngine.entries.forEach { engine ->
                    val enabled = engine != TranscriptionEngine.ANDROID || androidAvailability?.let { it.ready || it.canDownload } == true
                    PreferenceChoice(engine.label, when(engine) {
                        TranscriptionEngine.VOSK -> "Bundled English recognition on this phone."
                        TranscriptionEngine.ANDROID -> "Android’s on-device English recognition."
                        TranscriptionEngine.OPENAI -> "Audio transcription through the server."
                    }, transcriptionEngine == engine, enabled) { transcriptionEngine = engine }
                    if (engine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) Text(androidAvailability?.message ?: "Checking Android availability…", style = MaterialTheme.typography.bodySmall)
                }
                if (transcriptionEngine == TranscriptionEngine.ANDROID) {
                    if (androidAvailability?.canDownload == true) TaskAction(enabled = !androidBusy, onClick = { checkAndroid(true) }, label = "Download Android English", primary = false)
                    TaskAction(enabled = !androidBusy, onClick = { checkAndroid(false) }, label = "Check Android", primary = false)
                    if (androidStatus.isNotBlank()) Text(androidStatus)
                }
                Text(when (transcriptionEngine) {
                    TranscriptionEngine.VOSK -> "In Local commands mode, Vosk keeps audio on your phone. Your question and photo are sent to the server for an answer. Part names may be transcribed incorrectly."
                    TranscriptionEngine.ANDROID -> "In Local commands mode, Android keeps audio on your phone; your question and photo go to the server for an answer."
                    TranscriptionEngine.OPENAI -> "In Local commands mode, your audio question goes to OpenAI through the server. Transcription is paid; the API key stays on the server."
                })
                }
                if (kind != "recognition") {
                Text("Normal installations use the preconfigured GarageAid service. You do not need to enter an AI key. These optional controls are for an installation managed by your administrator.")
                Text("Changing servers can switch the account and library. Saved work remains with the original account. Use HTTPS, or a private Tailscale HTTP address. Provider keys stay on the backend.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(url, { url = it }, label = { Text("Server address (HTTPS)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, label = { Text("Access token") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
                if (liveState.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) Text("Stop and save the video first.", style = MaterialTheme.typography.bodySmall)
                else if (liveState.running) Text("GarageAid will stop before applying changes.", style = MaterialTheme.typography.bodySmall)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { TaskAction(enabled = liveState.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING), onClick = {
            if (GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TaskAction
            val parsed = ServerAddress.normalize(url)
            if (kind != "server" && transcriptionEngine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) error = androidAvailability?.message ?: "Wait for the Android English check to finish"
            else if (kind != "recognition" && parsed == null) error = "Use HTTPS or a Tailscale HTTP address (100.64–127.x.x), without query parameters, fragments, or passwords"
            else if (kind != "recognition" && token.trim().length < 32) error = "The token must contain at least 32 characters"
            else {
                saveSettings(kind, parsed, token, transcriptionEngine)
            }
        }, label = if (liveState.running) "Stop and save" else "Save", primary = false) }, dismissButton = { TaskAction(onClick = ::closePreference, label = "Cancel", primary = false) })
    }
}
