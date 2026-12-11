package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** Explicit exact-capture upload with the existing durable, non-replaying recovery contract. */
@Composable internal fun SavedCaptureTransfer(prefs: GarageAidPreferences, store: ObdCaptureStore, capture: JSONObject, changed: () -> Unit) {
    val account = prefs.accountKey
    val scope = rememberCoroutineScope()
    var prior by remember(account,capture.toString()) { mutableStateOf<JSONObject?>(null) }
    var loaded by remember(account,capture.toString()) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(account,capture.toString()) {
        try { prior = withContext(Dispatchers.IO) { store.uploadState(capture) }; loaded = true }
        catch(e: Exception) { currentCoroutineContext().ensureActive(); message = "Saved upload status could not be opened. No upload was sent." }
    }
    fun transfer() {
        if(!loaded || busy || prefs.accountKey != account) return
        val previous = prior
        confirm = false; busy = true; message = ""
        scope.launch {
            val client = BackendClient(prefs)
            try {
                check(prefs.accountKey == account) { "Account changed. Reopen this record." }
                if(previous != null && previous.optString("status") != "not_found") {
                    val result = JSONObject(withTimeout(5000) { client.json("/v1/diagnostics/capture-uploads/${previous.getString("id")}") })
                    check(prefs.accountKey == account) { "Account changed. Reopen this record." }
                    when(result.optString("status")) {
                        "complete" -> { withContext(Dispatchers.IO) { store.uploadAccepted(capture,previous,result.getJSONObject("receipt")) }; message = "Original upload confirmed. No second upload was sent." }
                        "not_found" -> { withContext(Dispatchers.IO) { store.uploadMissing(capture,previous) }; message = "No accepted upload was found. You can explicitly retry this saved capture." }
                        else -> message = "The upload outcome is not confirmed. No upload was repeated."
                    }
                } else {
                    registerObdCaptureVehicle(client,capture)
                    check(prefs.accountKey == account) { "Account changed. Reopen this record." }
                    val operation = withContext(Dispatchers.IO) { if(previous == null) store.beginUpload(capture) else store.resumeUpload(capture,previous) }
                    prior = operation
                    val receipt = JSONObject(client.json("/v1/diagnostics/captures?upload_id=${operation.getString("id")}",capture))
                    withContext(Dispatchers.IO) { store.uploadAccepted(capture,operation,receipt) }
                    message = "This exact saved capture is available for interpretation. Its local copy is kept."
                }
            } catch(e: Exception) { currentCoroutineContext().ensureActive(); message = e.obdMessage("The upload result is not confirmed. Check its status before another attempt. The local capture is kept.") }
            finally {
                client.close(); loaded = false
                try { reconcileObdUploadState({ store.uploadState(capture) }) { prior = it; loaded = true }; changed() }
                catch(e: Exception) { message = "Saved upload status could not be checked. Reopen this record to recover it." }
                busy = false
            }
        }
    }
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if(message.isNotBlank()) Text(message,style = MaterialTheme.typography.bodySmall)
    if(prior?.optString("status") == "complete") Text("Upload confirmed for this exact capture.",style = MaterialTheme.typography.bodySmall)
    else OutlinedButton(onClick = { if(prior != null && prior?.optString("status") != "not_found") transfer() else confirm = true },
        enabled = loaded && !busy && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(),modifier = Modifier.heightIn(min = 48.dp)) {
        Text(if(prior != null && prior?.optString("status") != "not_found") "Check upload status" else "Send capture for interpretation")
    }
    if(confirm) AlertDialog(onDismissRequest = { confirm = false },title = { Text("Send this saved capture?") },text = {
        Text("Send the original car identity, adapter details and raw ECU replies to your configured GarageAid backend. Replies may include vehicle identification. Only this selected capture is sent; no vehicle read is started.")
    },confirmButton = { TextButton(onClick = ::transfer) { Text("Send capture") } },dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}
