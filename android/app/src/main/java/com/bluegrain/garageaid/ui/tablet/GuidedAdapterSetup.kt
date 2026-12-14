package com.bluegrain.garageaid.ui.tablet

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun GuidedAdapterSetup(
    prefs: GarageAidPreferences,
    connection: ObdConnectionState,
    selected: JSONObject,
    close: () -> Unit,
) {
    UiLocation("${LocalUiBasePath.current}/setup", "Set up this adapter", "Review or test a private adapter fix.")
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    val settingsScope = prefs.obdScope
    val store = remember(context, account, settingsScope, connection, selected) {
        ObdAdapterSetup(context, prefs, connection, selected)
    }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var report by remember(store) { mutableStateOf<JSONObject?>(null) }
    var remote by remember(store) { mutableStateOf<JSONObject?>(null) }
    var outcome by remember(store) { mutableStateOf<JSONObject?>(null) }
    var trial by remember(store) { mutableStateOf<ObdTrial?>(null) }
    var downloadedBefore by remember(store) { mutableStateOf(false) }
    var active by remember(store) { mutableStateOf(false) }
    var sent by remember(store) { mutableStateOf(false) }
    var loaded by remember(store) { mutableStateOf(false) }
    var error by remember(store) { mutableStateOf("") }
    var refreshError by remember(store, report?.optString("id")) { mutableStateOf("") }
    var operation by remember(store) { mutableStateOf("") }
    var running by remember(store) { mutableStateOf<Job?>(null) }

    suspend fun reload() {
        val local = withContext(Dispatchers.IO) {
            store.report()?.let { saved ->
                val fix = store.trial(saved)
                SetupSnapshot(saved, store.case(saved), store.result(saved), fix,
                    fix != null && store.active()?.caseId == fix.caseId, store.receipt(saved) != null,
                    store.downloadedBefore(saved))
            }
        }
        report = local?.report
        remote = local?.case
        outcome = local?.outcome
        trial = local?.trial
        downloadedBefore = local?.downloadedBefore == true
        active = local?.active == true
        sent = local?.sent == true
    }

    fun runAction(label: String, task: suspend () -> Unit) {
        if (running?.isActive == true) return
        error = ""
        operation = label
        running = scope.launch {
            try {
                task()
                reload()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.userMessage("This step could not finish. Try again.")
            } finally {
                withContext(NonCancellable) { runCatching { reload() } }
                operation = ""
            }
        }
    }
    fun back() {
        if (running?.isActive == true) running?.cancel() else close()
    }
    DisposableEffect(lifecycle, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) running?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            running?.cancel()
            lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(store) {
        try { reload() }
        catch (failure: Exception) {
            ensureActive()
            error = failure.userMessage("Could not read the saved adapter setup.")
        } finally { loaded = true }
    }
    val id = report?.optString("id")
    LaunchedEffect(lifecycle, store, id, sent, operation) {
        if (sent && operation.isEmpty()) {
            val saved = report ?: return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    try {
                        withContext(Dispatchers.IO) { store.refresh(saved) }
                        refreshError = ""
                    } catch (failure: Exception) {
                        ensureActive()
                        refreshError = failure.userMessage("Could not reach GarageAid. Reconnect to the internet to check for a fix.")
                    }
                    reload()
                    delay(if (trial == null) 10_000 else 30_000)
                }
            }
        }
    }

    val saved = report
    val fix = trial
    val result = outcome
    val blocked = store.blocked
    val recoveredResult = result?.takeIf { fix != null && it.optString("envelope_sha256") == fix.envelopeDigest }
    val free = loaded && operation.isEmpty() && !ObdMonitoringService.sourceBusy && connection.busy.isEmpty()
    val repair = remote?.optJSONObject("repair")?.optString("status")
    val finding = remote?.optJSONObject("finding")
    val adapterLabel = connection.draft.adapter.ifBlank {
        selected.optJSONObject("usb_descriptor")?.let { "USB adapter" }
            ?: DongleTransport.from(store.transport).title
    }
    val problem = error.ifBlank { refreshError }

    fun collect() = runAction("Checking the adapter…") { if (store.collect()) close() }
    fun sendResult(report: JSONObject, comparison: JSONObject) = runAction("Verifying the private archive…") {
        withContext(Dispatchers.IO) { store.sendResult(report, comparison) }
    }

    val stage = when {
        !loaded -> SetupStage("Opening adapter setup", icon = R.drawable.ui_history)
        saved == null -> SetupStage(
            "Check the adapter", "Keep it plugged in. Park safely and follow the vehicle and adapter instructions for ignition.",
            R.drawable.ui_obd, "Collect setup evidence", needsConnection = true, action = ::collect,
        )
        !sent -> SetupStage(
            "Review setup evidence", "Send these diagnostics to your private GarageAid account so it can check for a fix.",
            R.drawable.ui_attach, "Send setup evidence",
        ) { runAction("Sending setup evidence…") { withContext(Dispatchers.IO) { store.send(saved) } } }
        fix == null -> when {
            downloadedBefore -> SetupStage(
                "Private fix unavailable", "The trial has expired or is no longer available.",
                R.drawable.ui_knowledge_error, "Collect new setup evidence", needsConnection = true, action = ::collect,
            )
            repair in setOf("pending", "drafted") -> SetupStage(
                "Checking the evidence", "GarageAid checks whether the recorded failure supports a private fix.",
                R.drawable.ui_history,
            )
            repair == "validated" -> SetupStage(
                "Preparing your private fix", "GarageAid will verify the signed fix before offering a test.",
                R.drawable.ui_knowledge_download,
            )
            remote == null -> SetupStage("Checking the case", icon = R.drawable.ui_history)
            else -> SetupStage(
                when (repair ?: finding?.optString("status")) {
                    "connection_failed" -> "The adapter didn’t connect"
                    "access_needed" -> "Adapter access is needed"
                    "native_support_needed" -> "This adapter needs native support"
                    "no_verified_support_reply" -> "No verified vehicle reply"
                    else -> "Another check is needed"
                },
                when (repair) {
                    "more_evidence_needed" -> "Check vehicle power and repeat the check with this adapter. A complete adapter reply is needed."
                    "native_support_needed" -> "This chip or protocol needs a native adapter profile."
                    else -> finding?.optString("next_action").orEmpty()
                },
                R.drawable.ui_knowledge_error, "Collect new setup evidence", needsConnection = true, action = ::collect,
            )
        }
        active -> SetupStage(
            "Fix in use", "GarageAid uses the verified fix for this adapter while the trial is valid.",
            R.drawable.ui_check, "Stop using this fix", secondary = true,
        ) { runAction("Restoring the standard package…") { store.revert(); connection.refresh() } }
        recoveredResult?.has("archive") == true -> SetupStage(
            "Fix verified", "GarageAid verified the saved comparison. Apply the fix to this adapter.",
            R.drawable.ui_check, "Use this fix", needsConnection = true,
        ) { runAction("Applying the verified fix…") { store.use(fix); connection.refresh() } }
        recoveredResult?.has("submission") == true -> SetupStage(
            "Review the passing test", "Send the comparison so GarageAid can verify and archive the tested fix.",
            R.drawable.ui_check, "Send passing result",
        ) { sendResult(saved, recoveredResult) }
        else -> SetupStage(
            "Test the private fix", "Keep the same adapter and vehicle connected with the ignition on. GarageAid opens two fresh connections to compare vehicle replies.",
            R.drawable.ui_obd, "Test fix", needsConnection = true,
        ) { runAction("Comparing both packages…") { store.test(saved, fix) } }
    }
    val connectionProblem = blocked.takeIf { stage.needsConnection }
    val busy = operation.isNotEmpty()

    RecoveryPage(::back, onUp = ::back) {
        DongleScaffold(
            "Set up this adapter", ::back,
            scrollKey = Triple(saved?.optString("id"), stage.title, busy),
            contentTopPadding = 16.dp,
            footer = {
                when {
                    busy -> TextButton(onClick = { running?.cancel() }, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                        Text("Stop")
                    }
                    connectionProblem != null -> DongleAction("Return to connection", free, icon = R.drawable.ui_back, onClick = close)
                    stage.label != null && stage.secondary -> TextButton(
                        onClick = stage.action, enabled = free,
                        modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
                            .uiHelp(stage.label, name = stage.label, localConsent = true),
                    ) { Text(stage.label) }
                    stage.label != null -> DongleAction(stage.label, free, localConsent = true, onClick = stage.action)
                }
            },
        ) {
            SetupAdapterIdentity(adapterLabel, store.transport)
            SetupStageHeader(
                if (busy) operation else stage.title,
                if (busy) "" else stage.detail,
                if (busy) R.drawable.ui_history else stage.icon,
                busy || !loaded,
            )
            if (problem.isNotBlank()) DongleNote(problem, true)
            if (busy) return@DongleScaffold
            if (connectionProblem != null) DongleNote(connectionProblem, true)

            if (saved != null && !sent) SetupEvidenceReview(saved)
            if (saved != null && sent && fix == null && downloadedBefore &&
                result?.has("submission") == true && !result.has("archive")) {
                TextButton(
                    onClick = { sendResult(saved, result) }, enabled = free,
                    modifier = Modifier.heightIn(min = 48.dp).uiHelp("Retry sending passing result", localConsent = true),
                ) { Text("Retry sending passing result") }
            }
            recoveredResult?.optString("detail")?.takeIf(String::isNotBlank)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            recoveredResult?.optJSONObject("submission")?.let { comparison ->
                if (!active && recoveredResult?.has("archive") != true) {
                    DongleDisclosure("Review comparison evidence") {
                        TechnicalSetupDetails(comparison)
                    }
                }
            }
        }
    }
}

