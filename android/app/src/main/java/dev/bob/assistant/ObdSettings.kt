package dev.bob.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Collection and upload are separate explicit actions in existing device settings. */
@Composable internal fun ObdSettings(prefs: BobPreferences, dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val store = remember(account) { ObdCaptureStore(context, account) }
    var host by rememberSaveable { mutableStateOf(prefs.obdHost) }
    var port by rememberSaveable { mutableStateOf(prefs.obdPort.toString()) }
    var dataset by rememberSaveable { mutableStateOf(prefs.obdDataset) }
    var year by rememberSaveable { mutableStateOf(prefs.obdYear.toString()) }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<JSONObject?>(null) }
    var status by remember { mutableStateOf("Подключите телефон к Wi-Fi адаптера и укажите его адрес.") }
    var error by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(store) {
        try { pending = withContext(Dispatchers.IO) { store.load() } }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); error = true; status = "Локальная запись повреждена. Создайте новую запись." }
        finally { loaded = true }
    }
    fun close() { job?.cancel(); dismiss() }
    AlertDialog(onDismissRequest = ::close, title = { Text("OBD-II по Wi-Fi") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Разовая запись стандартных данных двигателя. Bluetooth и дополнительные блоки пока не подключены.")
            OutlinedTextField(host, { host = it.take(15) }, label = { Text("IPv4-адрес адаптера") }, enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(port, { port = it.take(5) }, label = { Text("Порт TCP") }, enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Box {
                OutlinedButton(onClick = { menu = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(dataset) }
                DropdownMenu(menu, { menu = false }) { ObdCaptureStore.datasets.forEach { name ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { dataset = name; menu = false })
                } }
            }
            OutlinedTextField(year, { year = it.take(4) }, label = { Text("Модельный год (2000–2026)") }, enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Text("Модель и год — ваши сведения. Доступность каждого параметра зависит от автомобиля и адаптера.", style = MaterialTheme.typography.bodySmall)
            Button(enabled = loaded && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                val selectedPort = port.toIntOrNull()
                val selectedYear = year.toIntOrNull()
                if (selectedPort == null || selectedPort !in 1..65535 || selectedYear == null || selectedYear !in 2000..2026 ||
                    !Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(host) || host.split('.').any { it.toIntOrNull() !in 0..255 }) {
                    error = true; status = "Проверьте IPv4-адрес, порт 1–65535 и модельный год."; return@Button
                }
                prefs.obdHost = host; prefs.obdPort = selectedPort; prefs.obdDataset = dataset; prefs.obdYear = selectedYear
                busy = true; error = false; status = "Подключение к адаптеру…"
                job = scope.launch {
                    try {
                        val read = ObdReader.snapshot(host, selectedPort) { count -> scope.launch { status = "Получено ответов: $count" } }
                        pending = withContext(Dispatchers.IO) { store.save(dataset, selectedYear, read) }
                        status = if (read.interrupted) "Связь прервалась. Полученные ответы сохранены на телефоне." else "Запись сохранена на телефоне. Можно отправить её Бобу."
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive(); error = true; status = e.russianMessage("Не удалось прочитать адаптер. Проверьте Wi-Fi, адрес и питание.")
                    } finally { busy = false }
                }
            }) { Text("Считать и сохранить") }
            if (pending != null) {
                Text(pending!!.getJSONObject("vehicle").let { "Последняя запись: ${it.getString("dataset")} · ${it.getInt("year")} · ${pending!!.getJSONArray("events").length()} ответов" }, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !busy && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    busy = true; error = false; status = "Отправка сохранённой записи…"
                    job = scope.launch {
                        val client = BackendClient(prefs)
                        try {
                            check(prefs.accountKey == account) { "Аккаунт изменился. Откройте OBD-II заново." }
                            val receipt = JSONObject(client.json("/v1/diagnostics/captures", pending))
                            status = "Запись доступна Бобу для разбора. ID: ${receipt.getString("capture_id")}. Локальная копия сохранена."
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive(); error = true; status = e.russianMessage("Отправка не удалась. Верните интернет и повторите. Запись сохранена на телефоне.")
                        } finally { client.close(); busy = false }
                    }
                }) { Text("Отправить запись Бобу") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }, confirmButton = { TextButton(onClick = ::close, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (busy) "Отменить и закрыть" else "Закрыть") } })
}
