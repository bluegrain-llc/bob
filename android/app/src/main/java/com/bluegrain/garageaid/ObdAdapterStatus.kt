package com.bluegrain.garageaid

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.os.UserManager

internal enum class AdapterIssue(val title: String, val instructions: String, val action: String) {
    BLUETOOTH_OFF("Bluetooth is off", "Turn on Bluetooth to use the adapter.", "Turn on Bluetooth"),
    BLUETOOTH_ACCESS("Nearby devices access is needed", "Allow GarageAid to find and connect to the adapter.", "Allow nearby devices"),
    BLUETOOTH_LOCATION_ACCESS("Location access is needed", "Android 11 uses Location permission to discover Bluetooth devices.", "Allow Location access"),
    BLUETOOTH_LOCATION("Location is off", "Android 11 requires Location services to find nearby Bluetooth devices.", "Open Location settings"),
    BLUETOOTH_STARTING("Bluetooth is turning on", "Wait for Android to finish turning on Bluetooth.", ""),
    BLUETOOTH_UNKNOWN("Bluetooth status is unknown", "Check Bluetooth in Android settings, then return here.", "Open Bluetooth settings"),
    BLUETOOTH_UNSUPPORTED("Bluetooth is unavailable", "Choose another connection type on this phone.", "Choose connection type"),
    BLUETOOTH_RESTRICTED("Bluetooth is restricted", "Check this phone’s administrator or profile settings.", "Open Bluetooth settings"),
    CHOOSE_BLUETOOTH("Choose a Bluetooth adapter", "Select the device you recognize from the paired or nearby list.", "Choose adapter"),
    NOT_PAIRED("Adapter isn’t paired", "Pair the selected adapter in Android. Use its documented PIN if Android asks.", "Pair adapter"),
    PAIRING_UNKNOWN("Check Android pairing", "Finish or dismiss the Android prompt, then check the outcome.", "Check pairing status"),
    CHECK_BLE("Check Bluetooth LE connection", "GarageAid checks the adapter’s supported service. Android may also ask you to pair.", "Check adapter connection"),
    WIFI_OFF("Wi-Fi is off", "Turn on Wi-Fi and join the adapter’s network in Android.", "Open Wi-Fi settings"),
    WIFI_NETWORK("Join the adapter’s Wi-Fi", "Select the network listed in your adapter’s instructions, then return here.", "Open Wi-Fi settings"),
    WIFI_CONFIRM("Confirm the adapter’s Wi-Fi network", "Check that Android joined the network listed in the adapter’s instructions.", "Confirm network"),
    WIFI_ENDPOINT("Enter the adapter address", "Use the IPv4 address and port from your adapter’s instructions.", "Enter address"),
    USB_UNKNOWN("USB devices couldn’t be checked", "Check the phone’s USB support and cable, then refresh the list.", "Check USB devices"),
    USB_MISSING("USB adapter isn’t attached", "Plug it in with a USB data cable, then check attached devices.", "Check USB devices"),
    USB_SELECT("Choose the USB adapter", "Choose the exact attachment from the USB device list.", "Choose adapter"),
    USB_ACCESS("USB access is needed", "Allow GarageAid to use the selected USB attachment in Android.", "Allow USB access"),
    USB_PENDING("Check Android USB access", "Finish or dismiss the Android prompt, then check this attachment’s access.", "Check USB access"),
    CONNECTION_FAILED("Couldn’t connect to the adapter", "", "Try again"),
    CHOOSE_TYPE("Choose connection type", "", "Choose connection type"),
}

internal enum class AdapterLinkCheck { REACHED, FAILED }

internal data class AdapterWifi(val enabled: Boolean?, val connected: Boolean?, val name: String? = null) {
    companion object {
        @Suppress("DEPRECATION")
        fun observe(context: Context): AdapterWifi = runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
                ?: return AdapterWifi(null, null)
            if (!wifi.isWifiEnabled) return AdapterWifi(false, false)
            val info = wifi.connectionInfo
            val connected = info?.supplicantState == SupplicantState.COMPLETED
            val name = info?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
            AdapterWifi(true, connected, name.takeIf { connected })
        }.getOrDefault(AdapterWifi(null, null))
    }
}