private data class SetupStage(
    val title: String,
    val detail: String = "",
    val icon: Int,
    val label: String? = null,
    val needsConnection: Boolean = false,
    val secondary: Boolean = false,
    val action: () -> Unit = {},
)

@Composable
private fun SetupAdapterIdentity(label: String, transport: String) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GarageAidIcon(adapterTransportIcon(transport), modifier = Modifier.size(24.dp), tint = scheme.primary)
        Column {
            Text(label, style = MaterialTheme.typography.titleMedium)
            val type = DongleTransport.from(transport).title
            if (!label.equals(type, ignoreCase = true)) {
                Text(type, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SetupStageHeader(title: String, detail: String, icon: Int, loading: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
    ) {
        Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            GarageAidIcon(icon, modifier = Modifier.size(28.dp), tint = scheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, Modifier.semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                }, style = MaterialTheme.typography.headlineSmall)
                if (detail.isNotBlank()) {
                    Text(detail, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SetupEvidenceReview(report: JSONObject) {
    val target = report.optJSONObject("investigation")
    val attempt = target?.optJSONObject("setup")?.optJSONObject("attempt")
    val transport = target?.optString("transport").orEmpty()
    val observation = when (attempt?.optString("step")) {
        "access" -> "Android access needs attention"
        "open" -> "The connection to the adapter failed"
        "ble_mapping" -> "Bluetooth services did not match a supported layout"
        "initialization" -> "The adapter’s setup commands could not finish"
        "vehicle_reply" -> "No complete vehicle reply was verified"
        "unsupported_transport" -> "The adapter uses an unsupported connection type"
        "unsupported_protocol" -> "The vehicle protocol needs native support"
        "interrupted" -> "The check finished with incomplete evidence"
        else -> null
    }
    if (observation != null) Text(observation, style = MaterialTheme.typography.titleMedium)
    DongleDisclosure("View what will be sent") {
        if (transport.isNotBlank()) SetupEvidenceValue("Connection", DongleTransport.from(transport).title)
        val access = when (target?.optString("access")) {
            "granted" -> "Allowed"
            "denied" -> "Denied"
            "unidentified" -> "Device unidentified"
            "unknown" -> "Couldn’t verify access"
            else -> null
        }
        if (access != null) SetupEvidenceValue("Android access", access)
        val services = attempt?.optJSONArray("ble_services")?.length() ?: 0
        if (services > 0) SetupEvidenceValue("Bluetooth services recorded", services.toString())
        val exchanges = attempt?.optJSONArray("exchanges")?.length() ?: 0
        if (exchanges > 0) SetupEvidenceValue("Setup exchanges recorded", exchanges.toString())
        DongleDisclosure("View technical details") { TechnicalSetupDetails(report) }
    }
}

@Composable
private fun SetupEvidenceValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun TechnicalSetupDetails(payload: JSONObject) {
    SelectionContainer {
        Text(
            payload.toString(2),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private data class SetupSnapshot(
    val report: JSONObject, val case: JSONObject?, val outcome: JSONObject?,
    val trial: ObdTrial?, val active: Boolean, val sent: Boolean, val downloadedBefore: Boolean,
)
