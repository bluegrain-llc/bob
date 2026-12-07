package com.bluegrain.garageaid

import android.Manifest
import android.bluetooth.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID

@android.annotation.SuppressLint("MissingPermission")
internal class HeadsetConnection(private val context: Context, val address: String) : AutoCloseable {
    private val operations = Mutex()
    private var gatt: BluetoothGatt? = null
    private var write: BluetoothGattCharacteristic? = null
    private val callbacks = Channel<Pair<String, Int>>(16)
    private val notifications = Channel<Pair<Boolean, HeadsetProtocol.Packet>>(128)
    private val flags = MutableStateFlow<List<Int>?>(null)
    private val disconnected = MutableStateFlow(false)
    private val control = HeadsetProtocol.Decoder()
    private val files = HeadsetProtocol.Decoder(true)
    @Volatile private var ready = false
    private val listener = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                val error = IOException("The headset disconnected. Turn it on and repeat the command")
                callbacks.close(error); notifications.close(error); ready = false; disconnected.value = true
            } else if (state == BluetoothProfile.STATE_CONNECTED) callbacks.trySend("connect" to status)
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { callbacks.trySend("services" to status) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { callbacks.trySend("mtu" to status) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { callbacks.trySend("descriptor" to status) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { callbacks.trySend("write" to status) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { changed(c, value) }
        @Deprecated("Android 12 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) { if (Build.VERSION.SDK_INT < 33) changed(c, c.value.copyOf()) }
    }
    private fun changed(c: BluetoothGattCharacteristic, value: ByteArray) {
        try {
            val file = c.uuid == uuid(0xaa15)
            if (!file && c.uuid != uuid(0xaa14)) return
            for (packet in (if (file) files else control).feed(value)) {
                if (!file && packet.command == 0x45 && packet.payload.size >= 3) flags.value = packet.payload.map { it.toInt() and 255 }
                check(notifications.trySend(file to packet).isSuccess) { "The headset queue is full" }
            }
        } catch (e: Exception) { callbacks.close(e); notifications.close(e); ready = false; disconnected.value = true }
    }
    private suspend fun await(kind: String) = withTimeout(12_000) {
        val result = callbacks.receive()
        check(result.first == kind && result.second == BluetoothGatt.GATT_SUCCESS) { "The headset rejected the Bluetooth command: $kind (${result.second})" }
    }
    suspend fun connect() = operations.withLock {
        check(BuildConfig.HEADSET_ENABLED) { "Headset support is disabled" }
        if (ready) return@withLock
        check(hasPermission(context)) { "Allow nearby devices access for the headset" }
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        check(adapter != null && adapter.isEnabled) { "Enable Bluetooth" }
        val device = adapter.bondedDevices.firstOrNull { it.address == address }
            ?: error("Pair the headset in Bluetooth settings first")
        try {
            val connection = checkNotNull(device.connectGatt(context, false, listener, BluetoothDevice.TRANSPORT_LE)) { "Could not connect the headset" }
            gatt = connection; await("connect")
            check(connection.discoverServices()) { "Could not read headset services" }; await("services")
            val service = checkNotNull(connection.getService(uuid(0xaa12))) { "This headset does not support the E12/GlassX camera" }
            write = checkNotNull(service.getCharacteristic(uuid(0xaa13))) { "The headset camera is unavailable" }
            if (connection.requestMtu(512)) await("mtu")
            for (id in listOf(0xaa14, 0xaa15)) {
                val characteristic = checkNotNull(service.getCharacteristic(uuid(id))) { "No headset camera channel" }
                check(connection.setCharacteristicNotification(characteristic, true)) { "Could not enable headset responses" }
                val descriptor = checkNotNull(characteristic.getDescriptor(uuid(0x2902))) { "No headset camera notifications" }
                val enabled = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                val success = if (Build.VERSION.SDK_INT >= 33) connection.writeDescriptor(descriptor, enabled) == BluetoothStatusCodes.SUCCESS
                    else { @Suppress("DEPRECATION") descriptor.value = enabled; @Suppress("DEPRECATION") connection.writeDescriptor(descriptor) }
                check(success) { "Could not enable headset notifications" }; await("descriptor")
            }
            ready = true
        } catch (e: Exception) { close(); throw e }
    }
    suspend fun send(id: Int, vararg values: Int) = operations.withLock {
        check(ready) { "The headset is not connected" }
        val connection = checkNotNull(gatt); val characteristic = checkNotNull(write)
        val packet = HeadsetProtocol.command(id, *values)
        val type = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val success = if (Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(characteristic, packet, type) == BluetoothStatusCodes.SUCCESS
            else { @Suppress("DEPRECATION") characteristic.value = packet; characteristic.writeType = type; @Suppress("DEPRECATION") connection.writeCharacteristic(characteristic) }
        check(success) { "Could not send the headset command" }; await("write")
    }
    suspend fun response(vararg commands: Int): HeadsetProtocol.Packet = withTimeout(15_000) {
        while (true) {
            val (file, packet) = notifications.receive()
            if (!file && packet.command in commands) return@withTimeout packet
        }
        @Suppress("UNREACHABLE_CODE") error("No headset response")
    }
    suspend fun videoEnded() { combine(flags, disconnected) { state, lost -> lost || state?.getOrNull(2) == 0 }.first { it } }
    suspend fun state(index: Int, enabled: Boolean) = withTimeout(15_000) {
        // A physical button or firmware limit can stop video before GarageAid sends stop.
        if (index == 2 && !enabled && flags.value?.getOrNull(2) == 0) return@withTimeout
        while (true) {
            val packet = response(0x45)
            if (packet.payload.size > index && (packet.payload[index].toInt() == 1) == enabled) return@withTimeout
        }
    }
    fun discardNotifications() { while (notifications.tryReceive().isSuccess) { /* old unsolicited state */ } }
    suspend fun photoBytes(): ByteArray = withTimeout(15_000) {
        val photo = HeadsetProtocol.Photo()
        while (true) {
            val (file, packet) = notifications.receive()
            if (file) photo.accept(packet)?.let { return@withTimeout it }
        }
        @Suppress("UNREACHABLE_CODE") error("No headset photo")
    }
    override fun close() {
        ready = false; disconnected.value = true
        val connection = gatt; gatt = null; write = null
        runCatching { connection?.disconnect() }; connection?.close()
        callbacks.close(); notifications.close()
    }
    companion object {
        fun uuid(short: Int): UUID = UUID.fromString("%08x-0000-1000-8000-00805f9b34fb".format(short))
        fun hasPermission(context: Context) = BuildConfig.HEADSET_ENABLED && (Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        fun devices(context: Context): List<Pair<String, String>> {
            if (!hasPermission(context)) return emptyList()
            return context.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
                .filter { it.name?.startsWith("E12", true) == true }.map { "headset:${it.address}" to "Headset ${it.name}" }
        }
    }
}
