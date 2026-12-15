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
import com.bluegrain.garageaid.ui.phone.PhoneRoot
import com.bluegrain.garageaid.ui.tablet.TabletRoot
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import java.util.UUID

class MainActivity : ComponentActivity() {
    internal lateinit var prefs: GarageAidPreferences
    internal var cameras by mutableStateOf<List<Pair<String, String>>>(emptyList())
    internal var headsets by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var headsetPermissionPending = false
    internal var selected by mutableStateOf("")
    internal var showHelperSetup by mutableStateOf(false)
    internal var selectedVideo by mutableStateOf("")
    private var cameraPermissionPending = false
    private var initialLaunch = true
    internal var page by mutableStateOf("chat")
    internal var captureMode by mutableStateOf("")
    internal var chatCaptureTarget by mutableStateOf<ChatCaptureTarget?>(null)
        private set
    internal var pageHistory by mutableStateOf<List<String>>(emptyList())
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
    internal fun pickFiles() {
        val state = GarageAidRuntime.state.value
        if (state.importingAttachments || state.activity != InteractionActivity.IDLE) return
        pendingFileAccount = prefs.accountKey; pendingFileDialog = state.selectedDialog
        try { filePicker.launch(arrayOf("*/*")) }
        catch (_: android.content.ActivityNotFoundException) { pendingFileAccount = null; pendingFileDialog = null; GarageAidRuntime.status("Install or enable an Android file picker to attach files") }
    }
    internal fun openChatCapture(mode: String) {
        val state = GarageAidRuntime.state.value
        if (page != "chat" || setting != null || state.importingAttachments || state.activity != InteractionActivity.IDLE) return
        val dialog = state.selectedDialog
        if (dialog != null) {
            val session = state.sessions.firstOrNull { it.id == dialog }
            if (session == null || session.closed || session.configuration) {
                GarageAidRuntime.status("Choose an open chat before attaching a capture.")
                return
            }
        }
        navigate("capture")
        captureMode = mode
        chatCaptureTarget = ChatCaptureTarget(
            prefs.accountKey, prefs.appViewRevision, dialog ?: UUID.randomUUID().toString(), dialog == null,
        )
    }

    internal fun finishLocalCapture(media: LibraryDatabase.Media, target: ChatCaptureTarget?): Boolean {
        if (target == null) {
            refreshFiles()
            return false
        }
        if (prefs.accountKey != target.account || prefs.appViewRevision != target.viewRevision) return false
        var createdSession: String? = null
        try {
            LocalLibrary(this, prefs, target.account).use { library ->
                if (library.stageChatCapture(media.id, target.dialog, target.newChat)) {
                    createdSession = target.dialog
                    val state = GarageAidRuntime.state.value
                    if (!state.running && prefs.selectedDialog == null) {
                        prefs.moveNewDraft(target.dialog, target.account)
                        prefs.selectedDialog = target.dialog
                    }
                }
            }
            return true
        } finally {
            refreshFiles(createdSession)
        }
    }

