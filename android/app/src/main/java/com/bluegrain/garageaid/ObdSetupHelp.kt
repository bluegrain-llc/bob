package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Contextual questions are read-only. Pairing, permissions and reads use their own controls. */
@Composable internal fun ObdSetupHelp(prefs: GarageAidPreferences, localRecovery: String? = null, snapshot: () -> JSONObject) {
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
        supportingText = { Text("Sends your question, adapter setup status and a saved failure summary when available to AI. Raw vehicle replies and VIN are excluded from that summary. AI cannot start reads or uploads here.") })
    TextButton(enabled = question.isNotBlank() && !busy, modifier = Modifier.heightIn(min = 48.dp), onClick = {
        val asked = question
        val state = snapshot()
        busy = true
        scope.launch {
            try {
                reply = client.askContext(asked, client.available(), JSONObject()
                    .put("step_title", if (state.has("saved_capture")) "Understand a saved vehicle snapshot" else "Connect and pair an OBD dongle").put("obd", state)
                    .put("explanation", "Choose an adapter profile. Classic Bluetooth: allow access, find the adapter, select it, then Pair selected adapter and respond in Android using the documented PIN if required. OBDLink CX BLE has no physical Pair button: choose the CX in app and Connect selected CX; Android may ask to pair when its service is opened. Wi-Fi: Open Android Wi-Fi settings, join the adapter network and enter its documented IPv4 address and TCP port. USB: select a supported FTDI device, allow Android USB access and explicitly confirm the documented serial rate. Pairing/access does not establish a vehicle connection. The working vehicle is already set before OBD; never offer a car picker in OBD. After connection setup, explicitly Test vehicle connection, select an ECU, review the read plan, then Read and save on phone. Sending a capture is separate. Never guess a PIN or unsupported profile. Explain the actual operation_status and a specific recovery step. You cannot apply settings or invoke actions in this read-only guide."))
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                reply = "AI help is unavailable. ${localRecovery ?: "Use the local vehicle setup instructions and adapter connection controls."} Your choices and saved evidence are kept; nothing was retried."
            } finally { busy = false }
        }
    }) { Text(if (busy) "Asking AI…" else "Ask AI") }
    if (reply.isNotBlank()) Text(reply, style = MaterialTheme.typography.bodyMedium)
}

/** Same page, same controller: AI can edit the draft and advance one step per question. */
@Composable internal fun ObdGuideHelp(prefs: GarageAidPreferences, connection: ObdConnectionState) {
    val context = LocalContext.current
    val client = remember(prefs.accountKey) { SetupGuideClient(context, prefs, "Dongle configuration guide") }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var questionJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    DisposableEffect(client) { onDispose { client.close() } }
    HorizontalDivider()
    TextButton(onClick = { connection.guideExpanded = !connection.guideExpanded }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(if (connection.guideExpanded) "Hide assistant" else "Let AI guide me through this step")
    }
    if (connection.guideExpanded) {
        Text("Your setup assistant", style = MaterialTheme.typography.titleSmall)
        Text("I can fill choices and move one page at a time. You confirm scans, pairing and saving; Android asks for its own permissions.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(connection.guideQuestion, { connection.guideQuestion = it.take(2000) }, enabled = !busy,
            label = { Text("Ask about this step") }, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("Sends your question and adapter settings to AI.") })
        TextButton(enabled = !busy && connection.busy.isBlank(), modifier = Modifier.heightIn(min = 48.dp), onClick = {
            val asked = connection.guideQuestion.ifBlank { "Explain this step and help me continue one page at a time." }
            val state = connection.guideSnapshot()
            busy = true
            questionJob = scope.launch {
                try {
                    connection.guideReply = client.askContext(asked, client.available(), JSONObject().put("obd", state), connection)
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    connection.guideReply = "AI is unavailable. Your choices are kept; nothing was retried. Use this page’s local instructions and controls."
                } finally { busy = false }
            }
        }) { Text(if (busy) "Asking AI…" else "Ask AI to help me continue") }
        if (busy) TextButton(onClick = {
            questionJob?.cancel()
            connection.guideReply = "Stopped asking AI. Your current choices are kept. Check this page before asking again; an accepted step is never retried automatically."
        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Stop asking; keep progress") }
        if (connection.guideReply.isNotBlank()) Text(connection.guideReply, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
    }
    connection.guideProposal?.let { proposal ->
        DongleNote("AI suggests: ${proposal.label}. ${proposal.explanation}")
        TextButton(onClick = connection::dismissGuideProposal, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss suggestion") }
    }
}
