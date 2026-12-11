package com.bluegrain.garageaid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** Negotiates assistant access independently of the device layout. */
internal suspend fun refreshUiAssistance(prefs: GarageAidPreferences, accessChanged: (Boolean) -> Unit) {
    val account = prefs.accountKey
    PhoneObdLink.releaseIfChanged(account, prefs.obdBluetoothAddress)
    GarageAidRuntime.state.update { it.copy(uiProtocolAvailable = false, uiProtocolAccount = account) }
    val client = BackendClient(prefs)
    try {
        val access = JSONObject(client.json("/v1/access"))
        if (prefs.accountKey != account) return
        prefs.aiAccess = access.getBoolean("ai")
        accessChanged(prefs.aiAccess)
        val ui = JSONObject(client.json("/v1/ui"))
        val advertised = ui.getJSONArray("operations")
        val operations = (0 until advertised.length()).map(advertised::getString).toSet()
        check(ui.getInt("protocol") == 1 && ui.getString("tool") == "app.ui" &&
            operations.containsAll(setOf("list", "read", "search", "open", "point", "act")) &&
            (!prefs.aiAccess || ui.getBoolean("enabled")))
        if (prefs.accountKey == account) {
            GarageAidRuntime.state.update { it.copy(uiProtocolAvailable = true, uiProtocolAccount = account) }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        if (prefs.accountKey == account) {
            GarageAidRuntime.status("UI assistance could not verify the server. Check the connection or update the server, then reopen GarageAid. Your saved work and touch controls are available.")
        }
    } finally {
        client.close()
    }
}
