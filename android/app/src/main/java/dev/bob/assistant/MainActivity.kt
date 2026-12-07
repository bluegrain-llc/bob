package dev.bob.assistant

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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.update

class MainActivity : ComponentActivity() {
    private lateinit var prefs: BobPreferences
    private var cameras by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var headsets by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var headsetPermissionPending = false
    private var selected by mutableStateOf("")
    private var showSettings by mutableStateOf(false)
    private var selectedVideo by mutableStateOf("")
    private var cameraPermissionPending = false
    private var initialLaunch = true
    private var page by mutableStateOf("dialog")
    private var viewing by mutableStateOf<LibraryDatabase.Media?>(null)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (headsetPermissionPending) { headsetPermissionPending = false; listHeadsets() }
        else if (cameraPermissionPending) { cameraPermissionPending = false; listCameras(); BobRuntime.state.update { it.copy(needsCameraPermission = false) } }
        else if (hasRequiredPermissions()) startChosen()
        else { queuedCommand = null; BobRuntime.status("Разрешите микрофон и доступ к выбранному источнику в настройках Android, затем нажмите «Продолжить»") }
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startService(Intent(this, BobService::class.java).setAction(BobService.SCREEN_CONSENT).putExtra(BobService.PROJECTION, result.data))
            BobRuntime.status("Доступ к экрану получен. Повторите команду фото")
        }
        else { BobRuntime.status("Доступ к экрану не разрешён. Нажмите «Продолжить», чтобы повторить"); BobRuntime.state.update { it.copy(needsResume = true) } }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = resources.getInteger(R.integer.bob_screen_orientation)
        volumeControlStream = BobSpeechAudio.volumeStream
        prefs = BobPreferences(this)
        selected = prefs.source
        selectedVideo = prefs.videoSource
        page = savedInstanceState?.getString("bob-page") ?: if (selected.isEmpty()) "devices" else "dialog"
        typing = savedInstanceState?.getBoolean("bob-typing") ?: false
        showSettings = prefs.serverUrl.isBlank() || prefs.token.isBlank()
        enableEdgeToEdge()
        setContent { BobTheme { BobScreen() } }
        listCameras()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("bob-page", page); outState.putBoolean("bob-typing", typing)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        selected = prefs.photoSource
        selectedVideo = prefs.videoSource
        listHeadsets()
        listCameras()
        if (!BobRuntime.state.value.running) LocalLibrary(this, prefs).use { library ->
            val id = prefs.selectedDialog?.takeIf { library.index.session(it) != null }
            BobRuntime.state.update { it.copy(sessions = library.index.sessions(), media = library.index.media(), selectedDialog = id, history = id?.let { library.index.messages(it) }.orEmpty(), dialogPreviews = library.index.sessions().associate { it.id to library.index.messages(it.id).lastOrNull()?.text.orEmpty().take(160) }) }
        }
        // Rotation and background/foreground transitions attach to the same running service.
        if (initialLaunch) {
            initialLaunch = false
            val state = BobRuntime.state.value
            if (!state.running && selected.isNotEmpty() && !showSettings && !state.needsResume) requestStart()
        }
    }
    private fun hasRequiredPermissions(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        (!prefs.source.startsWith("headset:") || headsetPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED })
    private fun requestStart() {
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
        if (BobRuntime.state.value.running || selected.isEmpty()) return
        launchBob(null)
    }
    private fun requestScreenConsent() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val consent = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent()
        projection.launch(consent)
    }
    private fun command(text: String) {
        startService(Intent(this, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text))
    }

    private fun launchBob(data: Intent?) {
        try {
            val intent = Intent(this, BobService::class.java).apply { if (data != null) putExtra(BobService.PROJECTION, data) }
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) { BobRuntime.status("Откройте Боба и нажмите «Продолжить», чтобы разрешить запись") }
    }
    private fun stop() {
        queuedCommand = null
        prefs.wanted = false
        stopService(Intent(this, BobService::class.java))
        BobRuntime.state.update { it.copy(running = false, needsResume = true, status = "Боб остановлен") }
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
            catch (_: Exception) { BobRuntime.status("Не удалось получить список камер. Подключите камеру и повторите") }
        }
    }
    private var setting by mutableStateOf<String?>(null)
    private var settingsRevision by mutableIntStateOf(0)
    private var typing by mutableStateOf(false)
    private var queuedCommand: String? = null

    private fun navigate(destination: String) {
        viewing = null
        if (destination == "typing") { page = "dialog"; typing = true } else { page = destination; typing = false }
        if (destination == "devices") { listCameras(); listHeadsets() }
    }
    private fun awakeCommand(text: String) {
        val state = BobRuntime.state.value
        if (!state.running) { queuedCommand = text; requestStart() }
        else {
            if (state.mode == ListeningMode.ASLEEP) command("Боб, проснись")
            command(text)
        }
    }
    private fun railAction(action: String) {
        when (action) {
            "voice" -> if (!BobRuntime.state.value.running) requestStart() else command(if (BobRuntime.state.value.mode == ListeningMode.ASLEEP) "Боб, проснись" else "Боб, спи")
            "photo" -> awakeCommand("Боб, фото")
            "video" -> awakeCommand(if (BobRuntime.state.value.activity == InteractionActivity.RECORDING) "Боб, стоп видео" else "Боб, видео")
            else -> navigate(action)
        }
    }
    @Composable private fun BobScreen() {
        val state by BobRuntime.state.collectAsStateWithLifecycle()
        val snackbar = remember { SnackbarHostState() }
        val navigation = rememberDrawerState(DrawerValue.Closed)
        val navigationScope = rememberCoroutineScope()
        val openNavigation: () -> Unit = { navigationScope.launch { navigation.open() } }
        val closeNavigation: () -> Unit = { navigationScope.launch { navigation.close() } }
        val navigationOpen = navigation.isOpen || navigation.targetValue == DrawerValue.Open
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(navigationOpen) { if (navigationOpen) keyboard?.hide() }
        var deleteDialog by remember { mutableStateOf<LibraryDatabase.Session?>(null) }
        androidx.activity.compose.BackHandler(viewing != null || page != "dialog" || typing) {
            if (viewing != null) viewing = null else if (typing) typing = false else navigate("dialog")
        }
        LaunchedEffect(state.photoSource, state.videoSource, state.running) {
            if (state.running) { selected = state.photoSource; selectedVideo = state.videoSource }
        }
        LaunchedEffect(state.navigationRequest) {
            state.navigationRequest?.let { request ->
                navigation.close()
                navigate(request.destination)
                BobRuntime.state.update { if (it.navigationRequest?.id == request.id) it.copy(navigationRequest = null) else it }
            }
        }
        LaunchedEffect(state.running, state.status) {
            if (state.running && (state.status.startsWith("Спит") || state.status.startsWith("Слушает"))) {
                queuedCommand?.let { queued -> queuedCommand = null; awakeCommand(queued) }
            }
        }
        LaunchedEffect(state.running, state.needsResume) {
            if (!state.running && state.needsResume) queuedCommand = null
        }
        LaunchedEffect(state.status) {
            val normal = listOf("Спит", "Слушает", "Загрузка", "Делаю фото", "Запись видео", "Очищаю", "Думаю", "Говорю")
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
                            NavigationRailItem(selected = page == destination.id, onClick = { navigate(destination.id) }, icon = { BobIcon(destination.icon, destination.label) }, label = { Text(destination.label) })
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        val title = if (viewing != null) "Медиа" else when (page) {
                            "sessions" -> "Диалоги"; "media" -> "Медиа"; "configuration" -> "Конфигурация"; "devices" -> "Устройства"; else -> "Боб"
                        }
                        if (page != "dialog" || viewing != null) PageBar(title, {
                            if (viewing != null) viewing = null else navigate("dialog")
                        }) {
                            if (viewing == null && page == "devices") {
                                BobIconButton(R.drawable.ui_plus, "Добавить устройство", { setting = "add-device" })
                            }
                        }
                        if (state.pendingConfirmation) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(state.answer, style = MaterialTheme.typography.bodyMedium)
                                Row { TextButton(onClick = { command("Подтверждаю удаление") }) { Text("Подтвердить удаление") }; TextButton(onClick = { command("Боб, отмена") }) { Text("Отмена") } }
                            }
                        }
                        if (state.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (state.activity == InteractionActivity.RECORDING) "Запись видео со звуком" else "Сохранение видео…", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { command("Боб, стоп видео") }, enabled = state.activity == InteractionActivity.RECORDING) { Text("Завершить") }
                            }
                        }
                        if (state.needsCameraPermission || state.needsScreenConsent || state.needsResume || !state.running && page !in listOf("configuration", "devices") || state.running && state.mode == ListeningMode.ASLEEP && (page in listOf("sessions", "media") || typing)) {
                            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(when { state.needsCameraPermission -> "Нужен доступ к камере"; state.needsScreenConsent -> "Нужен доступ к экрану"; !state.running -> if (state.needsResume) state.status else "Боб остановлен"; else -> "Разбудите Боба для действий" }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { when { state.needsCameraPermission -> requestCameras(); state.needsScreenConsent -> requestScreenConsent(); state.running -> command("Боб, проснись"); else -> requestStart() } }) { Text(if (state.running && state.mode == ListeningMode.ASLEEP) "Разбудить" else "Продолжить") }
                            }
                        }
                        if (state.voiceMissing) TextButton(onClick = { runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) } }) { Text("Установить русский голос") }
                        Box(Modifier.weight(1f).fillMaxWidth().navigationSwipe(enabled = page == "dialog" && viewing == null, towardsLeft = true, onSwipe = openNavigation)) {
                            val item = viewing?.let { saved -> state.media.firstOrNull { it.id == saved.id } }
                            if (viewing != null && item != null) MediaDetails(item, state) else when (page) {
                                "configuration" -> Configuration(prefs, settingsRevision) { key -> if (key == "devices") navigate("devices") else if (key == "voice-config") { navigate("dialog"); awakeCommand("Боб, настройка") } else setting = key }
                                "devices" -> DevicesScreen(state)
                                "sessions" -> Dialogs(state, { id -> navigate("dialog"); awakeCommand("@select:$id") }, { title -> navigate("dialog"); awakeCommand("@new:$title") }, { id -> awakeCommand("@close-session:$id") }, { id -> deleteDialog = state.sessions.firstOrNull { it.id == id } }, { query -> awakeCommand("Найди разговор про $query") })
                                "media" -> MediaLibrary(state, { viewing = it }, { video -> railAction(if (video) "video" else "photo") })
                                else -> Conversation(state, ::awakeCommand)
                            }
                        }
                        if (viewing == null && page == "dialog") {
                            if (typing) Composer(state, prefs, { typing = false }, ::awakeCommand) else ActionRail(state, ::railAction, hintsEnabled = !navigationOpen)
                        }
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (page == "dialog" && !typing) 138.dp else 16.dp))
                if (viewing == null) NavigationHandle(openNavigation, Modifier.align(Alignment.CenterEnd))
            }
        }
        deleteDialog?.let { item -> AlertDialog(onDismissRequest = { deleteDialog = null }, title = { Text("Удалить диалог?") }, text = { Text("«${item.title}»\n\nПереписка будет удалена. Фото и видео останутся в медиа.") }, confirmButton = { TextButton(onClick = { deleteDialog = null; awakeCommand("@delete-session:${item.id}") }) { Text("Продолжить") } }, dismissButton = { TextButton(onClick = { deleteDialog = null }) { Text("Отмена") } }) }
        if (showSettings) SettingsDialog()
        setting?.let { key -> if (key in listOf("recognition", "server")) FocusedSettings(key) else SettingSheet(key, state) }
    }

    @Composable private fun DevicesScreen(state: BobState) {
        var picking by remember { mutableStateOf<String?>(null) }
        val editable = !state.running || state.activity == InteractionActivity.IDLE
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
            SectionTitle("Камеры")
            if (cameras.isEmpty()) Text("Подключите камеру или разрешите доступ к камерам телефона.", style = MaterialTheme.typography.bodyMedium)
            cameras.forEach { (id, label) -> SettingRow(if (id.startsWith("usb:")) R.drawable.ui_video else R.drawable.ui_phone, label, if (id.startsWith("usb:")) "USB · Подключена" else "Доступна", { picking = "photo" }) }
            Spacer(Modifier.height(24.dp))
            SettingRow(R.drawable.ui_photo, "Источник фото", sourceLabel(selected), { picking = "photo" }, editable)
            SettingRow(R.drawable.ui_video, "Источник видео", sourceLabel(selectedVideo), { picking = "video" }, editable)
            if (!editable) Text("Дождитесь завершения текущего действия, затем измените источники.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { requestCameras() }) { Text("Найти камеры") }
            if (selected.startsWith("usb:") || selectedVideo.startsWith("usb:")) TextButton(onClick = { if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) requestCameras() else runCatching { listOf(selected, selectedVideo).filter { it.startsWith("usb:") }.distinct().forEach { UsbCameraSource.requestPermission(this@MainActivity, it) } }.onFailure { BobRuntime.status(it.message ?: "USB-камера недоступна") } }) { Text("Доступ к USB-камере") }
            Spacer(Modifier.height(32.dp)); SectionTitle("Диагностика")
            SettingRow(R.drawable.ui_obd, "OBD-II", "Подключение пока недоступно", { setting = "obd" })
            Text("Запись экрана недоступна. Звук видео — с микрофона телефона.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp))
        }
        picking?.let { target ->
            var chosen by remember(target) { mutableStateOf(if (target == "photo") selected else selectedVideo) }
            val choices = if (target == "photo") listOf("screen" to "Экран") + cameras + headsets else listOf("" to "Отключено") + cameras
            AlertDialog(onDismissRequest = { picking = null }, title = { Text(if (target == "photo") "Источник фото" else "Источник видео") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    choices.forEach { (id, label) -> Row(Modifier.fillMaxWidth().selectable(chosen == id, enabled = editable, role = Role.RadioButton, onClick = { chosen = id }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(chosen == id, null); Text(label) } }
                    if (target == "video") Text("Экран — видео недоступно", style = MaterialTheme.typography.bodySmall)
                }
            }, confirmButton = { TextButton(onClick = { saveCaptureSources(if (target == "photo") chosen else selected, if (target == "video") chosen else selectedVideo); picking = null }, enabled = editable && (target == "video" || chosen.isNotEmpty())) { Text("Сохранить источники") } }, dismissButton = { TextButton(onClick = { picking = null }) { Text("Отмена") } })
        }
    }

    @Composable private fun MediaDetails(item: LibraryDatabase.Media, state: BobState) {
        var more by remember { mutableStateOf(false) }; var action by remember { mutableStateOf<String?>(null) }
        var label by remember(item.id, item.label) { mutableStateOf(item.label) };var play by remember(item.id) { mutableStateOf(false) }
        val usable = state.running && state.mode == ListeningMode.AWAKE && state.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)
        val stagedTarget = state.sessions.firstOrNull { it.id == item.stagedSession }
        val target = state.sessions.firstOrNull { it.id == state.selectedDialog && !it.closed && !it.configuration }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF121B27))) {
                if (play && item.type == "video") androidx.compose.ui.viewinterop.AndroidView(factory = { context -> android.widget.VideoView(context).apply { setVideoPath(item.path); setMediaController(android.widget.MediaController(context).also { it.setAnchorView(this) }); setOnPreparedListener { start() } } }, onRelease = { it.stopPlayback() }, modifier = Modifier.fillMaxSize())
                else { MediaThumbnail(item, Modifier.fillMaxSize(), true); if (item.type == "video") FilledIconButton(onClick = { play = true }, modifier = Modifier.align(Alignment.Center).size(64.dp)) { BobIcon(R.drawable.ui_play, "Воспроизвести видео") } }
            }
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(item.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Box { BobIconButton(R.drawable.ui_more, "Действия с файлом", { more = true }); DropdownMenu(more, { more = false }) { listOf("rename" to "Переименовать", "send" to "Отправить Бобу…", "delete" to "Удалить…").forEach { (id, title) -> DropdownMenuItem({ Text(title) }, { more = false; action = id }, enabled = usable) } } }
                }
                Text((if (item.type == "video") "Видео · ${durationLabel(item.durationMs)}" else "Фото") + " · ${sourceLabel(item.source)} · ${dateLabel(item.created)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (item.staged) "Прикреплено к «${stagedTarget?.title ?: "сохранённому диалогу"}»" else target?.let { "В диалог «${it.title}»" } ?: "Сначала выберите диалог", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 20.dp))
            }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                Button(onClick = { if (target == null && !item.staged) action = "pick" else awakeCommand("@stage:${item.id}") }, enabled = usable, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { BobIcon(R.drawable.ui_attach); Spacer(Modifier.width(12.dp)); Text(if (item.staged) "Открепить от диалога" else "Прикрепить к диалогу") }
                Text("Прикрепление не отправляет файл", style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (action == "rename") AlertDialog(onDismissRequest = { action = null }, title = { Text("Переименовать") }, text = { OutlinedTextField(label, { label = it.take(160) }, label = { Text("Название") }) }, confirmButton = { TextButton(enabled = usable && label.isNotBlank(), onClick = { awakeCommand("@rename:${item.id}:${label.trim()}"); action = null }) { Text("Сохранить") } }, dismissButton = { TextButton(onClick = { action = null }) { Text("Отмена") } })
        if (action == "delete") AlertDialog(onDismissRequest = { action = null }, title = { Text("Удалить файл?") }, text = { Text("«${item.label}»\n${dateLabel(item.created)}\n\nФайл будет удалён с телефона.") }, confirmButton = { TextButton(enabled = usable, onClick = { action = null; viewing = null; awakeCommand("@delete:${item.id}") }) { Text("Продолжить") } }, dismissButton = { TextButton(onClick = { action = null }) { Text("Отмена") } })
        if (action == "pick" || action == "send" && target == null) AlertDialog(onDismissRequest = { action = null }, title = { Text("Выберите диалог") }, text = { Text("Откройте или создайте диалог перед прикреплением и отправкой.") }, confirmButton = { TextButton(onClick = { action = null; navigate("sessions") }) { Text("Диалоги") } }, dismissButton = { TextButton(onClick = { action = null }) { Text("Отмена") } })
        if (action == "send" && target != null) AlertDialog(onDismissRequest = { action = null }, title = { Text("Отправить на анализ?") }, text = { Text("«${item.label}»\nВ диалог «${target.title}».\n\n" + if (item.type == "video") "Боб получит отдельные кадры и расшифровку звука." else "Фото будет отправлено Бобу.") }, confirmButton = { TextButton(enabled = usable, onClick = { action = null; navigate("dialog"); awakeCommand("@send:${item.id}:${target.id}") }) { Text("Отправить") } }, dismissButton = { TextButton(onClick = { action = null }) { Text("Отмена") } })
    }

    private fun sourceLabel(id: String): String = when {
        id.isEmpty() -> "Отключено"
        id == "screen" -> "Экран"
        else -> (cameras + headsets).firstOrNull { it.first == id }?.second
            ?: if (id.startsWith("usb:")) "USB-камера (${id.removePrefix("usb:")})" else if (id.startsWith("headset:")) "Гарнитура E12 (${id.removePrefix("headset:")})" else "Камера ${id.removePrefix("camera:")}"
    }
    private fun requestCameras() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionPending = true; permissions.launch(arrayOf(Manifest.permission.CAMERA))
        } else listCameras()
    }
    private fun saveCaptureSources(photo: String, video: String) {
        if (BobRuntime.state.value.running) {
            startService(Intent(this, BobService::class.java).setAction(BobService.CAPTURE_SOURCES)
                .putExtra(BobService.PHOTO_SOURCE, photo).putExtra(BobService.VIDEO_SOURCE, video))
        } else {
            prefs.setCaptureSources(photo, video)
            selected = photo; selectedVideo = video
            BobRuntime.state.update { it.copy(photoSource = photo, videoSource = video, status = "Источники фото и видео сохранены") }
        }
    }
    @Composable private fun FocusedSettings(kind: String) { SettingsDialog(kind) }
    @Composable private fun SettingSheet(key: String, state: BobState) {
        var voiceProvider by remember { mutableStateOf(prefs.voiceProvider) }
        var liveAvailable by remember { mutableStateOf<Boolean?>(null) }
        var liveStatus by remember { mutableStateOf("Проверяю доступ к AI-сервису…") }
        LaunchedEffect(key) {
            if (key == "tts") {
                val client = BackendClient(prefs)
                try {
                    liveAvailable = JSONObject(client.json("/v1/voice")).getJSONObject("gemini_live").getBoolean("available")
                    liveStatus = if (liveAvailable == true) "AI-сервис настроен на сервере" else "AI-сервис не настроен. Обратитесь к администратору сервера"
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    liveStatus = e.russianMessage("Не удалось проверить AI-сервис. Проверьте подключение к серверу")
                } finally { client.close() }
            }
        }
        var rate by remember { mutableFloatStateOf(prefs.ttsRate) }
        var seconds by remember { mutableIntStateOf(prefs.recordingSeconds) }
        var mib by remember { mutableIntStateOf(prefs.recordingMiB) }
        val title = when(key) { "tts" -> "Голос Боба"; "limits" -> "Ограничения видео"; "obd" -> "OBD-II"; else -> "Добавить устройство" }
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
                            Text("AI-сервис распознаёт речь, готовит ответ и говорит. Аудио отправляется через сервер. Использование платное; требуется интернет.")
                            Text(liveStatus, color = if (liveAvailable == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Пробуждение и команды устройства работают на телефоне.", style = MaterialTheme.typography.bodySmall)
                        } else {
                        Text("Русский · Системный голос Android")
                        Text("Скорость речи: ${"%.1f".format(rate)}×")
                        Slider(value=rate,onValueChange={rate=it},valueRange=0.5f..2f,steps=14)
                        TextButton(onClick={runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }.onFailure { BobRuntime.status("Откройте настройки синтеза речи Android") }}){Text("Голос в настройках Android")}
                        }
                        if(state.running)Text("Боб остановится перед применением.",style=MaterialTheme.typography.bodySmall)
                    }
                    "limits" -> {
                        Text("Запись остановится при достижении любого ограничения.")
                        Text("Длительность: $seconds секунд")
                        Slider(seconds.toFloat(),{seconds=it.toInt()},valueRange=5f..120f,steps=114)
                        Text("Размер файла: $mib МБ")
                        Slider(mib.toFloat(),{mib=it.toInt()},valueRange=5f..200f,steps=194)
                        if(state.activity!=InteractionActivity.IDLE)Text("Дождитесь завершения текущего действия.",style=MaterialTheme.typography.bodySmall)
                    }
                    "obd" -> Text("Подключение диагностических адаптеров пока недоступно. Поддерживаемые модели и способы подключения ещё не определены.")
                    else -> {
                        SettingRow(R.drawable.ui_video,"Подключить камеру","USB или камера телефона",{setting=null;requestCameras()})
                        SettingRow(R.drawable.ui_obd,"Подключить OBD-II","Пока недоступно",{setting="obd"})
                    }
                }
            }
        },confirmButton={
            TextButton(enabled=(key!="limits"||state.activity==InteractionActivity.IDLE)&&(key!="tts"||state.activity !in setOf(InteractionActivity.RECORDING,InteractionActivity.FINALIZING))&&(key!="tts"||voiceProvider!=VoiceProvider.GEMINI_LIVE||liveAvailable==true),onClick={
                if (key == "tts" && BobRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TextButton
                when(key) { "tts"->{if(state.running)stop();prefs.ttsRate=rate;prefs.voiceProvider=voiceProvider};"limits"->{prefs.recordingSeconds=seconds;prefs.recordingMiB=mib} }
                settingsRevision++;setting=null
            }){Text(if(key in listOf("tts","limits"))if(key=="tts"&&state.running)"Остановить и применить" else "Применить" else "Закрыть")}
        },dismissButton={if(key in listOf("tts","limits"))TextButton(onClick={setting=null}){Text("Отмена")}})
    }

    @Composable private fun SettingsDialog(kind: String? = null) {
        val liveState by BobRuntime.state.collectAsStateWithLifecycle()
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
                androidAvailability = AndroidSpeechAvailability(false, false, e.russianMessage("Служба Android недоступна. Выберите Vosk или OpenAI"))
            }
        }
        fun checkAndroid(download: Boolean) {
            dialogScope.launch {
                androidBusy = true
                try {
                    if (download) {
                        androidStatus = "Загрузка русского языка Android…"
                        val finished = AndroidSpeechTranscriber.downloadRussian(this@MainActivity) { androidStatus = "Загрузка русского языка Android: $it%" }
                        androidStatus = if (finished) "Русский язык Android загружен" else "Загрузка запланирована. Подключитесь к интернету и повторите проверку"
                    }
                    androidAvailability = AndroidSpeechTranscriber.availability(this@MainActivity)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    androidStatus = e.russianMessage("Не удалось проверить или загрузить русский язык Android. Повторите попытку")
                } finally { androidBusy = false }
            }
        }
        var error by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showSettings = false; setting = null }, title = { Text(if (kind == "server") "Сервер" else if (kind == "recognition") "Распознавание речи" else "Настройки Боба") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (kind != "server") {
                Text("Распознавание речи", style = MaterialTheme.typography.titleMedium)
                TranscriptionEngine.entries.forEach { engine ->
                    val enabled = engine != TranscriptionEngine.ANDROID || androidAvailability?.let { it.ready || it.canDownload } == true
                    Row(Modifier.fillMaxWidth().selectable(selected = transcriptionEngine == engine, enabled = enabled, role = Role.RadioButton, onClick = { transcriptionEngine = engine }), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = transcriptionEngine == engine, enabled = enabled, onClick = null)
                        Text(engine.label)
                    }
                    if (engine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) Text(androidAvailability?.message ?: "Проверяю доступность Android…", style = MaterialTheme.typography.bodySmall)
                }
                if (transcriptionEngine == TranscriptionEngine.ANDROID) {
                    if (androidAvailability?.canDownload == true) OutlinedButton(enabled = !androidBusy, onClick = { checkAndroid(true) }) { Text("Загрузить русский язык Android") }
                    TextButton(enabled = !androidBusy, onClick = { checkAndroid(false) }) { Text("Проверить Android") }
                    if (androidStatus.isNotBlank()) Text(androidStatus)
                }
                Text(when (transcriptionEngine) {
                    TranscriptionEngine.VOSK -> "Аудио остаётся на телефоне. Вопрос и снимок отправляются на сервер для ответа. Названия деталей могут распознаваться неточно."
                    TranscriptionEngine.ANDROID -> "Встроенное офлайн-распознавание Android. Аудио остаётся на устройстве; вопрос и снимок отправляются на сервер для ответа."
                    TranscriptionEngine.OPENAI -> "Аудиовопрос отправляется в OpenAI через сервер. Это платное распознавание; ключ остаётся на сервере."
                })
                }
                if (kind != "recognition") {
                Text("Укажите HTTPS-адрес сервера и токен. Для публичного HTTPS-адреса Tailscale на телефоне не нужен. Для частного HTTP-адреса 100.x.x.x подключите Tailscale. Ключи AI остаются на сервере.")
                OutlinedTextField(url, { url = it }, label = { Text("Адрес сервера (HTTPS)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, label = { Text("Токен доступа") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
                if (liveState.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) Text("Сначала завершите и сохраните видео.", style = MaterialTheme.typography.bodySmall)
                else if (liveState.running) Text("Боб остановится перед применением.", style = MaterialTheme.typography.bodySmall)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { TextButton(enabled = liveState.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING), onClick = {
            if (BobRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)) return@TextButton
            val parsed = ServerAddress.normalize(url)
            if (kind != "server" && transcriptionEngine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) error = androidAvailability?.message ?: "Дождитесь проверки русского языка Android"
            else if (kind != "recognition" && parsed == null) error = "Используйте HTTPS или HTTP-адрес Tailscale (100.64–127.x.x), без параметров, фрагмента и пароля"
            else if (kind != "recognition" && token.trim().length < 32) error = "Токен должен содержать не менее 32 символов"
            else {
                if (BobRuntime.state.value.running) stop()
                if (kind != "recognition") { prefs.serverUrl = requireNotNull(parsed); prefs.token = token }
                if (kind != "server") prefs.transcriptionEngine = transcriptionEngine
                showSettings = false; setting = null; settingsRevision++
                if (kind == "server" || kind == null) {
                    LocalLibrary(this@MainActivity, prefs).use { library ->
                        val selectedId = prefs.selectedDialog?.takeIf { library.index.session(it) != null }
                        BobRuntime.state.update { it.copy(sessions = library.index.sessions(), media = library.index.media(), selectedDialog = selectedId, history = selectedId?.let { id -> library.index.messages(id) }.orEmpty(), answer = "", transcript = "", attachments = emptyList()) }
                    }
                }
            }
        }) { Text(if (liveState.running) "Остановить и сохранить" else "Сохранить") } }, dismissButton = { TextButton(onClick = { showSettings = false; setting = null }) { Text("Отмена") } })
    }
}
