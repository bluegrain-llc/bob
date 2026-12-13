package com.bluegrain.garageaid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Negotiates assistant access independently of the device layout. */
internal suspend fun refreshUiAssistance(prefs: GarageAidPreferences, accessChanged: (Boolean) -> Unit) {
    val account = prefs.accountKey
    PhoneObdLink.releaseIfChanged(account, prefs.obdBluetoothAddress)
    val client = BackendClient(prefs)
    try {
        val access = JSONObject(client.json("/v1/access"))
        if (prefs.accountKey != account) return
        prefs.aiAccess = access.getBoolean("ai")
        accessChanged(prefs.aiAccess)
        check(verifyUiProtocol(prefs, account, client))
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        if (prefs.accountKey == account) {
            GarageAidRuntime.status("UI assistance could not verify the server. Check Connection status or contact your administrator. Your saved work and touch controls are available.")
        }
    } finally {
        client.close()
    }
}

internal suspend fun verifyUiProtocol(prefs: GarageAidPreferences, account: String, client: BackendClient): Boolean {
    // A launch-time probe can run before the network is ready. Retry on the
    // next ordinary question with a bounded wait and without replaying a turn.
    val ready = withTimeoutOrNull(2500) {
        try {
            val ui = JSONObject(client.json("/v1/ui"))
            val operations = ui.getJSONArray("operations").strings().toSet()
            ui.getInt("protocol") == 1 && ui.getString("tool") == "app.ui" &&
                operations.containsAll(setOf("list", "read", "search", "open", "point", "act")) &&
                (!prefs.aiAccess || ui.getBoolean("enabled"))
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            false
        }
    } == true
    if (prefs.accountKey != account) return false
    GarageAidRuntime.state.update { it.copy(uiProtocolAvailable = ready, uiProtocolAccount = account) }
    return ready
}