    internal fun openFiles() {
        val uri = android.provider.DocumentsContract.buildRootUri(LibraryDocumentsProvider.AUTHORITY, LibraryDocumentsProvider.owner(prefs))
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, android.provider.DocumentsContract.Root.MIME_TYPE_ITEM)) }
        catch (_: android.content.ActivityNotFoundException) { GarageAidRuntime.status("Open Android Files and choose GarageAid to manage saved files") }
    }
    internal fun refreshFiles(newSession: String? = null) {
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
    internal fun detachFile(item: LibraryDatabase.Media) {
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
        page = AppViewPolicy.restoredRoute(prefs.appView, savedInstanceState?.getString("garageaid-page"), usesPhoneActivities())
        captureMode = savedInstanceState?.getString("capture-mode").orEmpty()
        chatCaptureTarget = restoreChatCapture(savedInstanceState?.getBundle("chat-capture"))
        pageHistory = savedInstanceState?.getStringArrayList("garageaid-page-history").orEmpty().map {
            if (it == "adapters") "diagnostics" else it
        }
        typing = savedInstanceState?.getBoolean("garageaid-typing") ?: false
        preferenceEditorRevision = savedInstanceState?.getInt("preference-editor-revision") ?: 0
        setting = savedInstanceState?.getString("garageaid-setting")?.takeUnless { it == "server" }
        metricSession = savedInstanceState?.getString("garageaid-metric-session")
        if (savedInstanceState?.getString("activity-account") == prefs.accountKey) {
            setupRunRequested = savedInstanceState.getString("adapter-setup-run")
            openedObdSession = savedInstanceState.getString("activity-obd-session")
            val videoId = savedInstanceState.getString("activity-video-id")
            if (videoId != null) openedVideoStatus = PhoneActivities.snapshot(this, prefs.accountKey)
                .firstOrNull { it.kind == PhoneActivity.VIDEO && it.id == videoId }
            for (depth in savedInstanceState.getIntegerArrayList("activity-origins").orEmpty()) {
                savedInstanceState.getBundle("activity-origin-$depth")?.let { data ->
                    pageOrigins[depth] = PageOrigin(data.getString("setting")?.takeUnless { it == "server" }, data.getBoolean("typing"),
                        data.getString("capture").orEmpty(), data.getString("metrics"), restoreChatCapture(data.getBundle("chat-capture")))
                }
            }
        }
        if (savedInstanceState == null) openAdapterSetupNotice(intent)
        enableEdgeToEdge()
        setContent {
            if (LocalConfiguration.current.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP) TabletRoot(this)
            else PhoneRoot(this)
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
        outState.putBundle("chat-capture", chatCaptureTarget?.toBundle())
        outState.putString("garageaid-page", page); outState.putBoolean("garageaid-typing", typing)
        outState.putStringArrayList("garageaid-page-history", ArrayList(pageHistory))
        outState.putString("activity-account", prefs.accountKey)
        outState.putString("adapter-setup-run", setupRunRequested)
        outState.putString("activity-obd-session", openedObdSession)
        outState.putString("activity-video-id", openedVideoStatus?.id)
        outState.putIntegerArrayList("activity-origins", ArrayList(pageOrigins.keys))
        for ((depth, origin) in pageOrigins) outState.putBundle("activity-origin-$depth", Bundle().apply {
            putString("setting", origin.setting)
            putBoolean("typing", origin.typing)
            putString("capture", origin.capture)
            putBundle("chat-capture", origin.chatCapture?.toBundle())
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
        UiFilesystem.attach(this, prefs.accountKey, ::uiBasePath) { target ->
            if(target.setting.isNotEmpty()) { setting = null; navigate("configuration"); setting = target.setting }
            else { setting = null; navigate(target.route) }
        }
        // Rotation and background/foreground transitions attach to the same running service.
        if (initialLaunch) {
            initialLaunch = false
            val state = GarageAidRuntime.state.value
            if (prefs.wanted && !state.running && selected.isNotEmpty() && !showHelperSetup && !state.needsResume) requestStart()
        }
    }
    internal fun uiBasePath(): String = when {
        showHelperSetup -> "/setup"
        page == "video-status" -> "/capture/video"
        else -> UiCatalog.forRoute(page, setting)?.path ?: "/home"
    }

    override fun onPause() {
        UiFilesystem.detach(this)
        super.onPause()
    }
    private fun hasRequiredPermissions(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        (!prefs.source.startsWith("headset:") || headsetPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED })
    internal fun requestStart() {
        if (!prefs.setupComplete) { showHelperSetup = true; return }
        if (prefs.serverUrl.isBlank() || prefs.token.isBlank()) {
            queuedCommand = null
            GarageAidRuntime.status("Install a configured GarageAid build to use voice assistance.")
            return
        }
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
    internal fun command(text: String) {
        startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text))
    }

    private fun launchGarageAid(data: Intent?) {
        try {
            val intent = Intent(this, GarageAidService::class.java).apply { if (data != null) putExtra(GarageAidService.PROJECTION, data) }
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) { GarageAidRuntime.status("Open GarageAid and tap Continue to allow recording") }
    }
    internal fun stop() { stopFor(null) }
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
    internal fun stopThen(action: PendingStopAction) {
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
            else settingsRevision++
        }
    }
    internal fun saveRecognition(recognition: TranscriptionEngine) {
        closePreference()
        stopThen(PendingStopAction(prefs.accountKey, "recognition", recognition = recognition))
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
    internal var registryRequested by mutableStateOf(false)
    internal var setupRunRequested by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openAdapterSetupNotice(intent)
    }

    private fun openAdapterSetupNotice(intent: Intent) {
        if (!BuildConfig.OBD_TRIALS_ENABLED || !prefs.setupComplete || intent.action != ObdSetupWorker.OPEN) return
        val id = intent.data?.takeIf { it.scheme == "garageaid-setup" }?.schemeSpecificPart ?: return
        val adapter = intent.getStringExtra("adapter")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return
        val scope = intent.getStringExtra("scope") ?: return
        val account = prefs.accountKey
        val report = ObdReportStore(this, account)
        if (!scope.startsWith("$account:") || report.setupRun(adapter)?.optString("id") != id) return
        if (scope != prefs.obdScope) {
            val view = AppView.entries.firstOrNull { scope.startsWith("$account:$it:") } ?: return
            val registration = scope.substringAfterLast(':')
            if (ObdMonitoringService.sourceBusy || ObdScriptProcesses.alive() ||
                view == AppView.WORKSHOP && prefs.workshopAdapters.none { it.id == registration }) {
                GarageAidRuntime.status("Open the original adapter after stopping the active operation.")
                return
            }
            runCatching {
                prefs.appView = view
                if (view == AppView.WORKSHOP) prefs.selectWorkshopAdapter(registration)
            }.onFailure {
                GarageAidRuntime.status("Open the original adapter to resume.")
                return
            }
        }
        if (prefs.obdScope != scope || obdConfiguredAdapterDigest(prefs) != adapter) {
            GarageAidRuntime.status("The adapter settings changed. Select the original adapter to resume.")
            return
        }
        navigate("obd-connection")
        setupRunRequested = id
    }
    internal var setting by mutableStateOf<String?>(null)
    internal var metricSession by mutableStateOf<String?>(null)
    internal var openedVideoStatus by mutableStateOf<ActivityStatus?>(null)
    internal var openedObdSession by mutableStateOf<String?>(null)
    internal class ChatCaptureTarget(
        val account: String, val viewRevision: Long, val dialog: String, val newChat: Boolean,
    ) {
        fun toBundle() = Bundle().apply {
            putString("account", account)
            putLong("view-revision", viewRevision)
            putString("dialog", dialog)
            putBoolean("new-chat", newChat)
        }
    }

    private fun restoreChatCapture(bundle: Bundle?): ChatCaptureTarget? {
        val account = bundle?.getString("account") ?: return null
        val dialog = bundle.getString("dialog") ?: return null
        return ChatCaptureTarget(account, bundle.getLong("view-revision"), dialog, bundle.getBoolean("new-chat"))
    }

    private data class PageOrigin(
        val setting: String?, val typing: Boolean, val capture: String, val metrics: String?,
        val chatCapture: ChatCaptureTarget?,
    )
    private val pageOrigins = mutableMapOf<Int, PageOrigin>()
    internal var settingsRevision by mutableIntStateOf(0)
    private var preferenceEditorRevision by mutableIntStateOf(0)
    internal var typing by mutableStateOf(false)
    internal var queuedCommand: String? = null

    internal fun enforceAppView() {
        if (!AppViewPolicy.routeAllowed(prefs.appView, page)) {
            page = "home"
            setting = null
            typing = false
            captureMode = ""
            chatCaptureTarget = null
            metricSession = null
            trimHistory(0)
        }
    }

    internal fun navigate(destination: String) {
        if (!AppViewPolicy.routeAllowed(prefs.appView, destination)) return
        UiFilesystem.checkActionRoute(prefs, destination)
        if(destination in setOf("helper-name", "tts", "playback", "limits", "recognition")) { setting = destination; return }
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
        registryRequested = destination == "adapters"
        val target = when {
            destination == "obd" || destination == "adapters" -> "obd-connection"
            destination == "typing" -> "dialog"
            destination in setOf("tools", "settings") -> "configuration"
            destination == "obd-metrics" || destination.startsWith("obd-metrics:") -> "metrics"
            else -> destination
        }
        val nextMetricSession = destination.substringAfter(':', "").takeIf { target == "metrics" && it.isNotBlank() }
        if (target != page || target == "metrics" && metricSession != nextMetricSession) {
            pageHistory = pageHistory + page
            pageOrigins[pageHistory.size] = PageOrigin(setting, typing, captureMode, metricSession, chatCaptureTarget)
        }
        if (target != "capture") {
            captureMode = ""
            chatCaptureTarget = null
        }
        metricSession = nextMetricSession
        setting = null
        page = target
        typing = destination == "typing"
        if (destination == "devices") { listCameras(); listHeadsets() }
    }
    internal fun closePreference() { setting = null; preferenceEditorRevision++ }
    internal fun openPreference(key: String) {
        if (key == "voice-config") { showHelperSetup = true; return }
        if (key == "local-voice") {
            queuedCommand = "${prefs.helperName}, wake up"
            val state = GarageAidRuntime.state.value
            if(state.running && !state.textOnly) { queuedCommand = null; command("${prefs.helperName}, wake up") }
            else if(state.textOnly) stopThen(PendingStopAction(prefs.accountKey, "voice")) else requestStart()
            return
        }
        if(key in setOf("helper-name", "recognition", "tts", "playback", "limits")) { setting = key; return }
        navigate(key)
    }
    internal fun goBack() {
        if (page == "capture" && captureMode.isNotEmpty()) {
            captureMode = ""
            if (chatCaptureTarget == null) return
            chatCaptureTarget = null
        }
        if(page in setOf("app-view", "appearance", "devices")) preferenceEditorRevision++
        if (typing) { typing = false; return }
        val previous = AppViewPolicy.previousPage(prefs.appView, usesPhoneActivities(), pageHistory)
        val origin = pageOrigins[previous + 1]
        page = pageHistory.getOrNull(previous) ?: if (page == "home") "chat" else "home"
        trimHistory(previous.coerceAtLeast(0))
        setting = origin?.setting
        typing = origin?.typing ?: false
        captureMode = origin?.capture.orEmpty()
        chatCaptureTarget = origin?.chatCapture
        metricSession = origin?.metrics
        if (page == "devices") { listCameras(); listHeadsets() }
    }
    internal fun trimHistory(size: Int) {
        pageHistory = pageHistory.take(size)
        pageOrigins.keys.removeAll { it > size }
    }
    internal fun workspaceStateKey(route: String, editor: String? = null, session: String? = null): String {
        val revision = if (editor != null || route in setOf("app-view", "appearance", "devices")) preferenceEditorRevision else 0
        // Preserve Workshop's registry navigation separately from Personal's single adapter.
        val stateRoute = if (route == "obd-connection" && prefs.appView == AppView.WORKSHOP) "adapters" else route
        return "${prefs.accountKey}:$stateRoute:${editor.orEmpty()}:$revision::${session.orEmpty()}"
    }

    internal fun navigateUp(removeSavedPage: (String) -> Unit) {
        if (setting == "limits") { closePreference(); return }
        val parent = when {
            setting == null && page == "metrics" && metricSession != null -> "metrics"
            setting == null && page == "sessions" && pageHistory.lastOrNull() == "chat" -> "chat"
            else -> workspaceParent(setting ?: page) ?: return
        }
        if (setting != null) {
            closePreference()
            if (page == parent) return
        }
        if (page in setOf("app-view", "appearance", "devices")) preferenceEditorRevision++
        if (parent == "metrics") removeSavedPage(workspaceStateKey("metrics"))
        val previous = pageHistory.indexOfLast { it == parent }
        if (previous >= 0) trimHistory(previous)
        else {
            pageHistory = generateSequence(workspaceParent(parent)) { workspaceParent(it) }.toList().asReversed()
            pageOrigins.clear()
        }
        page = parent
        typing = false
        captureMode = ""
        chatCaptureTarget = null
        metricSession = null
    }
    internal fun awakeCommand(text: String) {
        val state = GarageAidRuntime.state.value
        if (!state.running) {
            ContextCompat.startForegroundService(this, Intent(this, GarageAidService::class.java).putExtra(GarageAidService.TYPED_ONLY, true).putExtra(GarageAidService.TEXT, text))
        }
        else {
            if (state.mode == ListeningMode.ASLEEP) command("${prefs.helperName}, wake up")
            command(text)
        }
    }
    internal fun toggleConversationVoice() {
        val state = GarageAidRuntime.state.value
        when {
            state.running && !state.textOnly && state.mode == ListeningMode.AWAKE -> command("${prefs.helperName}, sleep")
            state.running && !state.textOnly -> command("${prefs.helperName}, wake up")
            else -> {
                queuedCommand = "${prefs.helperName}, wake up"
                if (state.textOnly) stopThen(PendingStopAction(prefs.accountKey, "voice")) else requestStart()
            }
        }
    }
    internal fun createDialog(title: String) {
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
        openSelectedConversationPage()
    }
    internal fun openSelectedConversationPage() {
        when {
            page == "chat" -> Unit
            page == "sessions" && pageHistory.lastOrNull() == "chat" -> goBack()
            else -> navigate("dialog")
        }
    }
    internal fun railAction(action: String) {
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

    internal fun openActivity(item: ActivityStatus) {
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

    internal fun openSavedVideo(id: String) {
        val document = "${LibraryDocumentsProvider.owner(prefs)}:$id"
        val uri = android.provider.DocumentsContract.buildDocumentUri(LibraryDocumentsProvider.AUTHORITY, document)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) { openFiles() }
    }
    internal fun searchSavedDialogs(query: String) {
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
    internal fun openSavedDialog(id: String) {
        if(GarageAidRuntime.state.value.running) startService(Intent(this,GarageAidService::class.java).setAction(GarageAidService.OPEN_DIALOG).putExtra("session",id))
        else LocalLibrary(this, prefs).use { library ->
            if (library.index.session(id) != null) {
                if (prefs.selectedDialog != id) {
                    GarageAidRuntime.state.update { it.copy(answer = "", transcript = "", pendingConfirmation = false, recovery = null) }
                }
                prefs.selectedDialog = id
                prefs.selectionRevision += 1
                refreshFiles()
            }
        }
    }
    internal fun sourceLabel(id: String): String = when {
        id.isEmpty() -> "Disabled"
        id == "screen" -> "Screen"
        else -> (cameras + headsets).firstOrNull { it.first == id }?.second
            ?: if (id.startsWith("usb:")) "USB-camera (${id.removePrefix("usb:")})" else if (id.startsWith("headset:")) "E12 headset (${id.removePrefix("headset:")})" else "Camera ${id.removePrefix("camera:")}"
    }
    internal fun requestCameras() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionPending = true; permissions.launch(arrayOf(Manifest.permission.CAMERA))
        } else listCameras()
    }
    internal fun saveCaptureSources(photo: String, video: String) {
        if (GarageAidRuntime.state.value.running) {
            startService(Intent(this, GarageAidService::class.java).setAction(GarageAidService.CAPTURE_SOURCES)
                .putExtra(GarageAidService.PHOTO_SOURCE, photo).putExtra(GarageAidService.VIDEO_SOURCE, video))
        } else {
            prefs.setCaptureSources(photo, video)
            selected = photo; selectedVideo = video
            GarageAidRuntime.state.update { it.copy(photoSource = photo, videoSource = video, status = "Photo and video sources saved") }
        }
    }

}
