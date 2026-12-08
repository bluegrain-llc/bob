package com.bluegrain.garageaid

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.StatFs
import androidx.core.content.ContextCompat

internal enum class BluetoothPower { UNSUPPORTED, PERMISSION_REQUIRED, OFF, TURNING_ON, ON, UNKNOWN }
internal data class BluetoothReadiness(
    val power: BluetoothPower, val scanPermission: Boolean, val locationEnabled: Boolean?,
    val address: String, val bond: Int?, val checkedAt: Long = System.currentTimeMillis(),
) {
    val canScan get() = power == BluetoothPower.ON && scanPermission && locationEnabled != false
    val canPair get() = power == BluetoothPower.ON && validAddress(address) && bond == BluetoothDevice.BOND_NONE
    val paired get() = bond == BluetoothDevice.BOND_BONDED
    companion object {
        fun validAddress(address: String) = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}").matches(address)
    }
}
enum class RecoveryTask { OBD, CAMERA, STORAGE, VOICE, NETWORK }
data class RecoveryRequest(
    val task: RecoveryTask, val target: String = "", val id: String = java.util.UUID.randomUUID().toString(),
    val session: String? = null, val message: String? = null, val checkedAt: Long = System.currentTimeMillis(),
    val reviewed: Boolean = false,
)

/** Permitted observations only. None of these checks start a scan, connection or capture. */
internal object TaskReadiness {
    fun tcpConfigured(host: String, port: Int) = port in 1..65535 && Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(host) && host.split('.').all { it.toInt() in 0..255 }
    @SuppressLint("MissingPermission")
    fun bluetooth(context: Context, address: String): BluetoothReadiness {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val allowed = ObdBluetooth.permitted(context)
        val power = when {
            adapter == null -> BluetoothPower.UNSUPPORTED
            !allowed -> BluetoothPower.PERMISSION_REQUIRED
            else -> runCatching { when (adapter.state) {
                BluetoothAdapter.STATE_ON -> BluetoothPower.ON
                BluetoothAdapter.STATE_TURNING_ON -> BluetoothPower.TURNING_ON
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> BluetoothPower.OFF
                else -> BluetoothPower.UNKNOWN
            } }.getOrDefault(BluetoothPower.UNKNOWN)
        }
        val location = if (Build.VERSION.SDK_INT == 30) runCatching {
            context.getSystemService(LocationManager::class.java).isLocationEnabled
        }.getOrNull() else null
        val bond = if (power == BluetoothPower.ON && BluetoothReadiness.validAddress(address))
            runCatching { adapter!!.getRemoteDevice(address).bondState }.getOrNull() else null
        return BluetoothReadiness(power, ObdBluetooth.permitted(context, true), location, address, bond)
    }

    fun microphoneAllowed(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun storage(context: Context, prefs: GarageAidPreferences) = RecordingSpace(
        runCatching { StatFs(context.filesDir.absolutePath).availableBytes }.getOrNull(),
        RecordingSpace.required(prefs.recordingSeconds, prefs.recordingMiB),
    )
}

internal data class RecordingSpace(val available: Long?, val required: Long) {
    val ready get() = available != null && available >= required
    companion object {
        const val MIB = 1024L * 1024
        const val RESERVE = 32 * MIB
        // Keep temporary raw video, PCM, encoded audio and the final mux in the budget.
        fun required(seconds: Int, limitMiB: Int): Long =
            limitMiB.coerceIn(5, 200) * 3L * MIB + seconds.coerceIn(5, 120) * 48_000L + RESERVE
    }
}