internal fun bluetoothAccessIssue(phone: BluetoothReadiness, restricted: Boolean): AdapterIssue? = when {
    restricted -> AdapterIssue.BLUETOOTH_RESTRICTED
    phone.power == BluetoothPower.PERMISSION_REQUIRED -> AdapterIssue.BLUETOOTH_ACCESS
    phone.power == BluetoothPower.OFF -> AdapterIssue.BLUETOOTH_OFF
    phone.power == BluetoothPower.TURNING_ON -> AdapterIssue.BLUETOOTH_STARTING
    phone.power == BluetoothPower.UNSUPPORTED -> AdapterIssue.BLUETOOTH_UNSUPPORTED
    phone.power != BluetoothPower.ON -> AdapterIssue.BLUETOOTH_UNKNOWN
    !phone.scanPermission && phone.locationEnabled != null -> AdapterIssue.BLUETOOTH_LOCATION_ACCESS
    !phone.scanPermission -> AdapterIssue.BLUETOOTH_ACCESS
    phone.locationEnabled == false -> AdapterIssue.BLUETOOTH_LOCATION
    else -> null
}

internal fun bluetoothRestricted(context: Context): Boolean =
    context.getSystemService(UserManager::class.java)?.hasUserRestriction(UserManager.DISALLOW_BLUETOOTH) == true

internal fun adapterIssue(
    draft: DongleDraft, phone: BluetoothReadiness, restricted: Boolean, wifi: AdapterWifi,
    pairPending: Boolean, usbAttached: Boolean?, usbSelected: Boolean, usbAllowed: Boolean,
    link: AdapterLinkCheck? = null, requireBleCheck: Boolean = false,
): AdapterIssue? {
    if (draft.adapter.isBlank() && !draft.transportChosen && draft.page in setOf(DonglePage.OVERVIEW, DonglePage.TYPE)) return AdapterIssue.CHOOSE_TYPE
    val local = when (draft.transport) {
        "classic", "ble" -> bluetoothAccessIssue(phone, restricted) ?: when {
            pairPending || phone.bond == BluetoothDevice.BOND_BONDING -> AdapterIssue.PAIRING_UNKNOWN
            !BluetoothReadiness.validAddress(draft.address) -> AdapterIssue.CHOOSE_BLUETOOTH
            draft.transport == "classic" && phone.bond == BluetoothDevice.BOND_NONE -> AdapterIssue.NOT_PAIRED
            draft.transport == "classic" && !phone.paired -> AdapterIssue.BLUETOOTH_UNKNOWN
            draft.transport == "ble" && requireBleCheck && link == null -> AdapterIssue.CHECK_BLE
            else -> null
        }
        "tcp", "udp" -> when {
            wifi.enabled == false -> AdapterIssue.WIFI_OFF
            wifi.connected == false -> AdapterIssue.WIFI_NETWORK
            !draft.wifiAcknowledged -> AdapterIssue.WIFI_CONFIRM
            !TaskReadiness.tcpConfigured(draft.host, draft.port.toIntOrNull() ?: 0) -> AdapterIssue.WIFI_ENDPOINT
            else -> null
        }
        "usb" -> when {
            draft.usbPending != null -> AdapterIssue.USB_PENDING
            usbAttached == null -> AdapterIssue.USB_UNKNOWN
            !usbAttached -> AdapterIssue.USB_MISSING
            !usbSelected -> AdapterIssue.USB_SELECT
            !usbAllowed -> AdapterIssue.USB_ACCESS
            else -> null
        }
        else -> AdapterIssue.CHOOSE_TYPE
    }
    return local ?: AdapterIssue.CONNECTION_FAILED.takeIf { link == AdapterLinkCheck.FAILED }
}

internal fun adapterLinkRecovery(transport: String): String = when (transport) {
    "classic", "ble" -> "Check the adapter’s power and range. If another OBD app or phone is connected, disconnect it there and try again."
    "tcp", "udp" -> "Check the adapter’s power, Wi-Fi network, IP address and port. If another app is connected, disconnect it and try again."
    else -> "Check the USB cable and adapter power. Close any app using the USB adapter and try again."
}
