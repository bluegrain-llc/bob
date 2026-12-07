package com.bluegrain.garageaid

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
@Composable internal fun ObdSettings(prefs: GarageAidPreferences, dismiss: () -> Unit) {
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
    var status by remember { mutableStateOf("Connect your phone to the adapter Wi-Fi and enter its address.") }
    var error by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(store) {
        try { pending = withContext(Dispatchers.IO) { store.load() } }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); error = true; status = "The local capture is corrupt. Create a new capture." }
        finally { loaded = true }
    }
    fun close() { job?.cancel(); dismiss() }
    AlertDialog(onDismissRequest = ::close, title = { Text("OBD-II over Wi-Fi") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Capture a standard engine snapshot. Bluetooth and other modules are not supported yet.")
            OutlinedTextField(host, { host = it.take(15) }, label = { Text("Adapter IPv4 address") }, enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(port, { port = it.take(5) }, label = { Text("TCP port") }, enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Box {
                OutlinedButton(onClick = { menu = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(dataset) }
                DropdownMenu(menu, { menu = false }) { ObdCaptureStore.datasets.forEach { name ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { dataset = name; menu = false })
                } }
            }
            OutlinedTextField(year, { year = it.take(4) }, label = { Text("Model year (2000–2026)") }, enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Text("Model and year are supplied by you. Parameter availability depends on the vehicle and adapter.", style = MaterialTheme.typography.bodySmall)
            Button(enabled = loaded && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                val selectedPort = port.toIntOrNull()
                val selectedYear = year.toIntOrNull()
                if (selectedPort == null || selectedPort !in 1..65535 || selectedYear == null || selectedYear !in 2000..2026 ||
                    !Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(host) || host.split('.').any { it.toIntOrNull() !in 0..255 }) {
                    error = true; status = "Check the IPv4 address, port (1–65535), and model year."; return@Button
                }
                prefs.obdHost = host; prefs.obdPort = selectedPort; prefs.obdDataset = dataset; prefs.obdYear = selectedYear
                busy = true; error = false; status = "Connecting to the adapter…"
                job = scope.launch {
                    try {
                        val read = ObdReader.snapshot(host, selectedPort) { count -> scope.launch { status = "Responses received: $count" } }
                        pending = withContext(Dispatchers.IO) { store.save(dataset, selectedYear, read) }
                        status = if (read.interrupted) "Connection interrupted. Received responses are saved on your phone." else "Capture saved on your phone. You can send it to GarageAid."
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not read the adapter. Check Wi-Fi, its address, and power.")
                    } finally { busy = false }
                }
            }) { Text("Read and save") }
            if (pending != null) {
                Text(pending!!.getJSONObject("vehicle").let { "Latest capture: ${it.getString("dataset")} · ${it.getInt("year")} · ${pending!!.getJSONArray("events").length()} responses" }, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !busy && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    busy = true; error = false; status = "Sending the saved capture…"
                    job = scope.launch {
                        val client = BackendClient(prefs)
                        try {
                            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                            val receipt = JSONObject(client.json("/v1/diagnostics/captures", pending))
                            status = "Capture available for GarageAid analysis. ID: ${receipt.getString("capture_id")}. Your local copy is saved."
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Sending failed. Reconnect to the internet and try again. The capture is saved on your phone.")
                        } finally { client.close(); busy = false }
                    }
                }) { Text("Send capture to GarageAid") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }, confirmButton = { TextButton(onClick = ::close, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (busy) "Cancel and close" else "Close") } })
}
