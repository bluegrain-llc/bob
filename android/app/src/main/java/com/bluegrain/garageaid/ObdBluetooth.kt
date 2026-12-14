package com.bluegrain.garageaid

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.io.IOException
import java.util.UUID

internal data class ObdBluetoothDevice(
    val address: String, val name: String, val paired: Boolean,
    val type: Int = BluetoothDevice.DEVICE_TYPE_UNKNOWN, val advertisesSupportedService: Boolean = false,
) {
    val transport get() = if (type == BluetoothDevice.DEVICE_TYPE_LE ||
        type != BluetoothDevice.DEVICE_TYPE_CLASSIC && advertisesSupportedService) "ble" else "classic"
}

internal data class ObdBluetoothScan(val devices: List<ObdBluetoothDevice>, val partial: Boolean)
internal object ObdBluetoothPolicy {
    fun permissions(api: Int, scan: Boolean): Array<String> = if (api >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    else if (scan) arrayOf(Manifest.permission.ACCESS_FINE_LOCATION) else emptyArray()
}

@SuppressLint("MissingPermission")
internal object ObdBluetooth {
    fun permitted(context: Context, scan: Boolean = false) = ObdBluetoothPolicy.permissions(Build.VERSION.SDK_INT, scan)
        .all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    fun adapter(context: Context): BluetoothAdapter {
        if (!permitted(context)) throw ObdTransportException("Allow Nearby devices access in OBD settings")
        return context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }
            ?: throw ObdTransportException("Enable Bluetooth in Android settings, then retry")
    }
    private fun row(device: BluetoothDevice) = ObdBluetoothDevice(device.address, device.name?.take(64) ?: "Unnamed adapter", device.bondState == BluetoothDevice.BOND_BONDED, device.type)
    fun paired(context: Context) = adapter(context).bondedDevices.map(::row).sortedBy { it.name }.take(64)
    fun isPaired(context: Context, address: String) =
        adapter(context).getRemoteDevice(address).bondState == BluetoothDevice.BOND_BONDED
    suspend fun pair(context: Context, address: String) {
        val device = adapter(context).getRemoteDevice(address)
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) throw ObdTransportException("Android could not start pairing. Open Bluetooth settings")
        withTimeoutOrNull(30_000) {
            var observedBonding = device.bondState == BluetoothDevice.BOND_BONDING
            while (device.bondState != BluetoothDevice.BOND_BONDED) {
                if (device.bondState == BluetoothDevice.BOND_BONDING) observedBonding = true
                else if (observedBonding) break
                delay(100)
            }
        } ?: throw ObdTransportException("Pairing timed out. Complete pairing in Android settings and retry")
        if (device.bondState != BluetoothDevice.BOND_BONDED) throw ObdTransportException("Pairing was declined or failed. You can retry in Android settings")
    }
    suspend fun scanBoth(context: Context): ObdBluetoothScan {
        val rows = linkedMapOf<String, ObdBluetoothDevice>()
        var failure: Exception? = null
        var completed = 0
        // Classic and LE scans share the radio. Finish one before starting the other.
        for (ble in listOf(false, true)) {
            try {
                scan(context, ble).forEach { device ->
                    if (rows[device.address]?.advertisesSupportedService != true) rows[device.address] = device
                }
                completed++
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = error
            }
        }
        if (completed == 0) throw requireNotNull(failure)
        return ObdBluetoothScan(rows.values.sortedBy { it.name }, completed < 2)
    }

    suspend fun scan(context: Context, ble: Boolean): List<ObdBluetoothDevice> {
        if (!permitted(context, true)) throw ObdTransportException("Allow Bluetooth discovery permission first")
        val adapter = adapter(context)
        val rows = linkedMapOf<String, ObdBluetoothDevice>()
        var accessLost = false
        fun add(device: BluetoothDevice, supportedService: Boolean = false) {
            try {
                synchronized(rows) {
                    val previous = rows[device.address]
                    if (rows.size < 64 || previous != null) {
                        rows[device.address] = row(device).copy(
                            advertisesSupportedService = supportedService || previous?.advertisesSupportedService == true,
                        )
                    }
                }
            } catch (_: SecurityException) { synchronized(rows) { accessLost = true } }
        }
        if (ble) {
            val scanner = adapter.bluetoothLeScanner ?: throw ObdTransportException("BLE scanning is unavailable on this phone")
            var failure: Int? = null
            fun addResult(result: ScanResult) {
                val supported = result.scanRecord?.serviceUuids.orEmpty().any { it.uuid.toString() == ObdCxProfile.SERVICE }
                add(result.device, supported)
            }
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) { addResult(result) }
                override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach(::addResult) }
                override fun onScanFailed(code: Int) { synchronized(rows) { failure = code } }
            }
            try { scanner.startScan(callback); delay(8000) }
            finally { runCatching { scanner.stopScan(callback) } }
            synchronized(rows) { failure?.let { throw ObdTransportException("Bluetooth scan failed ($it). Retry after closing other scanners") } }
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    @Suppress("DEPRECATION") val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (intent.action == BluetoothDevice.ACTION_FOUND && device != null) add(device)
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
            try {
                adapter.cancelDiscovery()
                if (!adapter.startDiscovery()) throw ObdTransportException("Bluetooth discovery could not start. Retry in Android settings")
                delay(12_000)
            } finally { runCatching { adapter.cancelDiscovery() }; context.unregisterReceiver(receiver) }
        }
        return synchronized(rows) {
            if (accessLost) throw ObdTransportException("Bluetooth permission was removed. Allow access and scan again")
            rows.values.sortedBy { it.name }
        }
    }
}

