package com.bluegrain.garageaid

import android.bluetooth.BluetoothDevice
import org.junit.Assert.*
import org.junit.Test

class TaskReadinessTest {
    @Test fun permissionNeverEstablishesBluetoothPowerOrScanReadiness() {
        for (power in BluetoothPower.entries.filter { it != BluetoothPower.ON }) {
            val ready = BluetoothReadiness(power, true, true, "AA:BB:CC:DD:EE:FF", BluetoothDevice.BOND_NONE)
            assertFalse(ready.canScan); assertFalse(ready.canPair)
        }
        assertFalse(BluetoothReadiness(BluetoothPower.ON, false, true, "", null).canScan)
        assertFalse(BluetoothReadiness(BluetoothPower.ON, true, false, "", null).canScan)
        assertTrue(BluetoothReadiness(BluetoothPower.ON, true, null, "", null).canScan)
    }
    @Test fun unknownPairingIsNotUnpairedOrPermissionToPairAgain() {
        val base = BluetoothReadiness(BluetoothPower.ON, true, null, "AA:BB:CC:DD:EE:FF", null)
        assertFalse(base.paired); assertFalse(base.canPair)
        assertFalse(base.copy(bond = BluetoothDevice.BOND_BONDING).canPair)
        assertFalse(base.copy(address = "invented", bond = BluetoothDevice.BOND_NONE).canPair)
        assertTrue(base.copy(bond = BluetoothDevice.BOND_NONE).canPair)
        assertTrue(base.copy(bond = BluetoothDevice.BOND_BONDED).paired)
    }
    @Test fun recordingRequiresKnownPeakSpaceAndDoesNotBecomeReadyAfterInsufficientCleanup() {
        val required = RecordingSpace.required(120, 200)
        assertTrue(required > 600 * RecordingSpace.MIB)
        assertFalse(RecordingSpace(null, required).ready)
        assertFalse(RecordingSpace((86 + 184) * RecordingSpace.MIB, required).ready)
        assertFalse(RecordingSpace(required - 1, required).ready)
        assertTrue(RecordingSpace(required, required).ready)
    }
    @Test fun tcpSetupValidationDoesNotResolveHostnamesOrOpenConnections() {
        assertTrue(TaskReadiness.tcpConfigured("192.168.0.10", 35000))
        for (host in listOf("", "adapter.local", "999.1.1.1", "127.0.0.1:80")) assertFalse(TaskReadiness.tcpConfigured(host, 35000))
        assertFalse(TaskReadiness.tcpConfigured("192.168.0.10", 0))
    }
}
