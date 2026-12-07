package dev.bob.assistant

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

class BobService : LifecycleService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: BobPreferences
    private lateinit var library: LocalLibrary
    private lateinit var interaction: InteractionCoordinator
    private var source: VisualSource? = null
    private var speaker: RussianSpeaker? = null
    private var voice: VoiceEngine? = null
    private var backend: BackendClient? = null
    @Volatile private var recording: VideoRecorder? = null
    private var turn: Job? = null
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
    override fun onCreate() {
        super.onCreate(); prefs = BobPreferences(this); library = LocalLibrary(this, prefs); library.recover()
        interaction = InteractionCoordinator(prefs.selectedDialog?.takeIf { library.index.session(it) != null }, prefs.selectionRevision + 1)
        prefs.selectionRevision = interaction.revision
        backend = BackendClient(prefs); refresh()
    }
    @android.annotation.SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            STOP -> { prefs.wanted = false; BobRuntime.status("Боб остановлен"); stopSelf(); return START_NOT_STICKY }
            COMMAND -> { if (BobRuntime.state.value.running) acceptText(intent.getStringExtra(TEXT).orEmpty()); return START_NOT_STICKY }
            CAPTURE_SOURCES -> {
                if (!BobRuntime.state.value.running || interaction.activity != InteractionActivity.IDLE || recording != null || turn?.isActive == true) {
                    BobRuntime.status("Дождитесь завершения текущего действия, затем сохраните источники")
                } else {
                    runCatching {
                        val photo = intent.getStringExtra(PHOTO_SOURCE).orEmpty()
                        val video = intent.getStringExtra(VIDEO_SOURCE).orEmpty()
                        prefs.setCaptureSources(photo, video)
                        source?.close(); source = null; screenData = null
                        startForeground(1, notification(), captureServiceTypes())
                        BobRuntime.state.update { it.copy(preview = null, needsCameraPermission = false, needsScreenConsent = false) }
                        refresh(); BobRuntime.status("Источники фото и видео сохранены")
                    }.onFailure { BobRuntime.status(it.message ?: "Не удалось сохранить источники") }
                }
                return START_NOT_STICKY
            }
            SCREEN_CONSENT -> {
                screenData = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(PROJECTION, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(PROJECTION)
                BobRuntime.state.update { it.copy(needsScreenConsent = false) }
                return START_NOT_STICKY
            }
        }
        if (starting || BobRuntime.state.value.running) return START_NOT_STICKY
        starting = true
        try {
            startForeground(1, notification(), captureServiceTypes())
            BobRuntime.state.update { it.copy(running = true, needsResume = false, voiceMissing = false, mode = ListeningMode.ASLEEP, status = "Загрузка русской модели…") }
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bob:listening").apply { acquire() }
            scope.launch {
                try {
                    if (prefs.voiceProvider == VoiceProvider.LOCAL) {
                        val talker = RussianSpeaker(this@BobService).also { speaker = it }
                        try { talker.initialize(); talker.configure(prefs.ttsVoice, prefs.ttsRate) }
                        catch (e: Exception) { currentCoroutineContext().ensureActive(); BobRuntime.state.update { it.copy(voiceMissing = true) }; throw e }
                    }
                    val engine = VoiceEngine(this@BobService, scope,
                        onTrigger = { BobRuntime.status("Слушаю пробуждение…") },
                        onClip = { clip -> scope.launch { acceptClip(clip) } },
                        onError = { message -> scope.launch { fail(message) } },
                        onAudioLevel = { level -> BobRuntime.state.update { it.copy(audioLevel = level) } },
                        onHypothesis = { BobRuntime.voiceDiagnostics?.invoke("wake: $it") },
                        dialogMode = true, onPcm = { samples, length, offset -> recording?.append(samples, length, offset, voice?.sampleTimeNanos ?: android.os.SystemClock.elapsedRealtimeNanos()) })
                    voice = engine; engine.start(); idle()
                } catch (e: Exception) { currentCoroutineContext().ensureActive(); fail(e.russianMessage("Не удалось запустить Боба. Проверьте разрешения")) }
            }
        } catch (_: Exception) { fail("Разрешите микрофон и нажмите «Продолжить»") }
        return START_NOT_STICKY
    }
    private fun refresh() {
        prefs.selectedDialog = interaction.selected; prefs.selectionRevision = interaction.revision
        BobRuntime.state.update { it.copy(mode = interaction.mode, activity = interaction.activity, selectedDialog = interaction.selected,
            pendingConfirmation = interaction.confirmation != null, sessions = library.index.sessions(), history = interaction.selected?.let { id -> library.index.messages(id) }.orEmpty(),
            media = library.index.media(), attachments = staged().map { item -> item.label }, photoSource = prefs.photoSource, videoSource = prefs.videoSource) }
        val previews = library.index.sessions().associate { it.id to library.index.messages(it.id).lastOrNull()?.text.orEmpty().take(160) }
        BobRuntime.state.update { it.copy(dialogPreviews = previews) }
    }
    private fun staged() = library.index.media().filter { it.staged && it.stagedSession == interaction.selected }
    private fun idle(message: String? = null) {
        interaction.activity(if (recording == null) InteractionActivity.IDLE else InteractionActivity.RECORDING)
        // Keep the same decoder alive across playback, capture and answer boundaries.
        voice?.setAwake(interaction.mode == ListeningMode.AWAKE); voice?.resume()
        refresh()
        if (interaction.mode == ListeningMode.ASLEEP) BobRuntime.state.update { it.copy(needsScreenConsent = false, needsCameraPermission = false) }
        BobRuntime.status(message ?: if (recording != null) "Запись видео со звуком. Скажите: «Боб, останови запись»" else if (interaction.mode == ListeningMode.ASLEEP) "Спит. Скажите: «Боб, проснись»" else "Слушает. Задайте вопрос или скажите: «Боб, спи»")
    }
    private fun cancelWork() {
        preparation?.cancel(); preparation = null
        queuedSend = null; turn?.cancel(); turn = null
        val pending = requestId; requestId = null
        if (pending != null) scope.launch { runCatching { backend?.cancel(pending) } }
        interaction.cancel(); remoteConfirmation = null; refresh()
    }
    private fun ensureDialog(): String {
        interaction.selected?.let { return it }
        val item = library.newSession(); interaction.select(item.id); refresh(); return item.id
    }
    private fun acceptClip(clip: VoiceClip) {
        val local = clip.localTranscript?.getOrNull().orEmpty()
        BobRuntime.voiceDiagnostics?.invoke("clip: $local; command=${clip.command}")
        if (interaction.mode == ListeningMode.AWAKE) BobRuntime.state.update { it.copy(transcript = local) }
        val routed = clip.command ?: CommandRouter.route(local, interaction.mode == ListeningMode.AWAKE)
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
    }
    private fun acceptText(text: String) {
        if (text.startsWith("@") && interaction.mode == ListeningMode.AWAKE && recording == null) {
            cancelWork()
            val id = text.substringAfter(':').substringBefore(':')
            when (text.substringBefore(':')) {
                "@new" -> { select(library.newSession(text.substringAfter(':').take(160).ifBlank { "Новый диалог" }).id); idle() }
                "@select" -> { select(id); idle() }
                "@stage" -> { library.index.media(id)?.let { stage(listOf(id), !it.staged) }; idle() }
                "@rename" -> { library.index.media(id)?.let { item -> item.label = text.substringAfter(':').substringAfter(':').take(160); library.index.save(item); report("Название сохранено") }; idle() }
                "@delete" -> { library.index.media(id)?.let { interaction.preview("media", listOf(id), System.currentTimeMillis()); report("Удалить ${it.label}, ${date(it.created)}? Скажите «Подтверждаю удаление» в течение 30 секунд") }; idle() }
                "@retry" -> { interaction.selected?.let { library.index.messages(it).firstOrNull { m -> m.id == id } }?.let { draft -> idle(); submit(draft.text, explicitIds = JSONArray(draft.attachments).strings(), retry = draft) } }
                "@send" -> {
                    val selected = interaction.selected?.let { library.index.session(it) }
                    val expectedDialog = text.substringAfter(':').substringAfter(':', "")
                    if (selected == null || selected.id != expectedDialog || selected.closed || selected.configuration || library.index.media(id) == null) idle("Выберите обычный диалог и доступный файл перед отправкой")
                    else { idle(); submit("Опиши, что видно на ${if (library.index.media(id)?.type == "video") "кадрах видео" else "фото"}", explicitIds = listOf(id)) }
                }
                "@close-session", "@delete-session" -> {
                    val operation = text.substringBefore(':')
                    interaction.activity(InteractionActivity.THINKING); refresh()
                    turn = scope.launch {
                        try {
                            val item = checkNotNull(library.index.session(id)) { "Диалог не найден" }
                            if (operation == "@delete-session") previewSessions(listOf(id), "Удали диалог ${item.title}")
                            else {
                                val previous = interaction.selected
                                if (previous != id) select(id)
                                val closingRevision = interaction.revision
                                try { directTool("sessions.close", JSONObject(), "Заверши диалог ${item.title}") }
                                catch (e: Exception) { if (previous != id && interaction.revision == closingRevision) select(previous); throw e }
                                item.closed = true; library.index.save(item)
                                select(previous?.takeIf { it != id })
                                report("Диалог завершён: ${item.title}")
                            }
                            idle()
                        } catch (e: Exception) { currentCoroutineContext().ensureActive(); idle(e.russianMessage("Не удалось изменить диалог. Проверьте подключение")) }
                    }
                }
            }
            return
        }
        val command = CommandRouter.route(text, interaction.mode == ListeningMode.AWAKE)
        if (command != null) { command(command, null); return }
        if (interaction.mode == ListeningMode.AWAKE) acceptAsk(text)
    }
    private fun acceptAsk(text: String, clip: VoiceClip? = null) {
        if (interaction.activity in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING)) {
            submit(text, clip); return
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
            submit(text, clip)
        }
        turn = replacement
        replacement.start()
    }
    private fun command(command: RoutedCommand, clip: VoiceClip?) {
        when (command.command) {
            LocalCommand.TEXT, LocalCommand.DEVICES, LocalCommand.DIALOGS, LocalCommand.MEDIA, LocalCommand.SETTINGS -> {
                val destination = when (command.command) {
                    LocalCommand.TEXT -> "typing"; LocalCommand.DEVICES -> "devices"; LocalCommand.DIALOGS -> "sessions"; LocalCommand.MEDIA -> "media"; else -> "configuration"
                }
                BobRuntime.state.update { it.copy(navigationRequest = NavigationRequest(destination)) }
            }
            LocalCommand.WAKE -> {
                if (interaction.mode == ListeningMode.ASLEEP) wake()
                if (command.remainder.isNotEmpty()) acceptAsk(command.remainder)
                else if (turn?.isActive != true) idle()
            }
            LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP -> {
                cancelWork()
                if (command.command == LocalCommand.SLEEP) interaction.sleep()
                val current = recording; recording = null; voice?.filming(false)
                if (current != null) {
                    interaction.activity(InteractionActivity.FINALIZING); refresh(); BobRuntime.status("Очищаю и сохраняю видео…")
                    turn = scope.launch { try { withContext(NonCancellable) { current.finish(clip?.startSample) }; idle("Видео очищено и сохранено на телефоне") }
                        catch (e: Exception) { currentCoroutineContext().ensureActive(); idle(e.russianMessage("Не удалось очистить видео. Файл недоступен")) } }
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
                            LocalCommand.PHOTO -> { val item = photo(); idle("Фото сохранено: ${item.label}") }
                            LocalCommand.VIDEO_START -> startVideo()
                            LocalCommand.CONFIGURATION -> { startConfiguration(); idle("Настройка. Предложите изменения; затем скажите «Применить настройки»") }
                            else -> Unit
                        }
                    } catch (e: Exception) { currentCoroutineContext().ensureActive(); idle(e.russianMessage("Действие не выполнено. Проверьте разрешения")) }
                }
                turn = work; work.start()
            }
        }
    }
    private suspend fun photo(): LibraryDatabase.Media {
        BobRuntime.status("Делаю фото…")
        val capture = openSource()
        try {
            var frame: VisualFrame? = if (capture is CameraSource || capture is HeadsetSource || capture is UsbCameraSource) capture.capture() else null
            repeat(30) { if (frame == null) { frame = runCatching { capture.capture() }.getOrNull(); if (frame == null) delay(100) } }
            return withContext(Dispatchers.IO) { library.savePhoto(checkNotNull(frame) { "Источник не передал фото" }, interaction.selected) }
        } finally { capture.close(); if (source === capture) source = null; BobRuntime.state.update { it.copy(preview = null) } }
    }
    private suspend fun openSource(): VisualSource {
        source?.close(); source = null
        if (supportsVideo(prefs.source)) requireCamera()
        val types = captureServiceTypes() or if (prefs.photoSource == "screen") ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        if (prefs.source == "screen" && screenData == null) {
            BobRuntime.state.update { it.copy(needsScreenConsent = true) }
            error("Разрешите снимок экрана кнопкой «Доступ к экрану», затем повторите команду")
        }
        startForeground(1, notification(), types)
        return (if (prefs.source == "screen") {
            val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(android.app.Activity.RESULT_OK, screenData!!); screenData = null
            ScreenSource(this, checkNotNull(projection)) { scope.launch { source?.close(); source = null; BobRuntime.status("Трансляция экрана завершена") } }
        } else if (prefs.source.startsWith("usb:")) UsbCameraSource.open(this, prefs.source) { BobRuntime.status("USB-камера недоступна. Подключите её и повторите команду") } else if (prefs.source.startsWith("headset:")) HeadsetSource(this, prefs.source) else CameraSource.open(this, this, prefs.source, onFrame = { bitmap -> BobRuntime.state.update { it.copy(preview = bitmap) } }, onLost = { BobRuntime.status("Камера недоступна") })).also { source = it }
    }
    private fun requireCamera() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            BobRuntime.state.update { it.copy(needsCameraPermission = true) }; error("Разрешите камеру кнопкой «Доступ к камере», затем повторите команду")
        }
    }
    private fun captureServiceTypes(): Int {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if ((supportsVideo(prefs.photoSource) || supportsVideo(prefs.videoSource)) &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (prefs.photoSource.startsWith("headset:") && HeadsetConnection.hasPermission(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        return types
    }
    private suspend fun startVideo() {
        check(supportsVideo(prefs.videoSource)) { "Видео отключено. Выберите камеру для видео в разделе «Конфигурация»" }
        requireCamera()
        source?.close(); source = null
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        val recorder = VideoRecorder(this, this, library, prefs.videoSource, interaction.selected, scope, prefs.recordingSeconds, prefs.recordingMiB) {
            command(RoutedCommand(LocalCommand.VIDEO_STOP), null)
        }
        recorder.start()
        recording = recorder
        interaction.activity(InteractionActivity.RECORDING); voice?.filming(true); refresh(); BobRuntime.status("Запись видео со звуком. Скажите: «Боб, останови запись»")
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
        interaction.select(null); syncedRevision = null; remoteConfirmation = null
        refresh()
        idle("Диалог удалён на сервере. История и черновики сохранены. Следующий вопрос начнёт новый диалог")
    }
    private fun submit(local: String, clip: VoiceClip? = null, waking: Boolean = false, explicitIds: List<String>? = null, retry: LibraryDatabase.Message? = null) {
        if (interaction.activity !in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING) || interaction.mode != ListeningMode.AWAKE) return
        interaction.activity(InteractionActivity.THINKING); refresh()
        turn = scope.launch {
            var draft: LibraryDatabase.Message? = null
            val liveVoice = prefs.voiceProvider == VoiceProvider.GEMINI_LIVE
            val liveSpeaker = if (liveVoice) LiveAudioSpeaker(this@BobService, this) else null
            var liveMuted = recording != null
            var requestRevision = interaction.revision
            try {
                val routed = if (clip == null) CommandRouter.route(local, true) else null
                if (routed != null) { command(routed, clip); return@launch }
                if (retry == null && explicitIds == null && localOperation(local)) { if (interaction.activity in setOf(InteractionActivity.THINKING, InteractionActivity.IDLE)) idle(); return@launch }
                val session = ensureDialog(); val revision = interaction.revision
                requestRevision = revision
                val transcript = if (clip == null) local else if (liveVoice) null else when (prefs.transcriptionEngine) {
                    TranscriptionEngine.VOSK -> if (waking) local else clip.localTranscript!!.getOrThrow()
                    TranscriptionEngine.ANDROID -> AndroidSpeechTranscriber.transcribe(this@BobService, clip.wav).let { if (waking) CommandRouter.stripWake(it) else it }
                    TranscriptionEngine.OPENAI -> null
                }
                val selected = explicitIds?.map { id -> checkNotNull(library.index.media(id)) { "Вложение недоступно" } } ?: staged()
                if (retry != null) {
                    val saved = JSONObject(backend!!.json("/v1/turns/${retry.id}"))
                    when (saved.getString("status")) {
                        "complete" -> {
                            val response = saved.getJSONObject("response")
                            retry.status = "sent"; retry.text = response.getString("transcript"); library.index.save(retry)
                            library.index.save(LibraryDatabase.Message().apply { id = retry.id + ":assistant"; this.session = retry.session; role = "assistant"; text = response.getString("answer"); created = System.currentTimeMillis(); status = "sent" })
                            JSONArray(retry.attachments).strings().forEach { id -> library.index.media(id)?.let { it.staged = false; library.index.save(it) } }
                            java.io.File(library.root, "drafts/${retry.id}.json").delete()
                            idle("Ответ восстановлен. Действия устройства повторно не выполнялись"); return@launch
                        }
                        "missing" -> Unit
                        else -> error("Предыдущий запрос прерван или ещё выполняется. Черновик сохранён; задайте новый вопрос")
                    }
                }
                val message = retry ?: LibraryDatabase.Message().apply { id = UUID.randomUUID().toString(); this.session = session; role = "user"; text = transcript ?: local; created = System.currentTimeMillis(); status = "sending"; attachments = JSONArray(selected.map { it.id }).toString() }
                message.status = "sending"; draft = message; library.index.save(message); refresh()
                BobRuntime.status("Готовлю ответ…")
                val payloadFile = java.io.File(library.root, "drafts/${message.id}.json")
                val savedPayload = if (retry != null && payloadFile.exists()) JSONObject(withContext(Dispatchers.IO) { payloadFile.readText() }) else null
                val attachments = savedPayload?.getJSONArray("attachments") ?: JSONArray()
                val videos = selected.count { it.type == "video" }
                val frameLimit = if (videos == 0) 12 else (12 - selected.count { it.type == "photo" }) / videos
                if (savedPayload == null) for (item in selected) attachments.put(MediaAttachments.prepare(this@BobService, item, prefs, backend!!, frameLimit))
                syncSelection()
                if (!interaction.accepts(session, revision)) return@launch
                requestId = message.id
                val payload = (savedPayload ?: JSONObject()).put("id", message.id).put("device_id", prefs.deviceId).put("session_id", session).put("revision", revision)
                    .put("text", savedPayload?.opt("text") ?: transcript ?: JSONObject.NULL).put("audio", savedPayload?.opt("audio") ?: if (transcript == null) android.util.Base64.encodeToString(clip!!.wav, android.util.Base64.NO_WRAP) else JSONObject.NULL)
                    .put("attachments", attachments).put("device_context", deviceContext(message.text))
                if (liveVoice) payload.put("voice_provider", VoiceProvider.GEMINI_LIVE.name).put("transcript_hint", local)
                else { payload.remove("voice_provider"); payload.remove("transcript_hint") }
                withContext(Dispatchers.IO) {
                    payloadFile.parentFile?.mkdirs()
                    payloadFile.outputStream().use { it.write(payload.toString().toByteArray()); it.fd.sync() }
                }
                val response = requestTurn(payload, message, session, revision, beforeAction = { action ->
                    if (liveVoice && action.optString("name") == "capture.video_start") { liveMuted = true; liveSpeaker?.close(); voice?.playback(null) }
                }) { event ->
                    check(liveVoice && interaction.accepts(session, revision)) { "Диалог изменился" }
                    when (event.getString("type")) {
                        "voice_text" -> {
                            val answer = event.getString("text")
                            check(answer.length <= 16_000) { "Слишком длинный ответ AI-сервиса" }
                            if (!liveMuted) voice?.playback(answer)
                            BobRuntime.state.update { it.copy(answer = answer) }
                        }
                        "audio" -> {
                            check(event.getInt("sample_rate") == 24000) { "Неподдерживаемый звук AI-сервиса" }
                            if (!liveMuted) liveSpeaker!!.append(android.util.Base64.decode(event.getString("data"), android.util.Base64.DEFAULT))
                            if (!liveMuted && interaction.activity != InteractionActivity.SPEAKING) {
                                interaction.activity(InteractionActivity.SPEAKING); refresh(); BobRuntime.status("Говорит · AI-сервис")
                            }
                        }
                    }
                }
                if (!interaction.accepts(session, revision) || response.getLong("revision") != revision || response.getString("session_id") != session || response.getString("request_id") != message.id) return@launch
                requestId = null; payloadFile.delete()
                message.text = response.getString("transcript"); message.status = "sent"; library.index.save(message)
                library.index.save(LibraryDatabase.Message().apply { id = message.id + ":assistant"; this.session = session; role = "assistant"; text = response.getString("answer"); created = System.currentTimeMillis(); status = "sent" })
                selected.forEach { it.staged = false; library.index.save(it) }
                val action = response.optJSONObject("action")
                val actionResult = if (action != null) executeAction(action, response.getString("transcript")) else null
                if (action != null && actionResult != null) runCatching { backend!!.json("/v1/tool-results", JSONObject().put("id", action.getString("id")).put("turn_id", message.id).put("revision", revision).put("result", actionResult).put("expires_at", action.getLong("expires_at"))) }
                BobRuntime.state.update { it.copy(transcript = message.text, answer = actionResult?.optString("message")?.takeIf { it.isNotEmpty() } ?: response.getString("answer")) }
                refresh()
                if (liveVoice) {
                    if (!liveMuted && interaction.accepts(session, revision)) liveSpeaker?.finish()
                } else if (interaction.mode == ListeningMode.AWAKE && recording == null && queuedSend == null) {
                    interaction.activity(InteractionActivity.SPEAKING); voice?.playback(BobRuntime.state.value.answer); refresh()
                    try { speaker?.speak(BobRuntime.state.value.answer) } finally { voice?.playback(null) }
                }
                val send = queuedSend; queuedSend = null
                idle()
                if (send != null) queueMessage(send.first, send.second)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                syncedRevision = null
                if (e is BackendException && e.code == "session_not_found" && interaction.revision == requestRevision) recoverMissingSession()
                idle(e.russianMessage("Не удалось ответить. Файлы и черновик сохранены"))
            } finally {
                liveSpeaker?.close()
                if (liveVoice) voice?.playback(null)
                draft?.let { if (it.status == "sending") { it.status = "draft"; library.index.save(it) } }
                refresh()
            }
        }
    }
    /** Tool requests arrive immediately on the same connection as the model turn. */
    private suspend fun requestTurn(payload: JSONObject, message: LibraryDatabase.Message, session: String, revision: Long, beforeAction: (JSONObject) -> Unit = {}, voiceEvent: (JSONObject) -> Unit = {}): JSONObject {
        val handled = mutableSetOf<String>()
        return backend!!.turn(payload, voiceEvent) { action ->
            check(interaction.accepts(session, revision)) { "Диалог изменился" }
            check(handled.add(action.getString("id"))) { "Действие уже принято" }
            beforeAction(action)
            captureForModel(action, message, session, revision).also {
                currentCoroutineContext().ensureActive()
                check(interaction.accepts(session, revision)) { "Диалог изменился" }
            }
        }
    }
    private suspend fun captureForModel(action: JSONObject, message: LibraryDatabase.Message, session: String, revision: Long): JSONObject {
        val name = action.getString("name")
        val arguments = action.getJSONObject("arguments")
        check(if (name == "media.view_photo") arguments.length() == 1 && arguments.optString("id").isNotBlank()
            else name in setOf("capture.photo", "capture.video_start", "capture.video_stop") && arguments.length() == 0) { "Неизвестное действие устройства" }
        check(action.getLong("revision") == revision && interaction.accepts(session, revision)
            && action.getLong("expires_at") >= System.currentTimeMillis() / 1000) { "Запрос съёмки истёк" }
        val id = action.getString("id")
        library.index.action(id)?.let { return JSONObject(it.result) }
        // Reserve before opening the camera. A recovered turn never repeats capture.
        library.index.save(LibraryDatabase.Action().apply { this.id = id; result = JSONObject().put("error", "Съёмка была прервана. Повторите вопрос").toString() })
        val result = try {
            when (name) {
                "media.view_photo" -> {
                    val item = checkNotNull(library.questionPhotos(session).firstOrNull { it.id == arguments.getString("id") }) { "Это фото недоступно в текущем диалоге. Прикрепите нужное фото" }
                    BobRuntime.status("Смотрю сделанное фото…")
                    val attachment = MediaAttachments.prepare(this, item, prefs, backend!!)
                    message.attachments = JSONArray((JSONArray(message.attachments).strings() + item.id).distinct()).toString()
                    library.index.save(message); refresh()
                    JSONObject().put("attachment", attachment)
                }
                "capture.video_start" -> {
                    check(recording == null) { "Видео уже записывается" }
                    startVideo()
                    // The model still owns this turn; a new utterance may replace it.
                    interaction.activity(InteractionActivity.THINKING); refresh()
                    JSONObject().put("recording", true)
                }
                "capture.video_stop" -> {
                    val current = checkNotNull(recording) { "Нет активной записи видео" }
                    recording = null; voice?.filming(false); interaction.activity(InteractionActivity.FINALIZING); refresh()
                    BobRuntime.status("Очищаю и сохраняю видео…")
                    val item = withContext(NonCancellable) { current.finish() }
                    JSONObject().put("recording", false).put("media", JSONObject().put("id", item.id).put("kind", "video")
                        .put("label", item.label).put("duration_ms", item.durationMs).put("status", item.status))
                }
                else -> {
                    check(recording == null) { "Во время видео фото недоступно" }
                    val item = photo()
                    check(interaction.accepts(session, revision)) { "Диалог изменился" }
                    val attachment = MediaAttachments.prepare(this, item, prefs, backend!!)
                    message.attachments = JSONArray((JSONArray(message.attachments).strings() + item.id).distinct()).toString()
                    library.index.save(message); refresh(); BobRuntime.status("Фото сделано. Готовлю ответ…")
                    JSONObject().put("attachment", attachment)
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            JSONObject().put("error", e.russianMessage("Не удалось выполнить съёмку. Проверьте разрешения и источник").take(500))
        }
        // Store a compact receipt. JPEG bytes are kept in the private library;
        // an interrupted action must never re-upload or recapture on recovery.
        library.index.updateAction(id, JSONObject().put("error", "Этот запрос съёмки уже выполнен. Задайте новый вопрос").toString())
        return result
    }
    private fun queueMessage(question: String, ids: List<String>) {
        val selected = interaction.selected; val revision = interaction.revision
        scope.launch {
            yield()
            if (interaction.mode == ListeningMode.AWAKE && interaction.selected == selected && interaction.revision == revision) submit(question, explicitIds = ids)
        }
    }
    private fun stage(ids: List<String>, value: Boolean) {
        val selected = ensureDialog()
        val exact = ids.map { checkNotNull(library.index.media(it)) { "Файл недоступен" } }
        check(exact.size <= 4) { "За одно сообщение можно прикрепить до четырёх файлов" }
        exact.forEach { it.staged = value; it.stagedSession = if (value) selected else null; library.index.save(it) }; refresh()
    }
    private fun ordinal(text: String): Int? = when {
        Regex("(?:перв|один)").containsMatchIn(text) -> 0
        Regex("(?:втор|два)").containsMatchIn(text) -> 1
        Regex("(?:трет|три)").containsMatchIn(text) -> 2
        else -> Regex("\\d+").find(text)?.value?.toIntOrNull()?.minus(1)
    }
    private suspend fun localOperation(text: String): Boolean {
        val words = CommandRouter.normalized(text).removePrefix("боб ")
        val selected = interaction.selected
        when {
            words.startsWith("найди разговор") || words.startsWith("найди диалог") -> {
                val query = words.substringAfter("про ", "").trim()
                val remoteMatches = runCatching { synchronizeSessions(query) }.getOrDefault(emptyList())
                val items = library.index.sessions().filter { !it.configuration && (it.id in remoteMatches || query.isBlank() || it.title.contains(query, true) || library.index.messages(it.id).any { m -> m.text.contains(query, true) }) }
                BobRuntime.state.update { it.copy(dialogSearchQuery = query, dialogSearchMatches = items.map { item -> item.id }) }
                sessionMatches = items.map { it.id }; report(items.mapIndexed { i, item -> "${i + 1}. ${item.title}, ${date(item.created)}${if (item.closed) ", закрыт" else ""}" }.joinToString("\n").ifEmpty { "Разговоры не найдены" })
            }
            words.startsWith("переключись на ") -> {
                val id = ordinal(words)?.let { sessionMatches.getOrNull(it) }; check(id != null) { "Сначала найдите разговор и назовите номер из списка" }; select(id)
            }
            words.startsWith("начни новый диалог") || words.startsWith("новый диалог") -> { val title = words.substringAfter("про ", "Новый диалог"); select(library.newSession(title).id) }
            words == "заверши этот диалог" || words == "закрой текущий диалог" -> {
                selected?.let { directTool("sessions.close", JSONObject(), text) }
                selected?.let { id -> library.index.session(id)?.let { it.closed = true; library.index.save(it) } }; select(null)
            }
            words == "удали текущий диалог" -> { check(selected != null); previewSessions(listOf(selected), text) }
            words == "удали закрытые диалоги старше месяца" -> { val targets = library.index.sessions().filter { it.closed && it.created < System.currentTimeMillis() - 30L * 86400000 }.map { it.id }; check(targets.isNotEmpty()) { "Подходящих диалогов нет" }; previewSessions(targets, text) }
            words == "подтверждаю удаление" -> confirm(text)
            words.startsWith("покажи последние фото") || words.startsWith("покажи последние видео") || words == "покажи медиа" -> {
                val type = if (words.contains("фото")) "photo" else if (words.contains("видео")) "video" else null
                val items = library.index.media().filter { type == null || it.type == type }.take(20); mediaMatches = items.map { it.id }
                report(items.mapIndexed { i, item -> "${i + 1}. ${item.label}, ${date(item.created)}" }.joinToString("\n").ifEmpty { "Сохранённых файлов нет" })
            }
            words.startsWith("назови ") && (words.contains("фото") || words.contains("видео")) -> {
                val item = resolveMedia(words); val label = text.substringAfter(':', "").trim().ifEmpty { Regex("(?:фото|видео)\\s+(.+)$").find(text)?.groupValues?.get(1).orEmpty() }
                check(label.isNotBlank()) { "Назовите подпись после двоеточия" }; item.label = label.take(160); library.index.save(item); report("Название сохранено: ${item.label}")
            }
            words.startsWith("прикрепи ") -> { stage(listOf(resolveMedia(words).id), true); report("Файл прикреплён к следующему сообщению") }
            words.startsWith("открепи ") -> { stage(listOf(resolveMedia(words).id), false); report("Вложение снято") }
            words.startsWith("удали ") && (words.contains("фото") || words.contains("видео")) -> {
                val item = resolveMedia(words); interaction.preview("media", listOf(item.id), System.currentTimeMillis()); report("Удалить ${item.label}, ${date(item.created)}? Скажите «Подтверждаю удаление» в течение 30 секунд")
            }
            words.startsWith("отправь ") && (words.contains("фото") || words.contains("видео")) -> {
                val item = resolveMedia(words); val question = words.substringAfter(" и ", "Что на этом ${if (item.type == "photo") "фото" else "видео"}?")
                queueMessage(question, listOf(item.id))
            }
            words == "заверши настройку" || words == "закончи настройку" -> finishConfiguration()
            else -> return false
        }
        refresh(); return true
    }
    private fun report(message: String) { BobRuntime.state.update { it.copy(answer = message, status = message) } }
    private fun resolveMedia(words: String): LibraryDatabase.Media {
        val type = if (words.contains("видео")) "video" else if (words.contains("фото")) "photo" else null
        val available = library.index.media().filter { type == null || it.type == type }
        val result = if (words.contains("последн")) available.firstOrNull() else ordinal(words)?.let { number ->
            if (mediaMatches.isNotEmpty()) mediaMatches.getOrNull(number)?.let { library.index.media(it) } else available.getOrNull(number)
        }
        return checkNotNull(result) { "Уточните файл: последнее фото или номер из списка" }
    }
    private suspend fun previewSessions(ids: List<String>, text: String) {
        syncSelection(); val result = directTool("sessions.delete_preview", JSONObject().put("ids", JSONArray(ids)), text)
        remoteConfirmation = result.getString("confirmation_id"); interaction.preview("sessions", ids, System.currentTimeMillis())
        report(ids.joinToString("\n") { id -> library.index.session(id)?.let { "${it.title}, ${date(it.created)}" } ?: id } + "\nУдалить эти диалоги? Скажите «Подтверждаю удаление» в течение 30 секунд. Медиа останутся.")
    }
    private suspend fun confirm(text: String) {
        val confirmation = interaction.confirm(System.currentTimeMillis()) ?: error("Нет действующего подтверждения. Повторите запрос удаления")
        if (confirmation.kind == "media") confirmation.targets.forEach { library.deleteMedia(it) }
        else {
            val id = checkNotNull(remoteConfirmation) { "Подтверждение сервера истекло" }
            directTool("sessions.delete_confirm", JSONObject().put("confirmation_id", id), text)
            confirmation.targets.forEach { library.deleteSession(it) }
            if (interaction.selected in confirmation.targets) select(null)
        }
        remoteConfirmation = null; report("Удалено")
    }
    private suspend fun directTool(name: String, args: JSONObject, text: String): JSONObject {
        syncSelection()
        return JSONObject(backend!!.json("/v1/tools", JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", prefs.deviceId).put("session_id", interaction.selected ?: JSONObject.NULL).put("revision", interaction.revision).put("name", name).put("arguments", args).put("text", text).put("expires_at", System.currentTimeMillis() / 1000 + 30)))
    }
    private suspend fun synchronizeSessions(query: String = ""): List<String> {
        val rows = JSONArray(backend!!.json("/v1/sessions?q=" + java.net.URLEncoder.encode(query, "UTF-8")))
        repeat(rows.length()) { i -> val row = rows.getJSONObject(i); val id = row.getString("id")
            val item = library.index.session(id) ?: LibraryDatabase.Session().apply { this.id = id }
            item.title = row.getString("title"); item.created = row.getLong("created") * 1000; item.closed = !row.isNull("closed"); item.configuration = row.getBoolean("configuration"); item.synced = true; library.index.save(item)
        }
        return (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }
    }
    private fun select(id: String?) {
        val item = id?.let { checkNotNull(library.index.session(it)) { "Диалог не найден" } }
        preparation?.cancel(); preparation = null
        item?.let { it.closed = false; library.index.save(it) }
        interaction.select(id); remoteConfirmation = null; sessionMatches = emptyList(); mediaMatches = emptyList(); refresh()
        scope.launch { runCatching {
            syncSelection()
            if (id != null) {
                val history = JSONArray(backend!!.json("/v1/sessions/$id/messages"))
                repeat(history.length()) { i -> val row = history.getJSONObject(i); library.index.save(LibraryDatabase.Message().apply {
                    this.id = row.getString("id"); session = id; role = row.getString("role"); text = row.getString("text"); created = row.getLong("created") * 1000; status = "sent"
                }) }; refresh()
            }
        } }
        report(if (item == null) "Диалог завершён. Следующий вопрос начнёт новый" else "Выбран диалог: ${item.title}")
    }
    private fun startConfiguration() {
        if (interaction.selected?.let { library.index.session(it)?.configuration } == true) return
        prefs.previousDialog = interaction.selected; select(library.newSession("Настройка Боба", true).id)
    }
    private fun finishConfiguration() { select(prefs.previousDialog?.takeIf { library.index.session(it) != null }); prefs.previousDialog = null; report("Настройка завершена") }
    private fun deviceContext(text: String): JSONObject {
        val mediaRequest = Regex("фото|видео|медиа|сним").containsMatchIn(text.lowercase())
        val ids = if (mediaRequest) library.index.media().take(100).map { it.id } else mediaMatches.take(100)
        val photos = library.questionPhotos(interaction.selected)
        val photoIds = photos.map { it.id }.toSet()
        return JSONObject()
        .put("capabilities", JSONObject().put("capture_photo", captureEnabled() && recording == null)
            .put("view_photo", captureEnabled() && photos.isNotEmpty())
            .put("video_start", captureEnabled() && recording == null && supportsVideo(prefs.videoSource))
            .put("video_stop", captureEnabled() && recording != null))
        .put("recording", recording != null)
        .put("selected_dialog", interaction.selected?.let { library.index.session(it) }?.let { library.sessionJson(it) } ?: JSONObject.NULL)
        .put("sessions", JSONArray(sessionMatches.take(100).mapNotNull { library.index.session(it) }.map { library.sessionJson(it) }))
        .put("recent_photo", photos.firstOrNull()?.let { library.mediaJson(it) } ?: JSONObject.NULL)
        .put("media", JSONArray((photos.take(20).map { it.id } + staged().map { it.id } + ids).distinct().take(100).mapNotNull { library.index.media(it) }
            .map { library.mediaJson(it).put("can_view", it.id in photoIds) }))
        .put("settings", appSettings())
    }
    private fun captureEnabled() = interaction.mode == ListeningMode.AWAKE && interaction.selected?.let { library.index.session(it)?.configuration } != true
    private fun appSettings() = JSONObject().put("transcription_provider", prefs.transcriptionEngine.name).put("tts_rate", prefs.ttsRate).put("tts_voice", prefs.ttsVoice).put("source", prefs.photoSource).put("photo_source", prefs.photoSource).put("video_source", prefs.videoSource).put("recording_seconds", prefs.recordingSeconds).put("recording_mib", prefs.recordingMiB)
    private suspend fun executeAction(action: JSONObject, userText: String): JSONObject {
        check(action.getLong("expires_at") >= System.currentTimeMillis() / 1000 && action.getLong("revision") == interaction.revision) { "Действие устройства истекло" }
        val id = action.getString("id"); library.index.action(id)?.let { return JSONObject(it.result) }
        // Reserve before executing. A crash cannot replay a destructive/Send action.
        library.index.save(LibraryDatabase.Action().apply { this.id = id; result = JSONObject().put("message", "Действие уже принято; после сбоя повторите запрос").toString() })
        val args = action.getJSONObject("arguments")
        val message = when (val name = action.getString("name")) {
            "sessions.switch" -> { val target = args.getString("id"); synchronizeSessions(); select(target); "Диалог переключён" }
            "sessions.close" -> { interaction.selected?.let { library.index.session(it)?.let { item -> item.closed = true; library.index.save(item) } }; select(null); "Диалог завершён" }
            "sessions.delete_preview" -> {
                val ids = args.getJSONArray("ids").strings(); remoteConfirmation = args.getString("confirmation_id")
                interaction.preview("sessions", ids, System.currentTimeMillis())
                val targets = args.getJSONArray("targets")
                val listing = (0 until targets.length()).joinToString("\n") { index ->
                    val row = targets.getJSONObject(index)
                    "${row.getString("title")}, ${date(row.getLong("created") * 1000)}"
                }
                listing + "\nУдалить эти диалоги? Скажите «Подтверждаю удаление» в течение 30 секунд. Медиа останутся."
            }

            "configuration.proposed" -> "Предложение настроек: ${args.getJSONObject("settings")}. Скажите «Применить настройки» в течение 30 секунд"
            "sessions.deleted" -> { val ids = args.getJSONArray("ids").strings(); ids.forEach { library.deleteSession(it) }; if (interaction.selected in ids) select(null); "Диалоги удалены; медиа сохранены" }
            "configuration.start" -> { startConfiguration(); "Открыта настройка" }
            "configuration.finish" -> { finishConfiguration(); "Настройка завершена" }
            "configuration.applied" -> applySettings(args.getJSONObject("settings"))
            "media.search" -> {
                val query = args.optString("query"); val items = library.index.media().filter { it.label.contains(query, true) }; mediaMatches = items.map { it.id }
                items.mapIndexed { i, item -> "${i + 1}. ${item.label}, ${date(item.created)}" }.joinToString("\n").ifEmpty { "Файлы не найдены" }
            }
            "media.rename" -> { val item = checkNotNull(library.index.media(args.getString("id"))); item.label = args.getString("label").take(160); library.index.save(item); "Название сохранено" }
            "media.stage", "media.unstage" -> { stage(args.getJSONArray("ids").strings(), name == "media.stage"); "Вложения изменены" }
            "media.delete_preview" -> {
                val targets = args.getJSONArray("ids").strings(); val items = targets.map { checkNotNull(library.index.media(it)) }
                interaction.preview("media", targets, System.currentTimeMillis()); items.joinToString { "${it.label}, ${date(it.created)}" } + ". Удалить? Скажите «Подтверждаю удаление» в течение 30 секунд"
            }
            "messages.send" -> {
                val words = CommandRouter.normalized(userText).removePrefix("боб ")
                check(listOf("отправь ", "перешли ", "пошли ", "передай ").any { words.startsWith(it) }) { "Отправка требует явной команды" }
                val ids = args.getJSONArray("ids").strings()
                ids.forEach { checkNotNull(library.index.media(it)) { "Файл недоступен" } }
                check(ids.isNotEmpty() && ids.size <= 4)
                queuedSend = args.getString("question") to ids
                "Отправляю выбранные вложения с вопросом"
            }
            "sleep" -> { interaction.sleep(); source?.close(); source = null; "Спит" }
            else -> error("Неизвестное действие устройства")
        }
        return JSONObject().put("message", message).also { library.index.updateAction(id, it.toString()) }
    }
    private suspend fun applySettings(settings: JSONObject): String {
        val applied = mutableListOf<String>(); val failed = mutableListOf<String>()
        settings.keys().forEach { key ->
            runCatching {
                when (key) {
                    "transcription_provider" -> { val value = TranscriptionEngine.valueOf(settings.getString(key)); if (value == TranscriptionEngine.ANDROID) check(AndroidSpeechTranscriber.availability(this).ready) { "Русский язык Android недоступен" }; prefs.transcriptionEngine = value }
                    "tts_rate" -> { val value = settings.getDouble(key).toFloat(); require(value in 0.5f..2f); prefs.ttsRate = value }
                    "tts_voice" -> { speaker?.configure(settings.getString(key), prefs.ttsRate); prefs.ttsVoice = settings.getString(key) }
                    "source" -> { val value = settings.getString(key); check(value == "screen" || (CameraSource.cameras(this) + UsbCameraSource.cameras(this) + HeadsetConnection.devices(this)).any { it.first == value }) { "Источник недоступен" }; prefs.source = value }
                    "recording_seconds" -> { val value = settings.getInt(key); require(value in 5..120); prefs.recordingSeconds = value }
                    "recording_mib" -> { val value = settings.getInt(key); require(value in 5..200); prefs.recordingMiB = value }
                    "model", "answer_style", "context_budget" -> Unit
                    else -> error("Недоступная настройка")
                }
            }.onSuccess { applied.add(key) }.onFailure { failed.add(key) }
        }
        speaker?.configure(prefs.ttsVoice, prefs.ttsRate)
        return "Применено: ${applied.joinToString()}." + if (failed.isNotEmpty()) " Не применено на телефоне: ${failed.joinToString()}. Серверные изменения применены отдельно." else ""
    }
    private fun date(time: Long) = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.forLanguageTag("ru")).format(java.util.Date(time))
    private fun fail(message: String) { BobRuntime.state.update { it.copy(needsResume = true, status = message) }; stopSelf() }
    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("bob", "Боб слушает", NotificationManager.IMPORTANCE_LOW))
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, BobService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, "bob").setSmallIcon(R.drawable.ic_bob).setContentTitle("Боб").setContentText("Скажите: «Боб, проснись»").setContentIntent(activity).addAction(0, "Остановить", stop).setOngoing(true).build()
    }
    override fun onDestroy() {
        val current = recording; recording = null
        val pendingTurn = turn; val pendingId = requestId
        interaction.sleep(); prefs.selectionRevision = interaction.revision
        val selected = interaction.selected; val revision = interaction.revision
        // The service scope is going away; bounded cancellation uses an independent client.
        CoroutineScope(Dispatchers.IO).launch {
            val cancellationClient = BackendClient(prefs)
            try { withTimeout(5000) { if (pendingId != null) cancellationClient.cancel(pendingId); cancellationClient.event("sleep", selected, revision) } }
            catch (_: Exception) { /* An unavailable backend still has a bounded turn deadline. */ }
            finally { cancellationClient.close() }
        }
        pendingTurn?.cancel(); voice?.close(); source?.close(); speaker?.close(); backend?.close(); scope.cancel()
        CoroutineScope(Dispatchers.Main).launch {
            try { pendingTurn?.join(); if (current != null) current.abort() } finally { library.close() }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        BobRuntime.state.update { it.copy(running = false, mode = ListeningMode.ASLEEP, activity = InteractionActivity.IDLE, needsResume = true, preview = null, audioLevel = 0f) }
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }

    companion object {
        const val STOP = "dev.bob.assistant.STOP"
        const val COMMAND = "dev.bob.assistant.COMMAND"
        const val SCREEN_CONSENT = "dev.bob.assistant.SCREEN_CONSENT"
        const val CAPTURE_SOURCES = "dev.bob.assistant.CAPTURE_SOURCES"
        const val PHOTO_SOURCE = "photo_source"
        const val VIDEO_SOURCE = "video_source"
        const val TEXT = "text"
        const val PROJECTION = "projection"
    }
}
internal fun JSONArray.strings() = (0 until length()).map { getString(it) }
