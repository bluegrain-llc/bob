package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Contextual questions are read-only. Pairing, permissions and reads use their own controls. */
@Composable internal fun ObdSetupHelp(prefs: GarageAidPreferences, snapshot: () -> JSONObject) {
    val context = LocalContext.current
    val client = remember(prefs.accountKey) { SetupGuideClient(context, prefs, "OBD connection guide") }
    val scope = rememberCoroutineScope()
    var question by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var reply by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var expanded by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(client) { onDispose { client.close() } }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(if (expanded) "Hide AI setup help" else "Ask AI for setup help")
    }
    if (!expanded) return
    OutlinedTextField(question, { question = it.take(2000) }, enabled = !busy,
        label = { Text("Ask AI about dongle setup") }, modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("Sends your question and adapter setup status to AI. Use the connection controls to pair or grant access.") })
    TextButton(enabled = question.isNotBlank() && !busy, modifier = Modifier.heightIn(min = 48.dp), onClick = {
        val asked = question
        val state = snapshot()
        busy = true
        scope.launch {
            try {
                reply = client.askContext(asked, client.available(), JSONObject()
                    .put("step_title", "Connect and pair an OBD dongle").put("obd", state)
                    .put("explanation", "Choose an adapter profile. Bluetooth: allow access, Scan for adapters, Choose Bluetooth device, then Pair selected adapter and confirm in Android. Wi-Fi: Open Android Wi-Fi settings, join the adapter network and enter its documented IPv4 address and TCP port. USB: select a supported FTDI device and Grant USB access. Pairing/access does not establish a vehicle connection. After connection setup, save/select a car and explicitly Discover ECUs, select an ECU, Read and save. Sending a capture is separate. Never guess a PIN or unsupported profile. Explain the actual operation_status and a specific recovery step. You cannot apply settings or invoke actions in this read-only guide."))
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                reply = "AI help is unavailable. Bluetooth: allow access, scan, select your dongle, then tap Pair selected adapter and confirm in Android. For Wi-Fi, join the dongle’s network and use its documented address/port. For USB, choose a supported FTDI adapter and grant access. Your choices are kept; nothing was retried."
            } finally { busy = false }
        }
    }) { Text(if (busy) "Asking AI…" else "Ask AI") }
    if (reply.isNotBlank()) Text(reply, style = MaterialTheme.typography.bodyMedium)
}
