package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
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
    TaskAction(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp), label = if (expanded) "Hide AI setup help" else "Ask AI for setup help", primary = false)
    if (!expanded) return
    OutlinedTextField(question, { question = it.take(2000) }, enabled = !busy,
        label = { Text("Ask AI about dongle setup") }, modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("Sends your question, adapter setup status and a saved failure summary when available to AI. Raw vehicle replies and VIN are excluded from that summary. AI cannot start reads or uploads here.") })
    TaskAction(enabled = question.isNotBlank() && !busy, modifier = Modifier.heightIn(min = 48.dp), onClick = {
        val asked = question
        val state = snapshot()
        busy = true
        scope.launch {
            try {
                reply = client.askContext(asked, client.available(), JSONObject()
                    .put("step_title", if (state.has("saved_capture")) "Understand a saved vehicle snapshot" else "Connect and pair an OBD dongle").put("obd", state)
                    .put("explanation", "Choose an adapter profile. Classic Bluetooth: allow access, find the adapter, select it, then Pair selected adapter and respond in Android using the documented PIN if required. OBDLink CX BLE has no physical Pair button: choose the CX in app and Connect selected CX; Android may ask to pair when its service is opened. Wi-Fi: Open Android Wi-Fi settings, join the adapter network and enter its documented IPv4 address and TCP port. USB: select a supported FTDI device, allow Android USB access and choose the documented serial rate. Pairing/access does not establish a vehicle connection. The working vehicle is already set before OBD; never offer a car picker in OBD. After connection setup, explicitly Test vehicle connection, select an ECU, review the read plan, then Read and save on phone. Sending a capture is separate. Never guess a PIN or unsupported profile. Explain the actual operation_status and a specific recovery step. You cannot apply settings or invoke actions in this read-only guide."))
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                reply = "AI help is unavailable. ${localRecovery ?: "Use the local vehicle setup instructions and adapter connection controls."} Your choices and saved evidence are kept; nothing was retried."
            } finally { busy = false }
        }
    }, label = if (busy) "Asking AI…" else "Ask AI", primary = false)
    if (reply.isNotBlank()) Text(reply, style = MaterialTheme.typography.bodyMedium)
}

/** Local help stays available without sending a question or changing the controller's page. */
@Composable internal fun DongleLocalHelp(page: DonglePage, transport: String) {
    DongleDisclosure("What do I do here?") {
        Text(dongleGuideExplanation(page, transport), style = MaterialTheme.typography.bodyMedium)
    }
    DongleDisclosure("Where is the OBD port?") {
        Text("Usually under the driver’s dashboard. Check the vehicle manual for its exact location. Do not force a connector that does not fit.", style = MaterialTheme.typography.bodyMedium)
    }
    DongleDisclosure("My adapter isn’t showing up") {
        Text("Check power, the correct USB data cable or the supported wireless profile. Follow model-specific pairing instructions just before scanning. Another OBD app may be using the adapter. Never guess a PIN.", style = MaterialTheme.typography.bodyMedium)
    }
    DongleDisclosure("Will I lose my progress?") {
        Text("Your accepted choices stay on this phone. Back and Help preserve them. Returning never repeats scans, pairing, permission requests or vehicle reads. Vehicle testing and sending readings are separate actions.", style = MaterialTheme.typography.bodyMedium)
    }
}

/** Keep the client mounted across page changes, even while the help sheet is closed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ObdGuideHelp(prefs: GarageAidPreferences, connection: ObdConnectionState) {
    val context = LocalContext.current
    val client = remember(prefs.accountKey) { SetupGuideClient(context, prefs, "Dongle configuration guide") }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var questionJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var askExpanded by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    DisposableEffect(client) { onDispose { client.close() } }
    if (!connection.guideExpanded) return
    fun close() {
        if (busy) {
            questionJob?.cancel()
            connection.guideReply = "Stopped asking AI. Your choices are kept; accepted actions are not retried."
        }
        connection.guideExpanded = false
    }
    ModalBottomSheet(onDismissRequest = ::close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
            .imePadding().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("A hand with this step", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                GarageAidIconButton(R.drawable.ui_close, "Close help", ::close)
            }
            // The underlying controller page is unchanged while local/AI help is open.
            Text(connection.draft.page.title, style = MaterialTheme.typography.titleMedium)
            DongleLocalHelp(connection.draft.page, connection.draft.transport)
            if (connection.draft.status.isNotBlank()) DongleDisclosure("Last action") {
                Text(connection.draft.status, style = MaterialTheme.typography.bodyMedium)
            }
            TaskAction(onClick = { askExpanded = !askExpanded }, modifier = Modifier.heightIn(min = 48.dp), label = if (askExpanded) "Hide assistant" else "Ask the assistant", primary = false)
            if (askExpanded) {
                Text("Your setup assistant", style = MaterialTheme.typography.titleSmall)
                Text("Sends your question and adapter settings to AI. You confirm device actions; Android asks for its own permissions.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(connection.guideQuestion, { connection.guideQuestion = it.take(2000) }, enabled = !busy,
                    label = { Text("Ask about this step") }, modifier = Modifier.fillMaxWidth())
                DongleAction(if (busy) "Asking AI…" else "Ask AI to help me continue", enabled = !busy && connection.busy.isBlank()) {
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
                }
                if (busy) TaskAction(onClick = { questionJob?.cancel(); connection.guideReply = "Stopped asking AI. Your choices are kept; accepted actions are not retried." }, modifier = Modifier.heightIn(min = 48.dp), label = "Stop asking; keep progress", primary = false)
                if (connection.guideReply.isNotBlank()) Text(connection.guideReply, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
            }
            if (connection.guideProposal != null) {
                Text("A suggestion is ready. Review it on the setup page before confirming.", style = MaterialTheme.typography.bodyMedium)
                TaskAction(onClick = ::close, modifier = Modifier.heightIn(min = 48.dp), label = "Review suggestion", primary = false)
            }
        }
    }
}