@SuppressLint("MissingPermission")
internal class ObdBluetoothConnector(private val context: Context, private val address: String, private val ble: Boolean,
    private val bleProfile: ObdDriverProfile? = null, private val scriptDiscovery: Boolean = false,
    private val expectedMapping: ObdBleMapping? = null) : ObdConnector {
    override val transport get() = if (ble) "ble.gatt" else "classic.spp"
    override val description = if (ble) "User-selected ${bleProfile?.label ?: "OBDLink CX BLE FFF0"} profile, unverified" else "User-selected ELM-compatible Bluetooth Classic SPP profile, unverified"
    override val protocols get() = if (ble) bleProfile?.protocols ?: (3..9) else 1..9
    override suspend fun open(): ObdLink = withContext(Dispatchers.IO) {
        require(BluetoothAdapter.checkBluetoothAddress(address)) { "Select a Bluetooth adapter address" }
        val adapter = ObdBluetooth.adapter(context)
        adapter.cancelDiscovery()
        val device = adapter.getRemoteDevice(address)
        if (ble) {
            val link = ObdGattLink(AndroidObdGattDriver(context, device, bleProfile, expectedMapping))
            try { link.connect(scriptDiscovery); link } catch (error: Throwable) { link.close(); throw error }
        } else {
            if (device.type == BluetoothDevice.DEVICE_TYPE_LE) throw ObdTransportException("This is a BLE device. Select the supported BLE profile instead")
            if (device.bondState != BluetoothDevice.BOND_BONDED) throw ObdTransportException("Pair this adapter first using the Pair button or Android Bluetooth settings")
            val socket = device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805f9b34fb"))
            try {
                boundedBluetooth(socket::close) { socket.connect() }
                ObdStreamLink(socket.inputStream, socket.outputStream, socket::close)
            } catch (error: Throwable) { runCatching { socket.close() }; throw error }
        }
    }
}

