package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject

/** Only settings, navigation and uncertain intents persist. Hardware access is always reobserved. */
internal enum class DonglePage(val title: String) {
    OVERVIEW(UiCatalog.ADAPTER), TYPE("Connection type"), PHYSICAL("Connect the hardware"),
    ACCESS("Phone access"), DEVICES("Choose your dongle"), PAIR("Pair selected adapter"),
    USB_ACCESS("USB access"), SERIAL("USB serial speed"), NETWORK("Adapter Wi-Fi"),
    ENDPOINT("Wi-Fi connection"), DETAILS("Connection"),
    ADDRESS("Bluetooth address"), HELP("Setup help"),
}
internal enum class DongleTransport(val id: String, val title: String, val detail: String) {
    CLASSIC("classic", "Bluetooth", "ELM-compatible wireless adapters"),
    BLE("ble", "Bluetooth LE", "OBDLink CX"),
    TCP("tcp", "Wi-Fi", "Connect to the adapter’s network"),
    UDP("udp", "WiCAN PRO Wi-Fi UDP", "Use the adapter’s configured ELM327 UDP port"),
    USB("usb", "USB cable", "Connect the adapter to your phone");
    val setupPage get() = when (this) {
        CLASSIC, BLE, USB -> DonglePage.DEVICES
        TCP, UDP -> DonglePage.NETWORK
    }
    companion object {
        val connectionChoices get() = available.filterNot { it == BLE }
        val available get() = entries.filter { it != UDP || BuildConfig.OBD_TRIALS_ENABLED }
        fun from(id: String) = available.firstOrNull { it.id == id } ?: CLASSIC
    }
}
internal data class DongleReceipt(
    val transport: String, val adapter: String, val address: String, val host: String, val port: String, val baud: Int,
) {
    fun json() = JSONObject().put("transport", transport).put("adapter", adapter).put("address", address)
        .put("host", host).put("port", port).put("baud", baud)
    companion object { fun from(json: JSONObject) = DongleReceipt(json.getString("transport"), json.optString("adapter"),
        json.optString("address"), json.optString("host"), json.optString("port", "35000"), json.optInt("baud", 115200)) }
}
internal data class DongleDraft(
    val transport: String = "classic", val address: String = "", val adapter: String = "",
    val host: String = "", val port: String = "35000", val baud: Int = 115200,
    val rateConfirmed: Boolean = false, val wifiAcknowledged: Boolean = false,
    val page: DonglePage = DonglePage.OVERVIEW, val backStack: List<DonglePage> = emptyList(),
    val receipt: DongleReceipt? = null, val usbPending: ObdUsbIdentity? = null, val usbSelected: ObdUsbIdentity? = null,
    val question: String = "", val status: String = "", val error: Boolean = false,
    val transportChosen: Boolean = false,
) {
    val bluetooth get() = transport in setOf("classic", "ble")
    val target get() = listOf(transport, address, host, port, baud.toString()).joinToString("|")
    fun navigate(to: DonglePage) = if (to == page) this else copy(page = to, backStack = (backStack + page).takeLast(24))
    fun back() = copy(page = backStack.lastOrNull() ?: DonglePage.OVERVIEW, backStack = backStack.dropLast(1))
    fun json(): JSONObject = JSONObject().put("transport", transport).put("address", address).put("adapter", adapter)
        .put("host", host).put("port", port).put("baud", baud).put("rate_confirmed", rateConfirmed).put("direct_settings", true)
        .put("transport_chosen", transportChosen).put("wifi_acknowledged", wifiAcknowledged).put("page", page.name).put("back", JSONArray(backStack.map { it.name }))
        .put("receipt", receipt?.json()).put("question", question).put("status", status).put("error", error)
        .put("usb_selected", usbSelected?.let { JSONObject().put("name", it.name).put("id", it.deviceId).put("vendor", it.vendor).put("product", it.product) })
        .put("usb_pending", usbPending?.let { JSONObject().put("name", it.name).put("id", it.deviceId).put("vendor", it.vendor).put("product", it.product) })
    companion object {
        fun from(raw: String, fallback: DongleDraft = DongleDraft()): DongleDraft = runCatching {
            if (raw.isBlank()) return fallback
            val json = JSONObject(raw)
            fun page(value: String) = DonglePage.entries.firstOrNull { it.name == value } ?: DonglePage.OVERVIEW
            fallback.copy(transport = DongleTransport.from(json.optString("transport")).id,
                address = json.optString("address").take(17), adapter = json.optString("adapter").take(256),
                host = json.optString("host").take(15), port = json.optString("port", "35000").take(5),
                baud = json.optInt("baud", 115200).takeIf { it in ObdUsbProfiles.baudRates } ?: 115200,
                rateConfirmed = json.optBoolean("rate_confirmed"), wifiAcknowledged = json.optBoolean("wifi_acknowledged"),
                transportChosen = json.optBoolean("transport_chosen"),
                page = page(json.optString("page")), backStack = json.optJSONArray("back")?.let { rows ->
                    (maxOf(0, rows.length() - 24) until rows.length()).map { page(rows.getString(it)) } } ?: emptyList(),
                receipt = json.optJSONObject("receipt")?.let(DongleReceipt::from),
                usbSelected = json.optJSONObject("usb_selected")?.let { ObdUsbIdentity(it.getString("name"), it.getInt("id"), it.getInt("vendor"), it.getInt("product")) },
                usbPending = json.optJSONObject("usb_pending")?.let { ObdUsbIdentity(it.getString("name"), it.getInt("id"), it.getInt("vendor"), it.getInt("product")) },
                question = json.optString("question").take(2000), status = json.optString("status").take(2000), error = json.optBoolean("error"))
        }.getOrDefault(fallback)
    }
}
internal fun dongleConfigurationReady(
    draft: DongleDraft, phoneOn: Boolean, paired: Boolean, pairPending: Boolean,
    usbAttachedAndAllowed: Boolean, cxProfileChecked: Boolean,
): Boolean = when (draft.transport) {
    "classic" -> phoneOn && BluetoothReadiness.validAddress(draft.address) && paired && !pairPending
    "ble" -> phoneOn && BluetoothReadiness.validAddress(draft.address) && cxProfileChecked && !pairPending
    "usb" -> usbAttachedAndAllowed && draft.baud in ObdUsbProfiles.baudRates && draft.usbPending == null
    "tcp", "udp" -> draft.wifiAcknowledged && TaskReadiness.tcpConfigured(draft.host, draft.port.toIntOrNull() ?: 0)
    else -> false
}
