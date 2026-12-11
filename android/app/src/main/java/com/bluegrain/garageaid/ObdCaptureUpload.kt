package com.bluegrain.garageaid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

internal sealed interface ObdCaptureUploadResult {
    data class Sent(val receipt: JSONObject) : ObdCaptureUploadResult
    data object Confirmed : ObdCaptureUploadResult
    data object Missing : ObdCaptureUploadResult
    data object Unconfirmed : ObdCaptureUploadResult
}

/** Reconcile the durable upload ID before sending the same saved evidence again. */
internal suspend fun sendSavedObdCapture(
    prefs: GarageAidPreferences,
    account: String,
    store: ObdCaptureStore,
    capture: JSONObject,
    prior: JSONObject?,
): ObdCaptureUploadResult {
    fun checkAccount() {
        check(prefs.accountKey == account) { "The account changed. Reopen this record." }
    }

    checkAccount()
    val client = BackendClient(prefs)
    try {
        if (prior != null && prior.optString("status") != "not_found") {
            val result = JSONObject(withTimeout(5_000) {
                client.json("/v1/diagnostics/capture-uploads/${prior.getString("id")}")
            })
            checkAccount()
            return when (result.optString("status")) {
                "complete" -> {
                    withContext(Dispatchers.IO) { store.uploadAccepted(capture, prior, result.getJSONObject("receipt")) }
                    ObdCaptureUploadResult.Confirmed
                }
                "not_found" -> {
                    withContext(Dispatchers.IO) { store.uploadMissing(capture, prior) }
                    ObdCaptureUploadResult.Missing
                }
                else -> ObdCaptureUploadResult.Unconfirmed
            }
        }
        registerObdCaptureVehicle(client, capture)
        checkAccount()
        val operation = withContext(Dispatchers.IO) {
            if (prior == null) store.beginUpload(capture) else store.resumeUpload(capture, prior)
        }
        checkAccount()
        val receipt = JSONObject(client.json("/v1/diagnostics/captures?upload_id=${operation.getString("id")}", capture))
        withContext(Dispatchers.IO) { store.uploadAccepted(capture, operation, receipt) }
        return ObdCaptureUploadResult.Sent(receipt)
    } finally {
        client.close()
    }
}
