package com.bluegrain.garageaid

import android.bluetooth.BluetoothDevice
import org.junit.Assert.*
import org.junit.Test

class ObdAdapterStatusTest {
    private val address = "AA:BB:CC:DD:EE:FF"
    private val paired = BluetoothReadiness(BluetoothPower.ON, true, null, address, BluetoothDevice.BOND_BONDED)
    private val wifi = AdapterWifi(true, true)

    @Test fun bluetoothTypeUsesDeviceAndServiceObservation() {
        assertEquals("classic", ObdBluetoothDevice(address, "CX", true, BluetoothDevice.DEVICE_TYPE_CLASSIC).transport)
        assertEquals("ble", ObdBluetoothDevice(address, "ELM327", false, BluetoothDevice.DEVICE_TYPE_LE).transport)
        assertEquals("ble", ObdBluetoothDevice(address, "Adapter", false, BluetoothDevice.DEVICE_TYPE_DUAL, true).transport)
        val choices = if (BuildConfig.OBD_TRIALS_ENABLED) listOf("classic", "tcp", "udp", "usb")
            else listOf("classic", "tcp", "usb")
        assertEquals(choices, DongleTransport.connectionChoices.map { it.id })
    }

    @Test fun bluetoothRecoveryReportsTheCurrentBlockBeforeALastFailure() {
        val draft = DongleDraft(adapter = "Test adapter", address = address, transportChosen = true)
        fun issue(phone: BluetoothReadiness, restricted: Boolean = false, pending: Boolean = false) =
            adapterIssue(draft, phone, restricted, wifi, pending, false, false, false, AdapterLinkCheck.FAILED)

        assertEquals(AdapterIssue.BLUETOOTH_OFF, issue(paired.copy(power = BluetoothPower.OFF)))
        assertEquals(AdapterIssue.BLUETOOTH_ACCESS, issue(paired.copy(power = BluetoothPower.PERMISSION_REQUIRED)))
        assertEquals(AdapterIssue.BLUETOOTH_LOCATION_ACCESS, issue(paired.copy(scanPermission = false, locationEnabled = true)))
        assertEquals(AdapterIssue.BLUETOOTH_LOCATION, issue(paired.copy(locationEnabled = false)))
        assertEquals(AdapterIssue.BLUETOOTH_RESTRICTED, issue(paired, restricted = true))
        assertEquals(AdapterIssue.NOT_PAIRED, issue(paired.copy(bond = BluetoothDevice.BOND_NONE)))
        assertEquals(AdapterIssue.PAIRING_UNKNOWN, issue(paired.copy(bond = BluetoothDevice.BOND_NONE), pending = true))
        assertEquals(AdapterIssue.CONNECTION_FAILED, issue(paired))
        assertNull(adapterIssue(draft, paired, false, wifi, false, false, false, false))
    }

    @Test fun wifiAndUsbRequireCurrentObservations() {
        val tcp = DongleDraft(transport = "tcp", adapter = "Wi-Fi adapter", host = "192.168.0.10", wifiAcknowledged = true)
        assertEquals(AdapterIssue.WIFI_OFF, adapterIssue(tcp, paired, false, AdapterWifi(false, false), false, false, false, false))
        assertEquals(AdapterIssue.WIFI_NETWORK, adapterIssue(tcp, paired, false, AdapterWifi(true, false), false, false, false, false))
        assertEquals(AdapterIssue.WIFI_ENDPOINT, adapterIssue(tcp.copy(host = ""), paired, false, wifi, false, false, false, false))
        val usb = DongleDraft(transport = "usb", adapter = "FTDI adapter")
        assertEquals(AdapterIssue.USB_MISSING, adapterIssue(usb, paired, false, wifi, false, false, false, false))
        assertEquals(AdapterIssue.USB_SELECT, adapterIssue(usb, paired, false, wifi, false, true, false, false))
        assertEquals(AdapterIssue.USB_ACCESS, adapterIssue(usb, paired, false, wifi, false, true, true, false))
        assertNull(adapterIssue(usb, paired, false, wifi, false, true, true, true))
    }
}
