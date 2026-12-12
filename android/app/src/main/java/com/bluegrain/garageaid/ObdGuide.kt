package com.bluegrain.garageaid

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A foreground guide is the only authority for AI navigation. Never create a second hardware owner. */
internal object ObdGuide {
    private data class GuideScope(val adapter: String, val viewRevision: Long)
    private data class Host(val scope: GuideScope, val connection: ObdConnectionState)
    private var host: Host? = null
    private var invitation: GuideScope? = null
    var invitationRevision by mutableIntStateOf(0); private set
    private fun scope(prefs: GarageAidPreferences) = GuideScope(prefs.obdScope, prefs.appViewRevision)
    fun requested(prefs: GarageAidPreferences) = invitation == scope(prefs)
    fun invite(prefs: GarageAidPreferences) {
        prefs.migrateWorkshopAdapter()
        val scope = scope(prefs)
        invitation = scope
        invitationRevision++
        host?.takeIf { it.scope == scope }?.let { it.connection.guideExpanded = true; invitation = null }
    }
    fun attach(prefs: GarageAidPreferences, connection: ObdConnectionState) {
        val scope = scope(prefs)
        if (host?.connection !== connection || host?.scope != scope) host?.connection?.invalidateGuideOwnership()
        host = Host(scope, connection)
        if (invitation == scope) connection.guideExpanded = true
        invitation = null
    }
    fun detach(connection: ObdConnectionState) {
        if (host?.connection === connection) {
            connection.invalidateGuideOwnership()
            host = null
        }
    }
    suspend fun snapshot(prefs: GarageAidPreferences): JSONObject? = withContext(Dispatchers.Main.immediate) {
        host?.takeIf { it.scope == scope(prefs) }?.connection?.guideSnapshot()
    }
    suspend fun execute(prefs: GarageAidPreferences, id: String, arguments: JSONObject): JSONObject = withContext(Dispatchers.Main.immediate) {
        val connection = checkNotNull(host?.takeIf { it.scope == scope(prefs) }?.connection) {
            "Open the dongle guide in the foreground, then ask again. No action was taken."
        }
        connection.guideAction(id, arguments)
    }
}

internal data class DongleGuideProposal(val action: String, val token: String, val label: String, val explanation: String)

internal fun dongleGuideExplanation(page: DonglePage, transport: String): String = when (page) {
    DonglePage.OVERVIEW, DonglePage.TYPE -> "Choose how your adapter connects. Bluetooth is first; Bluetooth LE supports OBDLink CX, Wi-Fi uses TCP, and USB supports the listed FTDI profiles."
    DonglePage.PHYSICAL -> when (transport) {
        "ble" -> "Park safely, plug the CX into the vehicle’s OBD port and keep your phone nearby. CX has no Pair button. Choose it inside GarageAid."
        "usb" -> "Connect the powered diagnostic adapter to your phone with a data cable and, if needed, a USB adapter for the phone. A charge-only cable cannot carry diagnostics."
        "tcp" -> "Power the adapter at the vehicle’s OBD port. Find its network name, password, IPv4 address and TCP port in its own instructions."
        "udp" -> "In WiCAN PRO’s settings, connect the OBD chip to a UDP port. Use the adapter’s IPv4 address and that port."
        else -> "Power the adapter at the vehicle’s OBD port. Follow its own pairing-mode instructions. LX and MX+ have a Pair button; generic ELM adapters differ. Never guess the PIN."
    }
    DonglePage.ACCESS -> "Allow Nearby devices access and enable Bluetooth in Android. Android 11 also needs Location access and services for discovery. Access alone starts no scan or pairing."
    DonglePage.DEVICES -> "Identify your own adapter by its name and address or attached USB identity. Names do not prove compatibility. AI must use an exact listed identity, never choose a guessed device."
    DonglePage.PAIR -> if (transport == "ble") "Confirm opening the selected CX service. Android may ask to pair. The service check sends no diagnostic commands and closes its connection." else "Confirm pairing only the selected adapter and respond to Android using its documented PIN if requested. Pairing does not test the vehicle."
    DonglePage.USB_ACCESS -> "Allow Android access only to the selected USB attachment. If a previous prompt has an unknown outcome, dismiss it and check status before another request."
    DonglePage.SERIAL -> "Use the serial speed documented for this adapter: 115200, 38400 or 9600 baud. The selected speed takes effect directly. USB uses fixed 8N1 and no flow control."
    DonglePage.NETWORK -> "Join the adapter’s network in Android Wi-Fi settings, then explicitly confirm you selected it. A network without internet may interrupt AI; local controls and progress remain available."
    DonglePage.ENDPOINT -> "Copy the adapter’s IPv4 address and configured port. Valid values take effect as entered."
    DonglePage.ADDRESS -> "Enter the full Bluetooth MAC address from your adapter or Android settings. Manual entry does not prove proximity or compatibility."
    DonglePage.DETAILS -> "These are the current connection details. You can return to the guide to edit them."
    DonglePage.HELP -> "The illustrated local instructions and controls work without AI. Return to the current setup step when ready."
}

internal fun guideRequestLabel(action: String, transport: String): Pair<String, String> = when (action) {
    "phone_access" -> "Continue to Android access" to "Android may ask for Nearby devices permission or to enable Bluetooth. Respond to Android yourself. This action does not scan or pair."
    "scan" -> "Scan for adapters" to "Look for nearby Bluetooth devices. Scanning does not select or pair a device."
    "pair" -> (if (transport == "ble") "Connect selected CX" else "Pair selected adapter") to "Use only the selected address shown on this page. Respond to any Android pairing prompt yourself; no vehicle diagnostic command is sent."
    "check_pairing" -> "Check pairing status" to "Observe Android’s result without sending another pairing request."
    "usb_access" -> "Open Android USB prompt" to "Ask Android for access to this selected attachment. You decide whether to allow access."
    "check_usb" -> "Check USB access" to "Dismiss any old Android USB prompt first. Check its result without requesting access again."
    "wifi_settings" -> "Open Android Wi-Fi settings" to "Choose the network documented for your adapter, then return to this guide."
    "confirm_network" -> "I’ve selected the adapter network" to "Confirm only after you selected the adapter’s network in Android. Network selection is not a vehicle connection test."
    else -> error("Unknown guide control")
}
