package com.bluegrain.garageaid

import android.bluetooth.BluetoothAdapter
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Pairing always targets the user's saved selection, never a model-invented address. */
internal object ObdAssistant {
    fun pairingRequested(text: String, helperName: String): Boolean {
        val words = CommandRouter.normalized(text).removePrefix("${CommandRouter.normalized(helperName)} ")
        return words in setOf("pair selected adapter", "pair the selected adapter", "pair selected obd adapter", "pair the selected obd adapter")
    }

    /** Query the selected address directly; a bounded inventory cannot establish a negative bond state. */
    internal fun selectedPairingState(address: String, lookup: (String) -> Boolean): Boolean? =
        if (!Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}").matches(address)) null
        else runCatching { lookup(address) }.getOrNull()

    fun status(context: Context, prefs: GarageAidPreferences): JSONObject {
        val readiness = TaskReadiness.bluetooth(context, prefs.obdBluetoothAddress)
        val allowed = ObdBluetooth.permitted(context)
        val bluetooth = readiness.power.name.lowercase()
        val paired = runCatching { ObdBluetooth.paired(context) }.getOrNull()
        val selectedPaired = selectedPairingState(prefs.obdBluetoothAddress) { ObdBluetooth.isPaired(context, it) }
        val usb = runCatching { ObdUsb.inventory(context) }.getOrDefault(emptyList())
        return JSONObject().put("transport", prefs.obdTransport)
            .put("bluetooth", bluetooth).put("bluetooth_permission", allowed)
            .put("checked_at", readiness.checkedAt).put("bluetooth_power", bluetooth)
            .put("location_enabled", readiness.locationEnabled ?: JSONObject.NULL).put("can_scan", readiness.canScan)
            .put("pairing_outcome_unknown", prefs.obdPairingPending.isNotBlank())
            .put("pairing_pending_address", prefs.obdPairingPending.ifBlank { null } ?: JSONObject.NULL)
            .put("scan_permission", ObdBluetooth.permitted(context, true))
            .put("selected_address", prefs.obdBluetoothAddress)
            .put("selected_paired", selectedPaired ?: JSONObject.NULL)
            .put("paired_devices", paired?.let { devices -> JSONArray(devices.map { JSONObject().put("address", it.address).put("name", it.name).put("paired", true) }) } ?: JSONObject.NULL)
            .put("usb_devices", JSONArray(usb.map { JSONObject().put("name", it.label).put("supported", it.profile != null).put("permission", it.permitted) }))
            .put("wifi_host", prefs.obdHost).put("wifi_port", prefs.obdPort)
            .put("automatic_classic_candidate", paired?.let { ObdDrivers.classicReadCandidate(
                prefs.obdTransport, prefs.obdBluetoothAddress, prefs.obdHost, prefs.obdPairingPending.isNotBlank(), it, ObdDrivers.catalog(context)) }?.let {
                JSONObject().put("address", it.address).put("name", it.name).put("source", "android_paired_inventory")
                    .put("vehicle_verified", false).put("used_only_on_explicit_read", true).put("effective_transport", "classic.spp")
            } ?: JSONObject.NULL)
            .put("vehicle_connection", "not_checked")
            .put("supported_profiles", "ELM Bluetooth Classic SPP; OBDLink CX BLE FFF0/FFF1/FFF2; ELM Wi-Fi TCP; FTDI USB 0403:6001 or 0403:6015. Names and pairing do not establish vehicle compatibility.")
    }

    suspend fun pairSelected(context: Context, prefs: GarageAidPreferences, userText: String): JSONObject {
        if (!pairingRequested(userText, prefs.helperName)) throw ObdTransportException("To confirm, say: Pair selected adapter")
        if (ObdGuide.snapshot(prefs) != null) throw ObdTransportException("Use the visible dongle guide to pair its current selection. Review and confirm that device there; no legacy pairing request was sent.")
        if (prefs.obdTransport !in setOf("classic", "ble")) throw ObdTransportException("Open OBD setup and select your Bluetooth adapter profile first")
        if (prefs.obdTransport == "ble") throw ObdTransportException("OBDLink CX connects inside the dongle guide. Choose Connect selected CX; Android may ask to pair.")
        val address = prefs.obdBluetoothAddress
        if (!BluetoothAdapter.checkBluetoothAddress(address)) throw ObdTransportException("Open OBD setup, scan and choose your adapter first")
        if (prefs.obdPairingPending.isNotBlank()) throw ObdTransportException("Check pairing status in OBD setup before requesting another pairing attempt")
        prefs.obdPairingPending = address
        ObdBluetooth.pair(context, address)
        prefs.obdPairingPending = ""
        return status(context, prefs).put("paired_address", address).put("paired", true)
            .put("message", "Android confirmed pairing with $address. Vehicle connection has not been tested. Choose Test vehicle connection in OBD setup when ready.")
    }
}
