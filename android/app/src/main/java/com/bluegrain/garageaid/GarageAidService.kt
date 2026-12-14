package com.bluegrain.garageaid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class GarageAidService : LifecycleService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: GarageAidPreferences
    private lateinit var library: LocalLibrary
    private lateinit var interaction: InteractionCoordinator
    private var source: VisualSource? = null
    private var speaker: EnglishSpeaker? = null
    private var voice: VoiceEngine? = null
    private var backend: BackendClient? = null
    @Volatile private var recording: VideoRecorder? = null
    private var turn: Job? = null
    private var startup: Job? = null
    private var cameraLookup: Job? = null
    private var historyLookup: Job? = null
    private var preparation: Job? = null
    private var requestId: String? = null
    private var queuedSend: Pair<String, List<String>>? = null
    private var syncedRevision: Long? = null
    private val syncMutex = Mutex()
    private var wakeLock: PowerManager.WakeLock? = null
    private var sessionMatches = emptyList<String>()
    private var mediaMatches = emptyList<String>()
    private var remoteConfirmation: String? = null
    private var screenData: Intent? = null
    private var starting = false
    private var stopping = false
    private var textOnly = false
    private var recordingCamera: String? = null
        set(value) { field = value; if (::prefs.isInitialized) prefs.pinRecordingCamera(value) }
    private var recordingLastTouch = 0L
    private val voiceAvailability = VoiceAvailability()
    private data class PreparedVoice(val id: String, val revision: Long, val expiresAt: Long)
    private var preparedVoice: PreparedVoice? = null
    private var voicePreparation: Job? = null
    override fun onCreate() {
        super.onCreate(); prefs = GarageAidPreferences(this); library = LocalLibrary(this, prefs); library.recover()
        interaction = InteractionCoordinator(prefs.selectedDialog?.takeIf { library.index.session(it) != null }, prefs.selectionRevision + 1)
        prefs.selectionRevision = interaction.revision
        backend = BackendClient(prefs); refresh()
    }
    @android.annotation.SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == STOP && !intent.getBooleanExtra(HANDOFF_STOP, false)) {
            prefs.pendingStopAction = null; prefs.wanted = false
        }
        if (intent?.action == OPEN_DIALOG) {
            val id = intent.getStringExtra("session")
            if (id != null && library.index.session(id) != null) {
                val finalizing = stopping || interaction.activity == InteractionActivity.FINALIZING
                // Selecting a dialog must not cancel a video save or its stop handoff.
                if (!finalizing) cancelWork()
                prefs.moveNewDraft(id)
                select(id, synchronize = !stopping)
                if (finalizing) { interaction.activity(InteractionActivity.FINALIZING); refresh() }
                else idle()
            }
            return START_NOT_STICKY
        }
        if (stopping) return START_NOT_STICKY
        when (intent?.action) {
            STOP -> { stopGracefully(); return START_NOT_STICKY }
            FILES_CHANGED -> {
                if (interaction.selected == null) intent.getStringExtra("session")?.let { id ->
                    library.index.session(id)?.takeIf { !it.closed && !it.configuration }?.let { prefs.moveNewDraft(id); voice?.invalidatePending(); interaction.select(id) }
                }
                refresh()
                return START_NOT_STICKY
            }
            COMMAND -> { if (GarageAidRuntime.state.value.running) acceptText(intent.getStringExtra(TEXT).orEmpty()); return START_NOT_STICKY }
            FINISH_VIDEO -> {
                if (recording != null && intent.getStringExtra("video") == recording?.activityId) {
                    command(RoutedCommand(LocalCommand.VIDEO_STOP), null)
                } else if (!starting && !GarageAidRuntime.state.value.running) stopSelfResult(startId)
                return START_NOT_STICKY
            }
            CAPTURE_SOURCES -> {
                if (!GarageAidRuntime.state.value.running || interaction.activity != InteractionActivity.IDLE || recording != null || turn?.isActive == true) {
                    GarageAidRuntime.status("Wait for the current action to finish, then save sources")
                } else {
                    runCatching {
                        val photo = intent.getStringExtra(PHOTO_SOURCE).orEmpty()
                        val video = intent.getStringExtra(VIDEO_SOURCE).orEmpty()
                        prefs.setCaptureSources(photo, video)
                        source?.close(); source = null; screenData = null
                        startForeground(1, notification(), captureServiceTypes())
                        GarageAidRuntime.state.update { it.copy(preview = null, needsCameraPermission = false, needsScreenConsent = false) }
                        refresh(); GarageAidRuntime.status("Photo and video sources saved")
                    }.onFailure { GarageAidRuntime.status(it.message ?: "Could not save sources") }
                }
                return START_NOT_STICKY
            }
            SCREEN_CONSENT -> {
                screenData = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(PROJECTION, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(PROJECTION)
                GarageAidRuntime.state.update { it.copy(needsScreenConsent = false) }
                return START_NOT_STICKY
            }
        }
        if (starting || GarageAidRuntime.state.value.running) return START_NOT_STICKY
        starting = true
        textOnly = intent?.getBooleanExtra(TYPED_ONLY, false) == true
        try {
            startForeground(1, notification(), captureServiceTypes())
            GarageAidRuntime.state.update { it.copy(running = true, textOnly = textOnly, needsResume = false, voiceMissing = false,
                voiceInput = if (textOnly) VoiceInputPhase.OFF else VoiceInputPhase.STARTING, voiceInputUnclear = false,
                mode = ListeningMode.ASLEEP, status = if (textOnly) "Typing · Microphone off" else "Loading the English model…") }
            if (textOnly) {
                wake(); idle("Typing · Microphone off")
                intent?.getStringExtra(TEXT)?.takeIf { it.isNotBlank() }?.let(::acceptText)
                return START_NOT_STICKY
            }
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "garageaid:listening").apply { acquire() }
            startup = scope.launch {
                try {
                    if (prefs.voiceProvider == VoiceProvider.LOCAL) {
                        val talker = EnglishSpeaker(this@GarageAidService).also { speaker = it }
                        try { talker.initialize(); talker.configure(prefs.ttsVoice, prefs.ttsRate) }
                        catch (e: Exception) { currentCoroutineContext().ensureActive(); GarageAidRuntime.state.update { it.copy(voiceMissing = true) }; throw e }
                    }
                    val engine = VoiceEngine(this@GarageAidService, scope,
                        onTrigger = {
                            GarageAidRuntime.status("Listening for the wake phrase…")
                            scope.launch { prepareLiveVoice(wakePhraseDetected = true) }
                        },
                        onSpeechStart = { scope.launch { prepareLiveVoice() } },
                        onClip = { clip -> scope.launch { acceptClip(clip) } },
                        onError = { message -> scope.launch { fail(message) } },
                        onAudioLevel = { level -> GarageAidRuntime.state.update { it.copy(audioLevel = level) } },
                        onHypothesis = { GarageAidRuntime.voiceDiagnostics?.invoke("wake: $it") },
                        helperName = prefs.helperName, dialogMode = true, onPcm = { samples, length, offset -> recording?.append(samples, length, offset, voice?.sampleTimeNanos ?: android.os.SystemClock.elapsedRealtimeNanos()); recordingCamera?.let { if (System.currentTimeMillis() - recordingLastTouch >= 1000) { recordingLastTouch = System.currentTimeMillis(); prefs.cameraUsed(it) } } })
                    voice = engine
                    scope.launch {
                        engine.inputPhase.collect { phase ->
                            if (voice === engine && !stopping) GarageAidRuntime.state.update {
                                it.copy(voiceInput = phase, voiceInputUnclear = it.voiceInputUnclear && phase != VoiceInputPhase.HEARING_AUDIO)
                            }
                        }
                    }
                    engine.start(); idle()
                } catch (e: Exception) { currentCoroutineContext().ensureActive(); fail(e.userMessage("Could not start GarageAid. Check permissions")) }
            }
        } catch (_: Exception) { fail("Allow microphone access and tap Continue") }
        return START_NOT_STICKY
    }
    internal fun stopGracefully(stop: () -> Unit = { stopSelf() }) {
        if (stopping) return
        stopping = true; prefs.wanted = false
        val pendingStartup = startup; startup = null; pendingStartup?.cancel()
        val previous = turn
        cancelWork()
        val current = recording; recording = null
        current?.reportSaving()
        recordingCamera?.let { prefs.cameraUsed(it) }; recordingCamera = null
        voice?.close(); voice = null
        interaction.activity(InteractionActivity.FINALIZING); refresh()
        GarageAidRuntime.state.update { it.copy(voiceInput = VoiceInputPhase.OFF, voiceInputUnclear = false) }
        GarageAidRuntime.status(if (current != null) "Stopping GarageAid. Saving video locally…" else "Stopping GarageAid…")
        turn = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var status = "GarageAid stopped"
            finishBeforeStopping(previous, {
                pendingStartup?.join()
                if (current != null) {
                    try { current.finish(); status = "GarageAid stopped. Video saved on your phone" }
                    catch (e: Exception) { status = e.userMessage("GarageAid stopped. Could not save the video") }
                }
            }) { GarageAidRuntime.status(status); stop() }
        }
    }
    private fun requestRecovery(task: RecoveryTask, target: String = "") {
        val request = RecoveryRequest(task, target, session = interaction.selected,
            message = interaction.selected?.let { id -> library.index.messages(id).lastOrNull { it.role == "user" }?.id })
        val rows = prefs.recoveries() + request
        prefs.saveRecoveries(rows)
        GarageAidRuntime.state.update { it.copy(recovery = request, recoveryHistory = rows) }
    }
    private fun refresh() {
        if (prefs.accountKey != library.accountKey) return
        prefs.selectedDialog = interaction.selected; prefs.selectionRevision = interaction.revision
        val camera = recordingCamera ?: prefs.source
        GarageAidRuntime.state.update { it.copy(recoveryHistory = prefs.recoveries(), helperName = prefs.helperName, mode = interaction.mode, activity = interaction.activity, selectedDialog = interaction.selected,
            agentStatus = it.agentStatus?.takeIf { status ->
                interaction.activity == InteractionActivity.THINKING && status.requestId == requestId &&
                    it.selectedDialog == interaction.selected && status.viewRevision == prefs.appViewRevision
            },
            pendingConfirmation = interaction.confirmation != null, sessions = library.index.sessions(), history = interaction.selected?.let { id -> library.index.messages(id) }.orEmpty(),
            media = library.index.media(), attachments = staged().map { item -> item.label }, photoSource = camera, videoSource = camera.takeIf(::supportsVideo).orEmpty()) }
        val previews = library.index.sessions().associate { it.id to library.index.messages(it.id).lastOrNull()?.text.orEmpty().take(160) }
        GarageAidRuntime.state.update { it.copy(dialogPreviews = previews) }
    }
    private fun staged() = library.index.media().filter { it.staged && it.stagedSession == interaction.selected }
    private fun idle(message: String? = null) {
        interaction.activity(if (recording == null) InteractionActivity.IDLE else InteractionActivity.RECORDING)
        // Keep the same decoder alive across playback, capture and answer boundaries.
        voice?.setAwake(interaction.mode == ListeningMode.AWAKE); voice?.resume()
        refresh()
        if (interaction.mode == ListeningMode.ASLEEP) GarageAidRuntime.state.update { it.copy(needsScreenConsent = false, needsCameraPermission = false) }
        GarageAidRuntime.status(message ?: if (recording != null) "Recording video with audio. Say: ${prefs.helperName}, stop recording" else if (textOnly) "Typing · Microphone off" else if (interaction.mode == ListeningMode.ASLEEP) "Asleep. Say: ${prefs.helperName}, wake up" else if (GarageAidRuntime.state.value.voiceFallback) "Listening with Vosk · Gemini unavailable. Local commands stay on your phone" else "Listening. Ask a question or say: ${prefs.helperName}, sleep")
    }
    private fun cancelWork() {
        cancelCameraLookup()
        historyLookup?.cancel(); historyLookup = null
        voice?.invalidatePending()
        GarageAidRuntime.state.update { it.copy(voiceInputUnclear = false) }
        preparation?.cancel(); preparation = null
        voicePreparation?.cancel(); voicePreparation = null; preparedVoice = null
        queuedSend = null; turn?.cancel(); turn = null
        val pending = requestId; requestId = null
        if (pending != null) scope.launch { runCatching { backend?.cancel(pending) } }
        interaction.cancel(); remoteConfirmation = null; refresh()
    }
    private fun ensureDialog(): String {
        interaction.selected?.let { return it }
        val item = library.newSession(); prefs.moveNewDraft(item.id)
        voice?.invalidatePending(); interaction.select(item.id); refresh(); return item.id
    }
    /** Read-only reconciliation. A missing request enables a separate explicit retry. */
    private fun checkSavedRequest(id: String) {
        val session = interaction.selected ?: return
        val message = library.index.messages(session).firstOrNull { it.id == id && it.role == "user" } ?: return
        val revision = interaction.revision
        interaction.activity(InteractionActivity.THINKING); refresh()
        turn = scope.launch {
            try {
                val saved = JSONObject(withTimeout(5000) { backend!!.json("/v1/turns/${message.id}") })
                if (!interaction.accepts(session, revision)) return@launch
                when (saved.optString("status")) {
                    "complete" -> {
                        val response = saved.getJSONObject("response")
                        check(response.getString("request_id") == message.id && response.getString("session_id") == session) { "The server returned an answer for a different request" }
                        message.status = "sent"; message.text = response.getString("transcript"); library.index.save(message)
                        library.index.save(LibraryDatabase.Message().apply { this.id = message.id + ":assistant"; this.session = session; role = "assistant"; text = response.getString("answer"); created = System.currentTimeMillis(); status = "sent" })
                        JSONArray(message.attachments).strings().forEach { mediaId -> library.index.clearStaged(mediaId, message.session) }
                        java.io.File(library.root, "drafts/${message.id}.json").delete()
                        idle("Original answer restored. No device action or question was repeated")
                    }
                    "missing" -> { message.status = "retryable"; library.index.save(message); idle("Request not accepted. Retry explicitly when ready") }
                    else -> idle("Completion is not confirmed. Your draft is saved; nothing was repeated")
                }
            } catch (_: Exception) { currentCoroutineContext().ensureActive(); idle("Could not confirm request status. Your draft is saved; nothing was repeated") }
        }
    }
    private fun acceptClip(clip: VoiceClip) {
        if (stopping) return
        if (voice?.accepts(clip) == false) return
        cancelCameraLookup()
        val local = clip.localTranscript?.getOrNull().orEmpty()
        GarageAidRuntime.voiceDiagnostics?.invoke("clip: $local; command=${clip.command}")
        if (interaction.mode == ListeningMode.AWAKE) GarageAidRuntime.state.update { it.copy(transcript = local) }
        val routed = clip.command ?: CommandRouter.route(local, interaction.mode == ListeningMode.AWAKE, prefs.helperName)
        if (interaction.mode == ListeningMode.ASLEEP) {
            val wakeCommand = clip.command?.takeIf { it.command == LocalCommand.WAKE }
            if (wakeCommand == null) { idle(); return }
            wake()
            val question = wakeCommand.remainder
            if (question.isBlank()) { idle(); return }
            submit(question, clip, waking = true); return
        }
        if (routed != null) { command(routed, clip); return }
        acceptAsk(local, clip)
    }
    private fun wake() {
        interaction.wake(); ensureDialog(); voice?.setAwake(true); refresh()
        val revision = interaction.revision
        // Prepare independently: neither a slow backend nor the socket handshake
        // may delay local commands. A turn joins the same synchronization mutex.
        scope.launch { runCatching { backend?.warm() } }
        preparation = scope.launch { runCatching { withTimeout(5000) { syncSelection(expectedRevision = revision) } } }
        prepareLiveVoice()
    }
    private fun voiceRevision(): Long = interaction.revision + if (interaction.selected == null) 1 else 0

    private fun readyVoice(revision: Long): PreparedVoice? =
        preparedVoice?.takeIf {
            it.revision == revision && it.expiresAt > SystemClock.elapsedRealtime()
        }

    private fun prepareLiveVoice(wakePhraseDetected: Boolean = false) {
        // Wake creates a dialog if needed, advancing its selection revision once.
        val revision = voiceRevision()
        val account = library.accountKey
        val client = backend ?: return
        if (stopping || !prefs.aiAccess || !prefs.setupComplete || prefs.accountKey != account ||
            prefs.voiceProvider != VoiceProvider.GEMINI_LIVE || !voiceAvailability.canProbe(SystemClock.elapsedRealtime()) ||
            (interaction.mode != ListeningMode.AWAKE && !wakePhraseDetected) ||
            interaction.selected?.let { library.index.session(it)?.configuration } == true ||
            interaction.activity !in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING) ||
            voicePreparation?.isActive == true || readyVoice(revision) != null
        ) return
        voicePreparation = scope.launch {
            try {
                withTimeout(5000) {
                    val ui = GarageAidRuntime.state.value.let { it.uiProtocolAvailable && it.uiProtocolAccount == account } ||
                        verifyUiProtocol(prefs, account, client)
                    if (voiceRevision() != revision || prefs.accountKey != account) return@withTimeout
                    // Send only capability flags. Audio, prompts and history wait for the accepted turn.
                    val started = SystemClock.elapsedRealtime()
                    val body = JSONObject().put("device_id", prefs.deviceId).put("revision", revision)
                        .put("app_ui", ui).put("agent_status", true)
                    val response = JSONObject(client.json("/v1/voice/prepare", body))
                    if (response.isNull("preparation_id") || voiceRevision() != revision ||
                        prefs.accountKey != account) return@withTimeout
                    val id = response.getString("preparation_id")
                    UUID.fromString(id)
                    val validFor = response.getLong("valid_for_ms").coerceIn(0L, 25_000L)
                    preparedVoice = PreparedVoice(id, revision, started + validFor)
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                // An older or unavailable server still supports a normal turn.
            }
        }
    }
    private fun acceptText(text: String, clip: VoiceClip? = null, composerDraft: String? = text.takeIf { clip == null }) {
        if (stopping) return
        cancelCameraLookup()
        if (text.startsWith("@") && interaction.mode == ListeningMode.AWAKE && recording == null) {
            cancelWork()
            val id = text.substringAfter(':').substringBefore(':')
            when (text.substringBefore(':')) {
                "@new" -> { select(library.newSession(text.substringAfter(':').take(160).ifBlank { "New dialog" }).id); idle() }
                "@select" -> { select(id); idle() }
                "@stage" -> { library.index.media(id)?.let { stage(listOf(id), !it.staged) }; idle() }
                "@rename" -> { library.index.media(id)?.let { item -> item.label = text.substringAfter(':').substringAfter(':').take(160); library.index.save(item); report("Label saved") }; idle() }
                "@delete" -> { library.index.media(id)?.let { interaction.preview("media", listOf(id), System.currentTimeMillis()); report("Delete ${it.label}, ${date(it.created)}? Say Confirm deletion within 30 seconds") }; idle() }
                "@retry" -> { interaction.selected?.let { library.index.messages(it).firstOrNull { m -> m.id == id } }?.let { draft -> idle(); submit(draft.text, explicitIds = JSONArray(draft.attachments).strings(), retry = draft) } }
                "@check" -> checkSavedRequest(id)
                "@send" -> {
                    val selected = interaction.selected?.let { library.index.session(it) }
                    val expectedDialog = text.substringAfter(':').substringAfter(':', "")
                    if (selected == null || selected.id != expectedDialog || selected.closed || selected.configuration || library.index.media(id) == null) idle("Choose a regular dialog and an available file before sending")
                    else { idle(); submit("Describe what is visible in the ${if (library.index.media(id)?.type == "video") "video frames" else "photo"}", explicitIds = listOf(id)) }
                }
                "@close-session", "@delete-session" -> {
                    val operation = text.substringBefore(':')
                    interaction.activity(InteractionActivity.THINKING); refresh()
                    turn = scope.launch {
                        try {
                            val item = checkNotNull(library.index.session(id)) { "Dialog not found" }
                            if (operation == "@delete-session") previewSessions(listOf(id), "Delete dialog ${item.title}")
                            else {
                                val previous = interaction.selected
                                if (previous != id) select(id)
                                val closingRevision = interaction.revision
                                try { directTool("sessions.close", JSONObject(), "Finish dialog ${item.title}") }
                                catch (e: Exception) { if (previous != id && interaction.revision == closingRevision) select(previous); throw e }
                                item.closed = true; library.index.save(item)
                                select(previous?.takeIf { it != id })
                                report("Dialog closed: ${item.title}")
                            }
                            idle()
                        } catch (e: Exception) { currentCoroutineContext().ensureActive(); idle(e.userMessage("Could not change the dialog. Check the connection")) }
                    }
                }
            }
            return
        }
        val cameraRequest = CameraInventory.requestedCamera(text, prefs.helperName)
        if (cameraRequest != null && interaction.mode == ListeningMode.AWAKE) {
            val lookup = scope.launch(start = CoroutineStart.LAZY) {
                val camera = CameraInventory.resolveRequest(cameraRequest) { CameraInventory.list(this@GarageAidService, prefs) }
                ensureActive()
                if (cameraLookup !== currentCoroutineContext()[Job]) return@launch
                cameraLookup = null
                if (camera == null && cameraRequest.lowercase() !in setOf("front camera", "rear camera", "front", "rear")) {
                    acceptAsk(text, clip, resolveCamera = false, composerDraft = composerDraft); return@launch
                }
                if (recording != null || turn?.isActive == true) { GarageAidRuntime.status("Finish the current action before switching cameras"); return@launch }
                if (camera == null) idle("That camera is unavailable or ambiguous. Open Devices to choose it")
                else { prefs.selectCamera(camera); source?.close(); source = null; refresh(); idle("Using $cameraRequest for photos and video") }
            }
            cameraLookup = lookup
            lookup.start()
            return
        }
        val command = CommandRouter.route(text, interaction.mode == ListeningMode.AWAKE, prefs.helperName)
        if (command != null) { command(command, null, composerDraft); return }
        if (interaction.mode == ListeningMode.AWAKE) acceptAsk(text, clip, composerDraft = composerDraft)
    }
    private fun acceptAsk(text: String, clip: VoiceClip? = null, resolveCamera: Boolean = true, composerDraft: String? = null) {
        if (composerDraft != null && interaction.activity == InteractionActivity.IDLE && openLocalRecovery(commandWords(text))) return
        if (!prefs.aiAccess) { idle("AI assistance is not enabled for this account. Use touch tools or local commands."); return }
        cancelCameraLookup()
        if (resolveCamera && CameraInventory.requestedCamera(text, prefs.helperName) != null) { acceptText(text, clip, composerDraft); return }
        if (interaction.activity in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING)) {
            submit(text, clip, composerDraft = composerDraft); return
        }
        val previous = turn
        cancelWork()
        interaction.activity(InteractionActivity.THINKING); refresh()
        // Wait for cancelled camera/model/TTS work to release its resources.
        // Chained replacements retain this join even when another ask arrives.
        val replacement = scope.launch(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) { previous?.join() }
            ensureActive()
            if (turn !== currentCoroutineContext()[Job]) return@launch
            idle()
            submit(text, clip, composerDraft = composerDraft)
        }
        turn = replacement
        replacement.start()
    }
    private fun cancelCameraLookup() { cameraLookup?.cancel(); cameraLookup = null }
    private fun command(command: RoutedCommand, clip: VoiceClip?, composerDraft: String? = null) {
        if (stopping) return
        when (command.command) {
            LocalCommand.TEXT, LocalCommand.DEVICES, LocalCommand.OBD, LocalCommand.DIALOGS, LocalCommand.MEDIA, LocalCommand.SETTINGS -> {
                val destination = when (command.command) {
                    LocalCommand.TEXT -> "typing"; LocalCommand.DEVICES -> "devices"; LocalCommand.OBD -> "obd-guide"; LocalCommand.DIALOGS -> "sessions"; LocalCommand.MEDIA -> "media"; else -> "configuration"
                }
                GarageAidRuntime.state.update { it.copy(navigationRequest = NavigationRequest(destination)) }
            }
            LocalCommand.WAKE -> {
                if (interaction.mode == ListeningMode.ASLEEP) wake()
                if (command.remainder.isNotEmpty()) acceptAsk(command.remainder, composerDraft = composerDraft)
                else if (turn?.isActive != true) idle()
            }
            LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP -> {
                cancelWork()
                if (command.command == LocalCommand.SLEEP) interaction.sleep()
                val current = recording; recording = null; recordingCamera?.let { prefs.cameraUsed(it) }; recordingCamera = null; voice?.filming(false)
                if (current != null) {
                    current.reportSaving()
                    interaction.activity(InteractionActivity.FINALIZING); refresh(); GarageAidRuntime.status("Cleaning and saving video…")
                    turn = scope.launch(start = CoroutineStart.UNDISPATCHED) { try { finishRecordingSafely({ current.finish(clip?.startSample) }) { idle("Video cleaned and saved on your phone") } }
                        catch (e: Exception) { currentCoroutineContext().ensureActive(); idle(e.userMessage("Could not clean the video. The file is unavailable")) } }
                } else { source?.close(); source = null; screenData = null; idle() }
                scope.launch { runCatching { syncSelection(if (interaction.mode == ListeningMode.ASLEEP) "sleep" else "cancel") } }
            }
            else -> {
                if (recording != null || interaction.activity == InteractionActivity.FINALIZING) return
                val previous = turn
                cancelWork(); interaction.activity(InteractionActivity.THINKING); refresh()
                val work = scope.launch(start = CoroutineStart.LAZY) {
                    withContext(NonCancellable) { previous?.join() }
                    ensureActive()
                    if (turn !== currentCoroutineContext()[Job]) return@launch
                    try {
                        when (command.command) {
                            LocalCommand.PHOTO -> { val item = photo(); idle("Photo saved: ${item.label}") }
                            LocalCommand.VIDEO_START -> startVideo()
                            LocalCommand.CONFIGURATION -> { startConfiguration(); idle("Setup. Suggest changes, then say Apply settings") }
                            else -> Unit
                        }
                    } catch (e: Exception) { currentCoroutineContext().ensureActive(); idle(e.userMessage("The action failed. Check permissions")) }
                }
                turn = work; work.start()
            }
        }
    }
    private suspend fun photo(camera: String = prefs.source, rememberUse: Boolean = true): LibraryDatabase.Media {
        GarageAidRuntime.status("Taking a photo…")
        val capture = openSource(camera)
        try {
            var frame: VisualFrame? = if (capture is CameraSource || capture is HeadsetSource || capture is UsbCameraSource) capture.capture() else null
            repeat(30) { if (frame == null) { frame = runCatching { capture.capture() }.getOrNull(); if (frame == null) delay(100) } }
            val item = withContext(Dispatchers.IO) { library.savePhoto(checkNotNull(frame) { "The source did not provide a photo" }, interaction.selected) }
            if (rememberUse) prefs.cameraUsed(camera)
            return item
        } finally { capture.close(); if (source === capture) source = null; GarageAidRuntime.state.update { it.copy(preview = null) } }
    }
    private suspend fun openSource(camera: String): VisualSource {
        source?.close(); source = null
        if (supportsVideo(camera)) requireCamera()
        if (camera != "screen") {
            val inventory = CameraInventory.list(this, prefs)
            val row = (0 until inventory.length()).map { inventory.getJSONObject(it) }.firstOrNull { it.optString("id") == camera }
            if (row?.optBoolean("available") != true) {
                requestRecovery(RecoveryTask.CAMERA, camera)
                error("The selected camera is unavailable. Connect it and tap Continue")
            }
        }
        val types = captureServiceTypes() or (if (camera == "screen") ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else if (supportsVideo(camera)) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)
        if (camera == "screen" && screenData == null) {
            GarageAidRuntime.state.update { it.copy(needsScreenConsent = true) }
            error("Allow screen capture using Screen access, then repeat the command")
        }
        startForeground(1, notification(), types)
        return (if (camera == "screen") {
            val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(android.app.Activity.RESULT_OK, screenData!!); screenData = null
            ScreenSource(this, checkNotNull(projection)) { scope.launch { source?.close(); source = null; GarageAidRuntime.status("Screen sharing ended") } }
        } else if (camera.startsWith("usb:")) UsbCameraSource.open(this, camera) { GarageAidRuntime.status("The USB camera is unavailable. Connect it and repeat the command") } else if (camera.startsWith("headset:")) HeadsetSource(this, camera) else CameraSource.open(this, this, camera, onFrame = { bitmap -> GarageAidRuntime.state.update { it.copy(preview = bitmap) } }, onLost = { GarageAidRuntime.status("Camera unavailable") })).also { source = it }
    }
    private fun requireCamera() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestRecovery(RecoveryTask.CAMERA, prefs.source); GarageAidRuntime.state.update { it.copy(needsCameraPermission = true) }; error("Allow camera access using Camera access, then repeat the command")
        }
    }
    private fun captureServiceTypes(): Int {
        var types = if (textOnly) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if ((supportsVideo(prefs.photoSource) || supportsVideo(prefs.videoSource)) &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (prefs.photoSource.startsWith("headset:") && HeadsetConnection.hasPermission(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        return types
    }
    private suspend fun startVideo() {
        if (voice == null) {
            requestRecovery(RecoveryTask.VOICE)
            error("Enable voice input before recording video with audio")
        }
        if (!TaskReadiness.storage(this, prefs).ready) {
            requestRecovery(RecoveryTask.STORAGE, prefs.videoSource)
            error("Check recording space before starting video")
        }
        check(supportsVideo(prefs.videoSource)) { "The selected source does not support video. Choose a shared camera in Devices" }
        requireCamera()
        source?.close(); source = null
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        val videoCamera = prefs.videoSource
        val recorder = VideoRecorder(this, this, library, videoCamera, interaction.selected, scope, prefs.recordingSeconds, prefs.recordingMiB) {
            command(RoutedCommand(LocalCommand.VIDEO_STOP), null)
        }
        recorder.start()
        recording = recorder
        recorder.reportRecording(assistant = true)
        recordingCamera = videoCamera; prefs.cameraUsed(videoCamera)
        interaction.activity(InteractionActivity.RECORDING); voice?.filming(true); refresh(); GarageAidRuntime.status("Recording video with audio. Say: ${prefs.helperName}, stop recording")
    }
    private suspend fun syncSelection(kind: String = "select", expectedRevision: Long? = null) = syncMutex.withLock {
        if (expectedRevision != null && (interaction.mode != ListeningMode.AWAKE || interaction.revision != expectedRevision)) return@withLock
        if (syncedRevision == interaction.revision && kind == "select") return@withLock
        val revision = interaction.revision; val selected = interaction.selected
        library.index.sessions().filter { !it.synced }.forEach { item ->
            backend!!.syncSession(item); item.synced = true; library.index.save(item)
            if (interaction.revision != revision) return@withLock
        }
        try { backend!!.event(kind, selected, revision) }
        catch (e: BackendException) {
            if (interaction.revision == revision && e.code == "session_not_found") recoverMissingSession()
            throw e
        }
        if (interaction.revision == revision) syncedRevision = revision
    }
    private fun recoverMissingSession() {
        if (interaction.selected == null) return
        // Keep the local history, drafts and media as an archive. Recreating a
        // deleted server ID would undo deletion and silently lose model history.
        interaction.selected?.let { library.index.session(it)?.let { item -> item.closed = true; library.index.save(item) } }
        voice?.invalidatePending(); interaction.select(null); syncedRevision = null; remoteConfirmation = null
        refresh()
        idle("The server dialog was deleted. Local history and drafts are saved. Your next question will start a new dialog")
    }
    private fun submit(local: String, clip: VoiceClip? = null, waking: Boolean = false, explicitIds: List<String>? = null, retry: LibraryDatabase.Message? = null, composerDraft: String? = null) {
        if (!prefs.aiAccess) { idle("AI assistance is not enabled for this account. Use touch tools or local commands."); return }
        if (GarageAidRuntime.state.value.importingAttachments) {
            GarageAidRuntime.status("Files are still being added. Wait before sending your question.")
            return
        }
        if (interaction.activity !in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING) || interaction.mode != ListeningMode.AWAKE) return
        val originalDraft = composerDraft
        GarageAidRuntime.state.update { it.copy(voiceInputUnclear = false) }
        interaction.activity(InteractionActivity.THINKING); refresh()
        turn = scope.launch {
            var draft: LibraryDatabase.Message? = null
            val liveVoice = useGeminiVoice()
            val liveSpeaker = if (liveVoice) LiveAudioSpeaker(this@GarageAidService, this) else null
            var liveMuted = recording != null
            var requestRevision = interaction.revision
            try {
                if (!liveVoice) ensureLocalSpeaker()
                val routed = if (clip == null) CommandRouter.route(local, true, prefs.helperName) else null
                if (routed != null) { command(routed, clip, originalDraft); return@launch }
                if (retry == null && explicitIds == null && localOperation(local, originalDraft)) { if (interaction.activity in setOf(InteractionActivity.THINKING, InteractionActivity.IDLE)) idle(); return@launch }
                val session = ensureDialog(); val revision = interaction.revision
                requestRevision = revision
                val transcript = if (clip == null) local else if (liveVoice) null else when (if (prefs.voiceProvider == VoiceProvider.GEMINI_LIVE) TranscriptionEngine.VOSK else prefs.transcriptionEngine) {
                    TranscriptionEngine.VOSK -> if (waking) local else clip.localTranscript?.getOrNull() ?: run {
                        GarageAidRuntime.state.update { it.copy(voiceInputUnclear = true) }
                        idle()
                        return@launch
                    }
                    TranscriptionEngine.ANDROID -> {
                        GarageAidRuntime.state.update { it.copy(transcribingForTurn = true) }
                        try {
                            val text = AndroidSpeechTranscriber.transcribe(this@GarageAidService, clip.wav)
                            if (waking) CommandRouter.stripWake(text, prefs.helperName) else text
                        } finally {
                            GarageAidRuntime.state.update { it.copy(transcribingForTurn = false) }
                        }
                    }
                    TranscriptionEngine.OPENAI -> null
                }
                val selected = explicitIds?.map { id -> checkNotNull(library.index.media(id)) { "Attachment unavailable" } } ?: staged()
                if (retry != null) {
                    val saved = JSONObject(backend!!.json("/v1/turns/${retry.id}"))
                    when (saved.getString("status")) {
                        "complete" -> {
                            val response = saved.getJSONObject("response")
                            retry.status = "sent"; retry.text = response.getString("transcript"); library.index.save(retry)
                            library.index.save(LibraryDatabase.Message().apply { id = retry.id + ":assistant"; this.session = retry.session; role = "assistant"; text = response.getString("answer"); created = System.currentTimeMillis(); status = "sent" })
                            JSONArray(retry.attachments).strings().forEach { id -> library.index.clearStaged(id, retry.session) }
                            java.io.File(library.root, "drafts/${retry.id}.json").delete()
                            idle("Answer recovered. Device actions were not repeated"); return@launch
                        }
                        "missing" -> Unit
                        else -> error("The previous request was interrupted or is still running. Your draft is saved; ask a new question")
                    }
                }
                val message = retry ?: LibraryDatabase.Message().apply { id = UUID.randomUUID().toString(); this.session = session; role = "user"; text = transcript ?: local; created = System.currentTimeMillis(); status = "sending"; attachments = JSONArray(selected.map { it.id }).toString() }
                message.status = "sending"; draft = message; library.index.save(message)
                originalDraft?.let { prefs.consumeDraft(session, it, library.accountKey) }
                refresh()
                GarageAidRuntime.status("Thinking")
                val payloadFile = java.io.File(library.root, "drafts/${message.id}.json")
                val savedPayload = if (retry != null && payloadFile.exists()) JSONObject(withContext(Dispatchers.IO) { payloadFile.readText() }) else null
                val attachments = savedPayload?.getJSONArray("attachments") ?: JSONArray()
                if (savedPayload == null) try {
                    val videos = selected.count { it.type == "video" }
                    val documentPages = withContext(Dispatchers.IO) { selected.sumOf { FileAttachments.pageCount(it) } }
                    val videoFrameLimit = videoAttachmentFrameLimit(selected.count { it.type == "photo" }, documentPages, videos)
                    for (item in selected) attachments.put(MediaAttachments.prepare(this@GarageAidService, item, prefs, backend!!,
                        if (item.type == "video") videoFrameLimit else 12))
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (e is AttachmentPreparationException) throw e
                    throw AttachmentPreparationException(e.userMessage("Could not prepare the selected files. Remove missing or unsupported files and try again."), e)
                }
                syncSelection()
                if (!interaction.accepts(session, revision)) return@launch
                requestId = message.id
                val payload = (savedPayload ?: JSONObject()).put("id", message.id).put("device_id", prefs.deviceId).put("session_id", session).put("revision", revision)
                    .put("text", savedPayload?.opt("text") ?: transcript?.let { CommandRouter.serverText(it, prefs.helperName) } ?: JSONObject.NULL).put("audio", savedPayload?.opt("audio") ?: if (transcript == null) android.util.Base64.encodeToString(clip!!.wav, android.util.Base64.NO_WRAP) else JSONObject.NULL)
                    .put("attachments", attachments).put("device_context", deviceContext(message.text))
                if (liveVoice) payload.put("voice_provider", VoiceProvider.GEMINI_LIVE.name).put("transcript_hint", local)
                else { payload.remove("voice_provider"); payload.remove("transcript_hint") }
                withContext(Dispatchers.IO) {
                    payloadFile.parentFile?.mkdirs()
                    payloadFile.outputStream().use { it.write(payload.toString().toByteArray()); it.fd.sync() }
                }
                if (liveVoice) {
                    readyVoice(revision)?.let { payload.put("live_preparation_id", it.id) }
                    voicePreparation?.cancel(); voicePreparation = null; preparedVoice = null
                }
                val response = requestTurn(payload, message, session, revision, beforeAction = { action ->
                    if (liveVoice && action.optString("name") == "capture.video_start") { liveMuted = true; liveSpeaker?.close(); voice?.playback(null) }
                }) { event ->
                    check(liveVoice && interaction.accepts(session, revision)) { "The dialog changed" }
                    when (event.getString("type")) {
                        "voice_text" -> {
                            val answer = event.getString("text")
                            check(answer.length <= 16_000) { "The AI service answer is too long" }
                            if (!liveMuted) voice?.playback(answer)
                            GarageAidRuntime.state.update { it.copy(answer = answer) }
                        }
                        "audio" -> {
                            check(event.getInt("sample_rate") == 24000) { "Unsupported AI service audio" }
                            if (!liveMuted) liveSpeaker!!.append(android.util.Base64.decode(event.getString("data"), android.util.Base64.DEFAULT))
                            if (!liveMuted && interaction.activity != InteractionActivity.SPEAKING) {
                                interaction.activity(InteractionActivity.SPEAKING); refresh(); GarageAidRuntime.status("Speaking · AI service")
                            }
                        }
                    }
                }
                if (!interaction.accepts(session, revision) || response.getLong("revision") != revision || response.getString("session_id") != session || response.getString("request_id") != message.id) return@launch
                requestId = null; payloadFile.delete()
                message.text = response.getString("transcript"); message.status = "sent"; library.index.save(message)
                library.index.save(LibraryDatabase.Message().apply { id = message.id + ":assistant"; this.session = session; role = "assistant"; text = response.getString("answer"); created = System.currentTimeMillis(); status = "sent" })
                selected.forEach { library.index.clearStaged(it.id, session) }
                val action = response.optJSONObject("action")
                val actionResult = action?.let {
                    // Reflect operations already committed by the server even when the app view changes.
                    val committed = it.optString("name") in setOf("sessions.close", "sessions.deleted", "configuration.applied")
                    if (committed || turnViewRevision(payload) == prefs.appViewRevision) {
                        executeAction(it, response.getString("transcript"))
                    } else staleViewAction()
                }
                if (action != null && actionResult != null) runCatching { backend!!.json("/v1/tool-results", JSONObject().put("id", action.getString("id")).put("turn_id", message.id).put("revision", revision).put("result", actionResult).put("expires_at", action.getLong("expires_at"))) }
                GarageAidRuntime.state.update { it.copy(transcript = message.text, answer = actionResult?.optString("message")?.takeIf { it.isNotEmpty() } ?: response.getString("answer")) }
                refresh()
                if (liveVoice) {
                    if (!liveMuted && interaction.accepts(session, revision)) liveSpeaker?.finish()
                } else if (speaker != null && interaction.mode == ListeningMode.AWAKE && recording == null && queuedSend == null) {
                    interaction.activity(InteractionActivity.SPEAKING); voice?.playback(GarageAidRuntime.state.value.answer); refresh()
                    try { speaker?.speak(GarageAidRuntime.state.value.answer) } finally { voice?.playback(null) }
                }
                val send = queuedSend; queuedSend = null
                idle()
                if (send != null) queueMessage(send.first, send.second)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                syncedRevision = null
                if (liveVoice && e !is AttachmentPreparationException) { requestRecovery(RecoveryTask.NETWORK); voiceAvailability.failed(android.os.SystemClock.elapsedRealtime()); GarageAidRuntime.state.update { it.copy(voiceFallback = true) }; ensureLocalSpeaker() }
                if (e is BackendException && e.code == "session_not_found" && interaction.revision == requestRevision) recoverMissingSession()
                idle(if (e is AttachmentPreparationException) e.message else if (liveVoice) "Gemini is unavailable. Vosk is active for your next question. Your draft is saved; no action was repeated" else e.userMessage("Could not answer. Your files and draft are saved"))
            } finally {
                liveSpeaker?.close()
                if (liveVoice) voice?.playback(null)
                draft?.let { if (it.status == "sending") { it.status = "draft"; library.index.save(it) } }
                refresh()
            }
        }
    }
    private suspend fun useGeminiVoice(): Boolean {
        if (prefs.voiceProvider != VoiceProvider.GEMINI_LIVE) { GarageAidRuntime.state.update { it.copy(voiceFallback = false) }; return false }
        val available = voiceAvailability.check(true, android.os.SystemClock.elapsedRealtime()) {
            readyVoice(voiceRevision()) != null ||
                JSONObject(backend!!.json("/v1/voice")).getJSONObject("gemini_live").getBoolean("available")
        }
        GarageAidRuntime.state.update { it.copy(voiceFallback = !available) }
        return available
    }
    private suspend fun ensureLocalSpeaker() {
        if (speaker != null) return
        val talker = EnglishSpeaker(this)
        try { talker.initialize(); talker.configure(prefs.ttsVoice, prefs.ttsRate); speaker = talker }
        catch (e: Exception) { talker.close(); currentCoroutineContext().ensureActive(); GarageAidRuntime.state.update { it.copy(voiceMissing = true) } }
    }
    private fun turnViewRevision(payload: JSONObject) = payload.getJSONObject("device_context").getLong("app_view_revision")
    private fun staleViewAction() =
        JSONObject().put("error", "The app view changed. Rediscover the current view before requesting another action.")

    /** Tool requests arrive immediately on the same connection as the model turn. */
    private suspend fun requestTurn(payload: JSONObject, message: LibraryDatabase.Message, session: String, revision: Long, beforeAction: (JSONObject) -> Unit = {}, voiceEvent: (JSONObject) -> Unit = {}): JSONObject {
        val handled = mutableSetOf<String>()
        val viewRevision = turnViewRevision(payload)
        return try {
            backend!!.turn(payload, onEvent = { event ->
                if (event.optString("type") != "agent_status") {
                    voiceEvent(event)
                } else if (requestId == message.id && interaction.accepts(session, revision) &&
                    interaction.activity == InteractionActivity.THINKING &&
                    viewRevision == prefs.appViewRevision && prefs.accountKey == library.accountKey
                ) {
                    AgentStatus.fromEvent(event, message.id, viewRevision)?.let { report ->
                        GarageAidRuntime.state.update { it.copy(agentStatus = report) }
                    }
                }
            }) { action ->
                check(interaction.accepts(session, revision)) { "The dialog changed" }
                check(handled.add(action.getString("id"))) { "Action already accepted" }
                if (viewRevision != prefs.appViewRevision) return@turn staleViewAction()
                beforeAction(action)
                captureForModel(action, message, session, revision, viewRevision).also {
                    currentCoroutineContext().ensureActive()
                    check(interaction.accepts(session, revision)) { "The dialog changed" }
                }
            }
        } finally {
            GarageAidRuntime.state.update {
                if (it.agentStatus?.requestId == message.id) it.copy(agentStatus = null) else it
            }
        }
    }
    private suspend fun captureForModel(action: JSONObject, message: LibraryDatabase.Message, session: String, revision: Long, viewRevision: Long): JSONObject {
        val name = action.getString("name")
        val arguments = action.getJSONObject("arguments")
        check(if(name == "app.ui") true else if(name in WorkbenchActions.tools) true else if (name == "knowledge.query") arguments.length() == 3 else if (name == "knowledge.report") arguments.length() == 6 else if (name == "obd.guide") arguments.length() == 4 else if (name in setOf("obd.read", "obd.monitor", "obd.present", "obd.query")) arguments.length() in 3..4 else if (name in setOf("cameras.list", "obd.status", "obd.setup", "obd.pair")) arguments.length() == 0
            else if (name == "cameras.select") arguments.length() == 1 && arguments.optString("id").isNotBlank()
            else if (name == "cameras.inspect") arguments.length() == 1 && arguments.optJSONArray("ids")?.length() in 1..4
            else if (name == "media.view_photo") arguments.length() == 1 && arguments.optString("id").isNotBlank()
            else name in setOf("capture.photo", "capture.video_start", "capture.video_stop") && arguments.length() == 0) { "Unknown device action" }
        check(action.getLong("revision") == revision && interaction.accepts(session, revision)
            && action.getLong("expires_at") >= System.currentTimeMillis() / 1000) { "Capture request expired" }
        val id = action.getString("id")
        library.index.action(id)?.let { return JSONObject(it.result) }
        // Reserve before a device effect. Recovery must never repeat capture or pairing.
        library.index.save(LibraryDatabase.Action().apply { this.id = id; result = JSONObject().put("error", "The device action was already accepted. Check its status before requesting another attempt").toString() })
        val result = try {
            when (name) {
                "app.ui" -> UiFilesystem.execute(prefs, arguments, action.optString("confirmed_user_text", message.text), viewRevision)
                in WorkbenchActions.tools -> WorkbenchActions.execute(this,prefs,name,arguments,action.optString("confirmed_user_text", message.text))
                "knowledge.query", "knowledge.report" -> CarKnowledgeActions.execute(this, prefs, name, arguments)
                "obd.read", "obd.monitor", "obd.present", "obd.query" ->
                    ObdTelemetryActions.execute(this,prefs,session,name,arguments,viewRevision = viewRevision)
                "obd.guide" -> ObdGuide.execute(prefs, id, arguments)
                "obd.status" -> (ObdGuide.snapshot(prefs) ?: ObdAssistant.status(this, prefs)).put("telemetry",ObdTelemetryActions.context(this,prefs,session))
                "obd.setup" -> {
                    check(WorkbenchIntent.requestsAdapterSetup(action.optString("confirmed_user_text", message.text))) {
                        "Ask the user before opening Adapter setup."
                    }
                    GarageAidRuntime.state.update { it.copy(navigationRequest = NavigationRequest("obd-guide", explicit = true, viewRevision = viewRevision)) }
                    var guide: JSONObject? = null
                    repeat(20) { if (guide == null) { delay(100); guide = ObdGuide.snapshot(prefs) } }
                    (guide ?: ObdAssistant.status(this, prefs)).put("message", if (guide == null)
                        "Open the app to show the dongle guide, then ask again. No scan, pairing, read or upload started."
                        else "The dongle guide is open at its actual current page. Explain it, then wait for the person’s next instruction. No scan, pairing, read or upload started.")
                }
                "obd.pair" -> {
                    check(recording == null) { "Stop and save the video before pairing an OBD adapter" }
                    ObdAssistant.pairSelected(this, prefs, action.getString("confirmed_user_text"))
                }
                "cameras.list" -> cameraContext()
                "cameras.select" -> {
                    check(recording == null) { "Stop and save the video before switching cameras" }
                    val rows = CameraInventory.list(this, prefs, screenData != null)
                    val camera = checkNotNull(CameraInventory.resolve(rows, arguments.getString("id"))) { "The selected camera is unavailable. Connect it and tap Continue" }
                    check(camera == arguments.getString("id")) { "Source unavailable" }
                    prefs.selectCamera(camera); source?.close(); source = null; refresh()
                    cameraContext().put("selected", camera)
                }
                "cameras.inspect" -> {
                    check(recording == null) { "Photos are unavailable during video recording" }
                    val ids = arguments.getJSONArray("ids").strings()
                    check(ids.distinct().size == ids.size)
                    val rows = CameraInventory.list(this, prefs, screenData != null)
                    val selectedCamera = prefs.source
                    val attachments = JSONArray(); val errors = JSONArray()
                    for (camera in ids) {
                        try {
                            check(CameraInventory.resolve(rows, camera) == camera) { "Source unavailable" }
                            val item = withTimeout(20_000) { photo(camera, camera == selectedCamera) }
                            attachments.put(MediaAttachments.prepare(this, item, prefs, backend!!))
                            message.attachments = JSONArray((JSONArray(message.attachments).strings() + item.id).distinct()).toString()
                            library.index.save(message)
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            errors.put(JSONObject().put("source_id", camera).put("error", e.userMessage("This camera view is unavailable. Check its connection and permissions")))
                        }
                    }
                    cameraContext().put("attachments", attachments).put("errors", errors)
                }
                "media.view_photo" -> {
                    val item = checkNotNull(library.questionPhotos(session).firstOrNull { it.id == arguments.getString("id") }) { "This photo is unavailable in the current dialog. Attach the photo you need" }
                    GarageAidRuntime.status("Looking at the saved photo…")
                    val attachment = MediaAttachments.prepare(this, item, prefs, backend!!)
                    message.attachments = JSONArray((JSONArray(message.attachments).strings() + item.id).distinct()).toString()
                    library.index.save(message); refresh()
                    JSONObject().put("attachment", attachment)
                }
                "capture.video_start" -> {
                    check(recording == null) { "Video is already recording" }
                    startVideo()
                    // The model still owns this turn; a new utterance may replace it.
                    interaction.activity(InteractionActivity.THINKING); refresh()
                    JSONObject().put("recording", true)
                }
                "capture.video_stop" -> {
                    val current = checkNotNull(recording) { "No active video recording" }
                    recording = null; recordingCamera?.let { prefs.cameraUsed(it) }; recordingCamera = null; voice?.filming(false); interaction.activity(InteractionActivity.FINALIZING); refresh()
                    GarageAidRuntime.status("Cleaning and saving video…")
                    val item = withContext(NonCancellable) { current.finish() }
                    JSONObject().put("recording", false).put("media", JSONObject().put("id", item.id).put("kind", "video")
                        .put("label", item.label).put("duration_ms", item.durationMs).put("status", item.status))
                }
                else -> {
                    check(recording == null) { "Photos are unavailable during video recording" }
                    val item = photo()
                    check(interaction.accepts(session, revision)) { "The dialog changed" }
                    val attachment = MediaAttachments.prepare(this, item, prefs, backend!!)
                    message.attachments = JSONArray((JSONArray(message.attachments).strings() + item.id).distinct()).toString()
                    library.index.save(message); refresh(); GarageAidRuntime.status("Photo captured. Preparing an answer…")
                    JSONObject().put("attachment", attachment)
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val message = if (name == "app.ui") {
                (e.message ?: "The UI request failed.") + " Rediscover the current page and its mounted controls before trying again."
            } else if (name.startsWith("obd.")) {
                if (e is ObdTransportException) e.message ?: "Open OBD setup and check the selected adapter and Bluetooth access"
                else e.userMessage("Open OBD setup and check the selected adapter and Bluetooth access")
            } else e.userMessage("Could not capture media. Check permissions and the source")
            JSONObject().put("error", message.take(500))
        }
        // Store a compact receipt. JPEG bytes are kept in the private library;
        // an interrupted action must never re-upload or recapture on recovery.
        library.index.updateAction(id, JSONObject().put("error", "This device action was already completed. Check its status or ask a new question").toString())
        return result
    }
    private fun queueMessage(question: String, ids: List<String>, composerDraft: String? = null) {
        val selected = interaction.selected; val revision = interaction.revision
        scope.launch {
            yield()
            if (interaction.mode == ListeningMode.AWAKE && interaction.selected == selected && interaction.revision == revision) submit(question, explicitIds = ids, composerDraft = composerDraft)
        }
    }
    private fun stage(ids: List<String>, value: Boolean) {
        library.stage(ids, ensureDialog(), value); refresh()
    }
    private fun ordinal(text: String): Int? = when {
        Regex("\\b(?:first|one)\\b").containsMatchIn(text) -> 0
        Regex("\\b(?:second|two)\\b").containsMatchIn(text) -> 1
        Regex("\\b(?:third|three)\\b").containsMatchIn(text) -> 2
        else -> Regex("\\d+").find(text)?.value?.toIntOrNull()?.minus(1)
    }
    private fun commandWords(text: String) =
        CommandRouter.normalized(text).removePrefix("${CommandRouter.normalized(prefs.helperName)} ")

    private fun openLocalRecovery(words: String): Boolean {
        val destination = when (words) {
            "check voice", "check microphone", "test microphone" -> "voice-check"
            "check recording space", "check storage", "check app storage", "app storage" -> "storage"
            "check connections", "check internet" -> "connections"
            "recover camera", "check camera" -> "camera-recovery"
            else -> return false
        }
        GarageAidRuntime.state.update { it.copy(navigationRequest = NavigationRequest(destination)) }
        return true
    }

    private suspend fun localOperation(text: String, composerDraft: String? = null): Boolean {
        val words = commandWords(text)
        val selected = interaction.selected
        when {
            openLocalRecovery(words) -> Unit
            words.startsWith("find a conversation") || words.startsWith("find a dialog") -> {
                val query = words.substringAfter("about ", "").trim()
                val remoteMatches = runCatching { synchronizeSessions(query) }.getOrDefault(emptyList())
                val items = library.index.sessions().filter { !it.configuration && (it.id in remoteMatches || query.isBlank() || it.title.contains(query, true) || library.index.messages(it.id).any { m -> m.text.contains(query, true) }) }
                GarageAidRuntime.state.update { it.copy(dialogSearchQuery = query, dialogSearchMatches = items.map { item -> item.id }) }
                sessionMatches = items.map { it.id }; report(items.mapIndexed { i, item -> "${i + 1}. ${item.title}, ${date(item.created)}${if (item.closed) ", closed" else ""}" }.joinToString("\n").ifEmpty { "No dialogs found" })
            }
            words.startsWith("switch to ") && (words.contains("dialog") || words.contains("conversation") ||
                Regex("^switch to (?:the )?(?:first|second|third|one|two|three|[0-9]+)$").matches(words)) -> {
                val id = ordinal(words)?.let { sessionMatches.getOrNull(it) }; check(id != null) { "Search for a dialog first, then say its number from the list" }; select(id)
            }
            words.startsWith("start a new dialog") || words.startsWith("new dialog") -> { val title = words.substringAfter("about ", "New dialog"); select(library.newSession(title).id) }
            words == "finish this dialog" || words == "close the current dialog" -> {
                selected?.let { directTool("sessions.close", JSONObject(), text) }
                selected?.let { id -> library.index.session(id)?.let { it.closed = true; library.index.save(it) } }; select(null)
            }
            words == "delete the current dialog" -> { check(selected != null); previewSessions(listOf(selected), text) }
            words == "delete closed dialogs older than a month" -> { val targets = library.index.sessions().filter { it.closed && it.created < System.currentTimeMillis() - 30L * 86400000 }.map { it.id }; check(targets.isNotEmpty()) { "No matching dialogs" }; previewSessions(targets, text) }
            words == "confirm deletion" -> confirm(text)
            words.startsWith("show recent photos") || words.startsWith("show recent videos") || words == "show media" -> {
                val type = if (words.contains("photo")) "photo" else if (words.contains("video")) "video" else null
                val items = library.index.media().filter { type == null || it.type == type }.take(20); mediaMatches = items.map { it.id }
                report(items.mapIndexed { i, item -> "${i + 1}. ${item.label}, ${date(item.created)}" }.joinToString("\n").ifEmpty { "No saved files" })
            }
            words.startsWith("label ") && (words.contains("photo") || words.contains("video")) -> {
                val item = resolveMedia(words); val label = text.substringAfter(':', "").trim().ifEmpty { Regex("(?:photo|video)\\s+(.+)$").find(text)?.groupValues?.get(1).orEmpty() }
                check(label.isNotBlank()) { "Say the label after a colon" }; item.label = label.take(160); library.index.save(item); report("Label saved: ${item.label}")
            }
            words.startsWith("attach ") -> { stage(listOf(resolveMedia(words).id), true); report("File attached to the next message") }
            words.startsWith("detach ") -> { stage(listOf(resolveMedia(words).id), false); report("Attachment removed") }
            words.startsWith("delete ") && (words.contains("photo") || words.contains("video")) -> {
                val item = resolveMedia(words); interaction.preview("media", listOf(item.id), System.currentTimeMillis()); report("Delete ${item.label}, ${date(item.created)}? Say Confirm deletion within 30 seconds")
            }
            words.startsWith("send ") && (words.contains("photo") || words.contains("video")) -> {
                val item = resolveMedia(words); val question = CommandRouter.forwardedQuestion(text, prefs.helperName)
                    ?: "What is in this ${if (item.type == "photo") "photo" else "video"}?"
                queueMessage(question, listOf(item.id), composerDraft)
            }
            words == "finish setup" || words == "end setup" -> finishConfiguration()
            else -> return false
        }
        refresh(); return true
    }
    private fun report(message: String) { GarageAidRuntime.state.update { it.copy(answer = message, status = message) } }
    private fun resolveMedia(words: String): LibraryDatabase.Media {
        val type = if (words.contains("video")) "video" else if (words.contains("photo")) "photo" else null
        val available = library.index.media().filter { type == null || it.type == type }
        val result = if (words.contains("last")) available.firstOrNull() else ordinal(words)?.let { number ->
            if (mediaMatches.isNotEmpty()) mediaMatches.getOrNull(number)?.let { library.index.media(it) } else available.getOrNull(number)
        }
        return checkNotNull(result) { "Specify a file: the last photo or its number from the list" }
    }
    private suspend fun previewSessions(ids: List<String>, text: String) {
        syncSelection(); val result = directTool("sessions.delete_preview", JSONObject().put("ids", JSONArray(ids)), text)
        remoteConfirmation = result.getString("confirmation_id"); interaction.preview("sessions", ids, System.currentTimeMillis())
        report(ids.joinToString("\n") { id -> library.index.session(id)?.let { "${it.title}, ${date(it.created)}" } ?: id } + "\nDelete these dialogs? Say Confirm deletion within 30 seconds. Media will be kept.")
    }
    private suspend fun confirm(text: String) {
        val confirmation = interaction.confirm(System.currentTimeMillis()) ?: error("No valid confirmation is pending. Request deletion again")
        if (confirmation.kind == "media") confirmation.targets.forEach { library.deleteMedia(it) }
        else {
            val id = checkNotNull(remoteConfirmation) { "The server confirmation expired" }
            directTool("sessions.delete_confirm", JSONObject().put("confirmation_id", id), text)
            confirmation.targets.forEach { library.deleteSession(it) }
            if (interaction.selected in confirmation.targets) select(null)
        }
        remoteConfirmation = null; report("Deleted")
    }
    private suspend fun directTool(name: String, args: JSONObject, text: String): JSONObject {
        syncSelection()
        return JSONObject(backend!!.json("/v1/tools", JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", prefs.deviceId).put("session_id", interaction.selected ?: JSONObject.NULL).put("revision", interaction.revision).put("name", name).put("arguments", args).put("text", CommandRouter.serverText(text, prefs.helperName)).put("expires_at", System.currentTimeMillis() / 1000 + 30)))
    }
    private suspend fun synchronizeSessions(query: String = ""): List<String> {
        val rows = JSONArray(backend!!.json("/v1/sessions?q=" + java.net.URLEncoder.encode(query, "UTF-8")))
        repeat(rows.length()) { i -> val row = rows.getJSONObject(i); val id = row.getString("id")
            val item = library.index.session(id) ?: LibraryDatabase.Session().apply { this.id = id }
            item.title = row.getString("title"); item.created = row.getLong("created") * 1000; item.closed = !row.isNull("closed"); item.configuration = row.getBoolean("configuration"); item.synced = true; library.index.save(item)
        }
        return (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }
    }
    private fun select(id: String?, synchronize: Boolean = true) {
        val item = id?.let { checkNotNull(library.index.session(it)) { "Dialog not found" } }
        preparation?.cancel(); preparation = null
        voicePreparation?.cancel(); voicePreparation = null; preparedVoice = null
        historyLookup?.cancel(); historyLookup = null
        voice?.invalidatePending()
        item?.let { it.closed = false; library.index.save(it) }
        interaction.select(id); remoteConfirmation = null; sessionMatches = emptyList(); mediaMatches = emptyList(); refresh()
        GarageAidRuntime.state.update { it.copy(answer = "", transcript = "", recovery = null) }
        val revision = interaction.revision
        if (synchronize) historyLookup = scope.launch { runCatching {
            syncSelection()
            if (id != null) {
                mergeDialogHistory(
                    fetch = { JSONArray(backend!!.json("/v1/sessions/$id/messages")) },
                    current = { interaction.accepts(id, revision) && library.index.session(id) != null },
                    merge = { library.mergeMessage(id, it) })
                refresh()
            }
        } }
    }
    private fun startConfiguration() {
        if (interaction.selected?.let { library.index.session(it)?.configuration } == true) return
        prefs.previousDialog = interaction.selected; select(library.newSession("GarageAid setup", true).id)
    }
    private fun finishConfiguration() { select(prefs.previousDialog?.takeIf { library.index.session(it) != null }); prefs.previousDialog = null; report("Setup finished") }
    private suspend fun deviceContext(text: String): JSONObject {
        val mediaRequest = Regex("photo|video|media|snapshot").containsMatchIn(text.lowercase())
        val ids = if (mediaRequest) library.index.media().take(100).map { it.id } else mediaMatches.take(100)
        val photos = library.questionPhotos(interaction.selected)
        val photoIds = photos.map { it.id }.toSet()
        val cameras = cameraContext()
        val camera = cameras.getString("selected")
        val guide = ObdGuide.snapshot(prefs)
        val account = library.accountKey
        val uiAssistance = captureEnabled() && prefs.setupComplete && prefs.accountKey == account &&
            (GarageAidRuntime.state.value.let { it.uiProtocolAvailable && it.uiProtocolAccount == account } ||
                verifyUiProtocol(prefs, account, checkNotNull(backend)))
        return JSONObject().put("helper_name", prefs.helperName).put("cameras", cameras).put("obd", guide ?: ObdAssistant.status(this, prefs))
        .put("app_view_revision", prefs.appViewRevision)
        .put("app_ui", WorkbenchActions.context(this,prefs).put("filesystem",UiFilesystem.summary(prefs)))
        .put("capabilities", JSONObject().put("agent_status", prefs.setupComplete)
            .put("ui_filesystem", uiAssistance).put("workbench",captureEnabled()).put("workshop", captureEnabled() && AppViewPolicy.toolAllowed(prefs.appView, "workshop.query")).put("obd_guide", guide != null && interaction.mode == ListeningMode.AWAKE && recording == null).put("obd_telemetry", captureEnabled()).put("obd_evidence", captureEnabled()).put("obd_metric_panels", captureEnabled()).put("car_knowledge", captureEnabled()).put("obd", interaction.mode == ListeningMode.AWAKE && recording == null).put("cameras", captureEnabled() && recording == null).put("capture_photo", captureEnabled() && recording == null)
            .put("view_photo", captureEnabled() && photos.isNotEmpty())
            .put("video_start", captureEnabled() && recording == null && supportsVideo(camera))
            .put("video_stop", captureEnabled() && recording != null))
        .put("recording", recording != null)
        .put("selected_dialog", interaction.selected?.let { library.index.session(it) }?.let { library.sessionJson(it) } ?: JSONObject.NULL)
        .put("sessions", JSONArray(sessionMatches.take(100).mapNotNull { library.index.session(it) }.map { library.sessionJson(it) }))
        .put("recent_photo", photos.firstOrNull()?.let { library.mediaJson(it) } ?: JSONObject.NULL)
        .put("media", JSONArray((photos.take(20).map { it.id } + staged().map { it.id } + ids).distinct().take(100).mapNotNull { library.index.media(it) }
            .map { library.mediaJson(it).put("can_view", it.id in photoIds) }))
        .put("obd_telemetry", ObdTelemetryActions.context(this,prefs,interaction.selected))
        .put("settings", appSettings(camera))
    }
    private suspend fun cameraContext(): JSONObject {
        val selected = recordingCamera ?: prefs.source
        return CameraInventory.context(this, prefs, screenData != null, selectedCamera = selected)
        .put("retention", "Two minutes after last successful use; explicit camera choices take priority until used")
    }
    private fun captureEnabled() = interaction.mode == ListeningMode.AWAKE && interaction.selected?.let { library.index.session(it)?.configuration } != true
    private fun appSettings(camera: String = recordingCamera ?: prefs.source) = JSONObject().put("transcription_provider", prefs.transcriptionEngine.name).put("tts_rate", prefs.ttsRate).put("tts_voice", prefs.ttsVoice).put("source", camera).put("photo_source", camera).put("video_source", camera.takeIf(::supportsVideo).orEmpty()).put("recording_seconds", prefs.recordingSeconds).put("recording_mib", prefs.recordingMiB)
    private suspend fun executeAction(action: JSONObject, userText: String): JSONObject {
        check(action.getLong("expires_at") >= System.currentTimeMillis() / 1000 && action.getLong("revision") == interaction.revision) { "The device action expired" }
        val id = action.getString("id"); library.index.action(id)?.let { return JSONObject(it.result) }
        // Reserve before executing. A crash cannot replay a destructive/Send action.
        library.index.save(LibraryDatabase.Action().apply { this.id = id; result = JSONObject().put("message", "The action was already accepted; request it again after a failure").toString() })
        val args = action.getJSONObject("arguments")
        val message = when (val name = action.getString("name")) {
            "sessions.switch" -> { val target = args.getString("id"); synchronizeSessions(); select(target); "Dialog switched" }
            "sessions.close" -> { interaction.selected?.let { library.index.session(it)?.let { item -> item.closed = true; library.index.save(item) } }; select(null); "Dialog closed" }
            "sessions.delete_preview" -> {
                val ids = args.getJSONArray("ids").strings(); remoteConfirmation = args.getString("confirmation_id")
                interaction.preview("sessions", ids, System.currentTimeMillis())
                val targets = args.getJSONArray("targets")
                val listing = (0 until targets.length()).joinToString("\n") { index ->
                    val row = targets.getJSONObject(index)
                    "${row.getString("title")}, ${date(row.getLong("created") * 1000)}"
                }
                listing + "\nDelete these dialogs? Say Confirm deletion within 30 seconds. Media will be kept."
            }

            "configuration.proposed" -> "Proposed settings: ${args.getJSONObject("settings")}. Say Apply settings within 30 seconds"
            "sessions.deleted" -> { val ids = args.getJSONArray("ids").strings(); ids.forEach { library.deleteSession(it) }; if (interaction.selected in ids) select(null); "Dialogs deleted; media preserved" }
            "configuration.start" -> { startConfiguration(); "Setup opened" }
            "configuration.finish" -> { finishConfiguration(); "Setup finished" }
            "configuration.applied" -> applySettings(args.getJSONObject("settings"))
            "media.search" -> {
                val query = args.optString("query"); val items = library.index.media().filter { it.label.contains(query, true) }; mediaMatches = items.map { it.id }
                items.mapIndexed { i, item -> "${i + 1}. ${item.label}, ${date(item.created)}" }.joinToString("\n").ifEmpty { "No files found" }
            }
            "media.rename" -> { val item = checkNotNull(library.index.media(args.getString("id"))); item.label = args.getString("label").take(160); library.index.save(item); "Label saved" }
            "media.stage", "media.unstage" -> { stage(args.getJSONArray("ids").strings(), name == "media.stage"); "Attachments changed" }
            "media.delete_preview" -> {
                val targets = args.getJSONArray("ids").strings(); val items = targets.map { checkNotNull(library.index.media(it)) }
                interaction.preview("media", targets, System.currentTimeMillis()); items.joinToString { "${it.label}, ${date(it.created)}" } + ". Delete? Say Confirm deletion within 30 seconds"
            }
            "messages.send" -> {
                val words = CommandRouter.normalized(userText).removePrefix("${CommandRouter.normalized(prefs.helperName)} ")
                check(listOf("send ", "forward ", "send ", "send ").any { words.startsWith(it) }) { "Sending requires an explicit command" }
                val ids = args.getJSONArray("ids").strings()
                ids.forEach { checkNotNull(library.index.media(it)) { "File unavailable" } }
                check(ids.isNotEmpty() && ids.size <= 4)
                queuedSend = args.getString("question") to ids
                "Sending selected attachments with your question"
            }
            "sleep" -> {
                interaction.sleep()
                val current = recording; recording = null
                recordingCamera?.let { prefs.cameraUsed(it) }; recordingCamera = null; voice?.filming(false)
                source?.close(); source = null
                if (current != null) {
                    interaction.activity(InteractionActivity.FINALIZING); refresh()
                    try { withContext(NonCancellable) { current.finish() } } finally { idle() }
                }
                "Asleep"
            }
            else -> error("Unknown device action")
        }
        return JSONObject().put("message", message).also { library.index.updateAction(id, it.toString()) }
    }
    private suspend fun applySettings(settings: JSONObject): String {
        val applied = mutableListOf<String>(); val failed = mutableListOf<String>()
        settings.keys().forEach { key ->
            runCatching {
                when (key) {
                    "transcription_provider" -> { val value = TranscriptionEngine.valueOf(settings.getString(key)); if (value == TranscriptionEngine.ANDROID) check(AndroidSpeechTranscriber.availability(this).ready) { "Android English is unavailable" }; prefs.transcriptionEngine = value }
                    "tts_rate" -> { val value = settings.getDouble(key).toFloat(); require(value in 0.5f..2f); prefs.ttsRate = value }
                    "tts_voice" -> { speaker?.configure(settings.getString(key), prefs.ttsRate); prefs.ttsVoice = settings.getString(key) }
                    "source" -> { val value = settings.getString(key); check(value == "screen" || (CameraSource.cameras(this) + UsbCameraSource.cameras(this) + HeadsetConnection.devices(this)).any { it.first == value }) { "Source unavailable" }; prefs.source = value }
                    "recording_seconds" -> { val value = settings.getInt(key); require(value in 5..120); prefs.recordingSeconds = value }
                    "recording_mib" -> { val value = settings.getInt(key); require(value in 5..200); prefs.recordingMiB = value }
                    "model", "answer_style", "context_budget" -> Unit
                    else -> error("Unsupported setting")
                }
            }.onSuccess { applied.add(key) }.onFailure { failed.add(key) }
        }
        speaker?.configure(prefs.ttsVoice, prefs.ttsRate)
        return "Applied: ${applied.joinToString()}." + if (failed.isNotEmpty()) " Not applied on your phone: ${failed.joinToString()}. Server changes were applied separately." else ""
    }
    private fun date(time: Long) = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.forLanguageTag("en")).format(java.util.Date(time))
    private fun fail(message: String) {
        requestRecovery(RecoveryTask.VOICE)
        GarageAidRuntime.state.update {
            it.copy(needsResume = true, status = message, voiceInput = if (textOnly) VoiceInputPhase.OFF else VoiceInputPhase.UNAVAILABLE)
        }
        stopSelf()
    }
    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("garageaid", "GarageAid listening", NotificationManager.IMPORTANCE_LOW))
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, GarageAidService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, "garageaid").setSmallIcon(R.drawable.ic_garageaid).setContentTitle(getString(R.string.app_name)).setContentText(if (textOnly) "Typed conversation · Microphone off" else "Say: ${prefs.helperName}, wake up").setContentIntent(activity).addAction(0, "Stop", stop).setOngoing(true).build()
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        fail("Typed session paused by Android. Your draft is kept; open GarageAid to continue")
    }
    override fun onDestroy() {
        val current = recording; recording = null
        recordingCamera?.let { prefs.cameraUsed(it) }; recordingCamera = null
        val pendingTurn = turn; val pendingId = requestId
        interaction.sleep(); if (prefs.accountKey == library.accountKey) prefs.selectionRevision = interaction.revision
        val selected = interaction.selected; val revision = interaction.revision
        // The service scope is going away; bounded cancellation uses an independent client.
        val shutdownConnection = prefs.connection
        CoroutineScope(Dispatchers.IO).launch {
            val cancellationClient = BackendClient(prefs, shutdownConnection)
            try { withTimeout(5000) { if (pendingId != null) cancellationClient.cancel(pendingId); cancellationClient.event("sleep", selected, revision) } }
            catch (_: Exception) { /* An unavailable backend still has a bounded turn deadline. */ }
            finally { cancellationClient.close() }
        }
        pendingTurn?.cancel(); voice?.close(); source?.close(); speaker?.close(); backend?.close(); scope.cancel()
        CoroutineScope(Dispatchers.Main).launch {
            try { pendingTurn?.join(); if (current != null) current.abort() } finally { library.close() }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        GarageAidRuntime.state.update { it.copy(running = false, textOnly = false, mode = ListeningMode.ASLEEP,
            activity = InteractionActivity.IDLE, agentStatus = null, needsResume = true, preview = null, audioLevel = 0f,
            voiceInput = if (it.voiceInput == VoiceInputPhase.UNAVAILABLE) it.voiceInput else VoiceInputPhase.OFF,
            voiceInputUnclear = false) }
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }

    companion object {
        const val FILES_CHANGED = "com.bluegrain.garageaid.FILES_CHANGED"
        const val OPEN_DIALOG = "com.bluegrain.garageaid.OPEN_DIALOG"
        const val STOP = "com.bluegrain.garageaid.STOP"
        internal const val FINISH_VIDEO = "com.bluegrain.garageaid.FINISH_VIDEO"
        internal const val HANDOFF_STOP = "com.bluegrain.garageaid.HANDOFF_STOP"
        const val COMMAND = "com.bluegrain.garageaid.COMMAND"
        const val SCREEN_CONSENT = "com.bluegrain.garageaid.SCREEN_CONSENT"
        const val CAPTURE_SOURCES = "com.bluegrain.garageaid.CAPTURE_SOURCES"
        const val PHOTO_SOURCE = "photo_source"
        const val VIDEO_SOURCE = "video_source"
        const val TEXT = "text"
        const val PROJECTION = "projection"
        const val TYPED_ONLY = "typed_only"
    }
}
internal fun JSONArray.strings() = (0 until length()).map { getString(it) }