@SuppressLint("MissingPermission")
private class AndroidObdGattDriver(private val context: Context, private val device: BluetoothDevice,
    private val profile: ObdDriverProfile?, private val expectedMapping: ObdBleMapping?) : ObdGattDriver {
    override var desiredMtu = 23; private set
    override var packetBytes = 20; private set
    override fun requestMtu() = gatt?.requestMtu(desiredMtu) == true
    override fun services(): List<Map<String, Any?>> {
        val services = checkNotNull(gatt).services
        require(services.size <= 32 && services.sumOf { it.characteristics.size } <= 128) { "BLE service inventory exceeds limit" }
        return services.map { service -> mapOf("uuid" to service.uuid.toString(), "characteristics" to service.characteristics.map { c ->
            mapOf("uuid" to c.uuid.toString(), "properties" to c.properties,
                "cccd" to (c.getDescriptor(UUID.fromString(ObdCxProfile.CCCD)) != null)) }) }
    }
    override fun select(options: Map<String, Any?>) {
        require(options.keys == setOf("service_uuid", "notify_uuid", "write_uuid", "notify_mode", "write_mode", "mtu"))
        fun uuid(key: String): String = (options[key] as String).also { require(it.length == 36 && UUID.fromString(it).toString() == it) }
        val standard = ObdBleMapping(profile?.service ?: ObdCxProfile.SERVICE,
            profile?.notify ?: ObdCxProfile.NOTIFY, profile?.write ?: ObdCxProfile.WRITE)
        val requested = ObdBleMapping(uuid("service_uuid"), uuid("notify_uuid"), uuid("write_uuid"))
        require(requested == standard || requested == expectedMapping && obdBleMapping(services()) == requested) {
            "BLE characteristics must match the reviewed adapter profile"
        }
        require(options["notify_mode"] == "notification" && options["write_mode"] == "acknowledged") {
            "BLE write mode must match the reviewed adapter profile"
        }
        mapping = requested
        desiredMtu = com.bluegrain.obdscript.Json.integer(options["mtu"]).also { require(it in 23..517) }.toInt()
    }
    private var mapping: ObdBleMapping? = null
    private val serviceId get() = mapping?.service ?: profile?.service ?: ObdCxProfile.SERVICE
    private val notifyId get() = mapping?.notify ?: profile?.notify ?: ObdCxProfile.NOTIFY
    private val writeId get() = mapping?.write ?: profile?.write ?: ObdCxProfile.WRITE
    override val pipe = ObdBytePipe()
    override val events = ObdGattEvents()
    private var gatt: BluetoothGatt? = null
    private var writer: BluetoothGattCharacteristic? = null
    private var notifications: BluetoothGattCharacteristic? = null
    private var cccd: BluetoothGattDescriptor? = null
    private val listener = object : BluetoothGattCallback() {
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) packetBytes = (mtu - 3).coerceIn(20,512)
            events.event("mtu", status)
        }
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                fail(ObdTransportException("BLE disconnected ($status). Pair or reconnect the adapter"))
            } else if (state == BluetoothProfile.STATE_CONNECTED) events.event("connect", status)
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.event("services", status) }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid.toString() == ObdCxProfile.CCCD && descriptor.characteristic.uuid.toString() == notifyId) events.event("subscribe", status)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid.toString() == writeId) events.event("write", status)
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid.toString() == notifyId) pipe.receive(value)
        }
        @Deprecated("Android 12 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && characteristic.uuid.toString() == notifyId) {
                @Suppress("DEPRECATION") val value = characteristic.value
                if (value != null) pipe.receive(value.copyOf())
            }
        }
    }
    override fun begin(): Boolean {
        gatt = device.connectGatt(context, false, listener, BluetoothDevice.TRANSPORT_LE)
        return gatt != null
    }
    override fun discover() = gatt?.discoverServices() == true
    override fun prepareProfile() {
        val connection = gatt ?: throw ObdTransportException("BLE is disconnected")
        val service = connection.getService(UUID.fromString(serviceId)) ?: throw ObdTransportException("Unsupported BLE adapter: service $serviceId is missing")
        val notify = service.getCharacteristic(UUID.fromString(notifyId)) ?: throw ObdTransportException("Unsupported BLE adapter: notification characteristic $notifyId is missing")
        val write = service.getCharacteristic(UUID.fromString(writeId)) ?: throw ObdTransportException("Unsupported BLE adapter: write characteristic $writeId is missing")
        val descriptor = notify.getDescriptor(UUID.fromString(ObdCxProfile.CCCD))
        val notifyFlag = BluetoothGattCharacteristic.PROPERTY_NOTIFY
        val writeFlag = BluetoothGattCharacteristic.PROPERTY_WRITE
        if (notify.properties and notifyFlag == 0 || write.properties and writeFlag == 0 || descriptor == null)
            throw ObdTransportException("BLE characteristics do not support the requested modes")
        writer = write; notifications = notify; cccd = descriptor
    }
    override fun subscribe(): Boolean {
        val connection = gatt ?: return false
        val notify = notifications ?: return false
        val descriptor = cccd ?: return false
        if (!connection.setCharacteristicNotification(notify, true)) return false
        val enabled = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= 33) connection.writeDescriptor(descriptor, enabled) == BluetoothStatusCodes.SUCCESS
        else {
            @Suppress("DEPRECATION") descriptor.value = enabled
            @Suppress("DEPRECATION") connection.writeDescriptor(descriptor)
        }
    }
    override fun write(bytes: ByteArray): Boolean {
        val connection = gatt ?: return false
        val characteristic = writer ?: return false
        val mode = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        return if (Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(characteristic, bytes, mode) == BluetoothStatusCodes.SUCCESS
        else {
            @Suppress("DEPRECATION") characteristic.value = bytes
            characteristic.writeType = mode
            @Suppress("DEPRECATION") connection.writeCharacteristic(characteristic)
        }
    }
    private fun fail(error: IOException) { events.fail(error); pipe.fail(error) }
    override fun close() {
        fail(ObdTransportException("BLE connection closed"))
        val connection = gatt; gatt = null; writer = null
        runCatching { connection?.disconnect() }; runCatching { connection?.close() }
    }
}
