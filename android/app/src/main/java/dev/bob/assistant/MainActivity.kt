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
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (cameraPermissionPending) { cameraPermissionPending = false; listCameras() }
        else if (hasRequiredPermissions()) startChosen()
        else BobRuntime.status("Разрешите микрофон и выбранную камеру в настройках Android, затем нажмите «Продолжить»")
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) launchBob(result.data)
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
        // Rotation and background/foreground transitions attach to the same running service.
        if (initialLaunch) {
            initialLaunch = false
            val state = BobRuntime.state.value
            if (!state.running && selected.isNotEmpty() && prefs.wanted && !showSettings && !state.needsResume) {
                if (selected == "screen") {
                    BobRuntime.state.update { it.copy(needsResume = true, status = "Нажмите «Продолжить», чтобы возобновить трансляцию экрана") }
                } else requestStart()
            }
        }
    }
    private fun hasRequiredPermissions(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        (selected == "screen" || ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    private fun requestStart() {
        if (prefs.serverUrl.isBlank() || prefs.token.isBlank()) { showSettings = true; return }
        prefs.wanted = true
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (selected.startsWith("camera:")) needed += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        val missing = needed.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray()) else startChosen()
    }
    private fun startChosen() {
        if (BobRuntime.state.value.running || selected.isEmpty()) return
        if (selected == "screen") {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val consent = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent()
            projection.launch(consent)
        } else launchBob(null)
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
            Text(state.status, style = MaterialTheme.typography.titleMedium)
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
                Text("Источник: " + if (selected == "screen") "экран" else cameras.firstOrNull { it.first == selected }?.second.orEmpty().ifEmpty { "камера ${selected.substringAfter(':')}" })
                state.preview?.let { Image(it.asImageBitmap(), "Изображение выбранной камеры", Modifier.fillMaxWidth().heightIn(max = 280.dp)) }
                Text("Скажите «Боб, смотри» или «Боб, посмотри» и сразу задайте вопрос.")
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
