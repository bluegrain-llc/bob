package dev.bob.assistant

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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class MainActivity : ComponentActivity() {
    private lateinit var prefs: BobPreferences
    private var cameras by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var selected by mutableStateOf("")
    private var showSettings by mutableStateOf(false)
    private var sourcePicker by mutableStateOf(false)
    private var cameraPermissionPending = false
    private var initialLaunch = true
    private var page by mutableStateOf("dialog")
    private var viewing by mutableStateOf<LibraryDatabase.Media?>(null)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (cameraPermissionPending) { cameraPermissionPending = false; listCameras(); BobRuntime.state.update { it.copy(needsCameraPermission = false) } }
        else if (hasRequiredPermissions()) startChosen()
        else BobRuntime.status("Разрешите микрофон и выбранную камеру в настройках Android, затем нажмите «Продолжить»")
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
        volumeControlStream = BobSpeechAudio.volumeStream
        prefs = BobPreferences(this)
        selected = prefs.source
        sourcePicker = selected.isEmpty()
        showSettings = prefs.serverUrl.isBlank() || prefs.token.isBlank()
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF5EEAD4))) { Surface(Modifier.fillMaxSize()) { BobScreen() } } }
        listCameras()
    }
    override fun onResume() {
        super.onResume()
        selected = prefs.source
        // Rotation and background/foreground transitions attach to the same running service.
        if (initialLaunch) {
            initialLaunch = false
            val state = BobRuntime.state.value
            if (!state.running && selected.isNotEmpty() && !showSettings && !state.needsResume) requestStart()
        }
    }
    private fun hasRequiredPermissions(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun requestStart() {
        if (prefs.serverUrl.isBlank() || prefs.token.isBlank()) { showSettings = true; return }
        prefs.wanted = true
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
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
        prefs.wanted = false
        stopService(Intent(this, BobService::class.java))
        BobRuntime.state.update { it.copy(running = false, needsResume = true, status = "Боб остановлен") }
    }
    private fun choose(source: String) { selected = source; prefs.source = source; sourcePicker = false; requestStart() }
    private fun listCameras() {
        lifecycleScope.launch {
            try { cameras = CameraSource.cameras(this@MainActivity) }
            catch (_: Exception) { BobRuntime.status("Не удалось получить список камер. Подключите камеру и повторите") }
        }
    }
    @Composable private fun BobScreen() {
        val state by BobRuntime.state.collectAsStateWithLifecycle()
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Боб", style = MaterialTheme.typography.headlineLarge)
            if (state.running) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { page = "dialog" }) { Text("Разговор") }
                    TextButton(onClick = { page = "sessions" }) { Text("Диалоги") }
                    TextButton(onClick = { page = "media" }) { Text("Медиа") }
                }
                Text(if (state.mode == ListeningMode.ASLEEP) "Спит" else "Слушает", style = MaterialTheme.typography.titleLarge)
                state.sessions.firstOrNull { it.id == state.selectedDialog }?.let { Text("Диалог: ${it.title}") }
                if (state.activity == InteractionActivity.RECORDING || state.activity == InteractionActivity.FINALIZING) Text(if (state.activity == InteractionActivity.RECORDING) "● Запись видео со звуком" else "Очистка видео…")
                if (state.attachments.isNotEmpty()) Text("Вложения: " + state.attachments.joinToString())
                if (state.mode == ListeningMode.ASLEEP) OutlinedButton(onClick = { command("Боб, проснись") }) { Text("Разбудить") }
                else OutlinedButton(onClick = { command("Боб, спи") }) { Text("Усыпить") }
            }
            Text(state.status, style = MaterialTheme.typography.titleMedium)
            if (state.pendingConfirmation) Button(onClick = { command("Подтверждаю удаление") }) { Text("Подтвердить удаление") }
            if (sourcePicker) {
                Text("Что будет видеть Боб?")
                Button(onClick = { choose("screen") }, modifier = Modifier.fillMaxWidth()) { Text("Экран") }
                cameras.forEach { (id, label) -> OutlinedButton(onClick = { choose(id) }, modifier = Modifier.fillMaxWidth()) { Text(label) } }
                if (cameras.isEmpty()) Text("Для поиска камер разрешите доступ. Поддерживаются камеры, доступные через Android CameraX.")
                OutlinedButton(onClick = {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        cameraPermissionPending = true; permissions.launch(arrayOf(Manifest.permission.CAMERA))
                    } else listCameras()
                }) { Text("Найти камеры") }
            } else {
                Text("Источник: " + if (prefs.source == "screen") "экран" else cameras.firstOrNull { it.first == prefs.source }?.second.orEmpty().ifEmpty { "камера ${prefs.source.substringAfter(':')}" })
                state.preview?.let { Image(it.asImageBitmap(), "Изображение выбранной камеры", Modifier.fillMaxWidth().heightIn(max = 280.dp)) }
                Text("Скажите «Боб, проснись», затем говорите без обращения. «Боб, спи» завершает общение. Для ответа о том, что вы показываете, Боб может сделать и отправить модели свежее фото. Видео сохраняется на телефоне; его отправка — отдельная команда.")
                if (state.needsCameraPermission && state.running) OutlinedButton(onClick = { cameraPermissionPending = true; permissions.launch(arrayOf(Manifest.permission.CAMERA)) }) { Text("Доступ к камере") }
                if (state.needsScreenConsent && state.running) OutlinedButton(onClick = { requestScreenConsent() }) { Text("Доступ к экрану") }
                when (page) {
                    "sessions" -> {
                        var query by remember { mutableStateOf("") }
                        OutlinedTextField(query, { query = it }, label = { Text("Поиск диалогов") })
                        TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("Найди разговор про $query") }) { Text("Найти") }
                        Button(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("Начни новый диалог") }) { Text("Новый диалог") }
                        state.sessions.filter { !it.configuration }.forEach { item ->
                            Column {
                                Text(item.title + " · " + java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.created)) + if (item.closed) " · закрыт" else "")
                                TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("@select:${item.id}") }) { Text("Открыть") }
                            }
                        }
                        TextButton(enabled = state.mode == ListeningMode.AWAKE && state.selectedDialog != null, onClick = { command("Заверши этот диалог") }) { Text("Завершить текущий") }
                        TextButton(enabled = state.mode == ListeningMode.AWAKE && state.selectedDialog != null, onClick = { command("Удали текущий диалог") }) { Text("Удалить текущий…") }
                    }
                    "media" -> {
                        Row {
                            TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("Боб, сделай фото") }) { Text("Фото") }
                            TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command(if (state.activity == InteractionActivity.RECORDING) "Боб, останови запись" else "Боб, начни запись видео") }) { Text(if (state.activity == InteractionActivity.RECORDING) "Закончить запись" else "Видео") }
                        }
                        state.media.forEach { item ->
                            Text(item.label + " · " + java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.created)) + if (item.type == "video") " · ${item.durationMs / 1000} с" else "")
                            var label by remember(item.id) { mutableStateOf(item.label) }
                            OutlinedTextField(label, { label = it }, label = { Text("Подпись") })
                            TextButton(enabled = state.mode == ListeningMode.AWAKE && label.isNotBlank(), onClick = { command("@rename:${item.id}:$label") }) { Text("Переименовать") }
                            Row {
                                TextButton(onClick = { viewing = item }) { Text("Открыть") }
                                TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("@stage:${item.id}") }) { Text(if (item.staged) "Открепить" else "Прикрепить") }
                                TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("@delete:${item.id}") }) { Text("Удалить…") }
                            }
                        }
                    }
                    else -> {
                        state.history.forEach { message ->
                            Text((if (message.role == "assistant") "Боб: " else "Вы: ") + message.text)
                            if (message.status in listOf("draft", "interrupted")) {
                                Text("Черновик сохранён")
                                TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("@retry:${message.id}") }) { Text("Отправить черновик") }
                            }
                        }
                        var text by remember(state.selectedDialog) { mutableStateOf(prefs.draft(state.selectedDialog)) }
                        OutlinedTextField(text, { text = it; prefs.draft(state.selectedDialog, it) }, label = { Text("Вопрос или команда") }, modifier = Modifier.fillMaxWidth())
                        Button(enabled = state.mode == ListeningMode.AWAKE && text.isNotBlank() && state.activity in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING), onClick = { command(text); text = ""; prefs.draft(state.selectedDialog, "") }) { Text("Отправить") }
                        TextButton(enabled = state.mode == ListeningMode.AWAKE, onClick = { command("Боб, настройка") }) { Text("Настройка голосом") }
                    }
                }
                Text("Распознавание: ${prefs.transcriptionEngine.statusLabel}")
                if (state.transcript.isNotEmpty()) { Text("Вы сказали", style = MaterialTheme.typography.labelLarge); Text(state.transcript) }
                if (state.answer.isNotEmpty()) { Text("Ответ Боба", style = MaterialTheme.typography.labelLarge); Text(state.answer) }
                if (state.running) {
                    Text("Микрофон", style = MaterialTheme.typography.labelSmall)
                    LinearProgressIndicator(progress = { state.audioLevel }, modifier = Modifier.fillMaxWidth())
                }
                if (state.voiceMissing) {
                    Text("Android → Настройки → Синтез речи → Установить голосовые данные → Русский (Россия). После установки нажмите «Продолжить».")
                    OutlinedButton(onClick = {
                        runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }.onFailure {
                            runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }.onFailure { BobRuntime.status("Откройте настройки синтеза речи Android вручную") }
                        }
                    }) { Text("Установить русский голос") }
                }
                if (!state.running) TextButton(onClick = { sourcePicker = true; listCameras() }) { Text("Изменить источник") }
            }
            if (!state.running) TextButton(onClick = { showSettings = true }) { Text("Настройки") }
        }
        if (!sourcePicker && selected.isNotEmpty()) {
            Button(onClick = { if (state.running) stop() else requestStart() }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(if (state.running) "Остановить" else "Продолжить")
            }
        }
        }
        viewing?.let { item ->
            AlertDialog(onDismissRequest = { viewing = null }, title = { Text(item.label) }, text = {
                if (item.type == "photo") {
                    val bitmap = remember(item.path) { android.graphics.BitmapFactory.decodeFile(item.path) }
                    bitmap?.let { Image(it.asImageBitmap(), item.label, Modifier.fillMaxWidth()) }
                } else {
                    androidx.compose.ui.viewinterop.AndroidView(factory = { context -> android.widget.VideoView(context).apply {
                        setVideoPath(item.path)
                        setMediaController(android.widget.MediaController(context).also { it.setAnchorView(this) })
                        setOnPreparedListener { start() }
                    } }, modifier = Modifier.fillMaxWidth().height(280.dp), onRelease = { it.stopPlayback() })
                }
            }, confirmButton = { TextButton(onClick = { viewing = null }) { Text("Закрыть") } })
        }
        if (showSettings) SettingsDialog()
    }
    @Composable private fun SettingsDialog() {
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
        AlertDialog(onDismissRequest = { showSettings = false }, title = { Text("Настройки Боба") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Text("Подключите телефон к Tailscale. Укажите адрес Linux-сервера и общий токен. Ключ OpenAI остаётся на сервере.")
                OutlinedTextField(url, { url = it }, label = { Text("Адрес: http://100.x.x.x:18787") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, label = { Text("Токен доступа") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { TextButton(onClick = {
            val parsed = url.trim().toHttpUrlOrNull()
            val isTailnet = parsed?.host?.let { host ->
                val pieces = host.split('.').mapNotNull { it.toIntOrNull() }
                pieces.size == 4 && pieces[0] == 100 && pieces[1] in 64..127 && pieces.all { it in 0..255 }
            } == true
            val local = parsed?.host in listOf("127.0.0.1", "localhost", "::1")
            if (transcriptionEngine == TranscriptionEngine.ANDROID && androidAvailability?.ready != true) error = androidAvailability?.message ?: "Дождитесь проверки русского языка Android"
            else if (parsed == null || parsed.encodedPath != "/" || parsed.query != null || parsed.fragment != null || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || (parsed.scheme != "https" && !isTailnet && !local)) error = "Используйте HTTPS или HTTP-адрес Tailscale (100.64–127.x.x) без пути и пароля"
            else if (token.trim().length < 32) error = "Токен должен содержать не менее 32 символов"
            else {
                prefs.serverUrl = url; prefs.token = token; prefs.transcriptionEngine = transcriptionEngine; showSettings = false
                if (selected.isNotEmpty() && prefs.wanted) requestStart()
            }
        }) { Text("Сохранить") } }, dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Отмена") } })
    }
}
