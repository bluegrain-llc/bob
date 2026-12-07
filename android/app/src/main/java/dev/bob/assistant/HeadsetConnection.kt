package dev.bob.assistant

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
                val error = IOException("Гарнитура отключилась. Включите её и повторите команду")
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
                check(notifications.trySend(file to packet).isSuccess) { "Очередь гарнитуры переполнена" }
            }
        } catch (e: Exception) { callbacks.close(e); notifications.close(e); ready = false; disconnected.value = true }
    }
    private suspend fun await(kind: String) = withTimeout(12_000) {
        val result = callbacks.receive()
        check(result.first == kind && result.second == BluetoothGatt.GATT_SUCCESS) { "Гарнитура отклонила Bluetooth-команду: $kind (${result.second})" }
    }
    suspend fun connect() = operations.withLock {
        check(BuildConfig.HEADSET_ENABLED) { "Поддержка гарнитуры отключена" }
        if (ready) return@withLock
        check(hasPermission(context)) { "Разрешите доступ к устройствам поблизости для гарнитуры" }
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        check(adapter != null && adapter.isEnabled) { "Включите Bluetooth" }
        val device = adapter.bondedDevices.firstOrNull { it.address == address }
            ?: error("Сначала выполните сопряжение гарнитуры в настройках Bluetooth")
        try {
            val connection = checkNotNull(device.connectGatt(context, false, listener, BluetoothDevice.TRANSPORT_LE)) { "Не удалось подключить гарнитуру" }
            gatt = connection; await("connect")
            check(connection.discoverServices()) { "Не удалось прочитать службы гарнитуры" }; await("services")
            val service = checkNotNull(connection.getService(uuid(0xaa12))) { "Эта гарнитура не поддерживает камеру E12/GlassX" }
            write = checkNotNull(service.getCharacteristic(uuid(0xaa13))) { "Камера гарнитуры недоступна" }
            if (connection.requestMtu(512)) await("mtu")
            for (id in listOf(0xaa14, 0xaa15)) {
                val characteristic = checkNotNull(service.getCharacteristic(uuid(id))) { "Нет канала камеры гарнитуры" }
                check(connection.setCharacteristicNotification(characteristic, true)) { "Не удалось включить ответы гарнитуры" }
                val descriptor = checkNotNull(characteristic.getDescriptor(uuid(0x2902))) { "Нет уведомлений камеры гарнитуры" }
                val enabled = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                val success = if (Build.VERSION.SDK_INT >= 33) connection.writeDescriptor(descriptor, enabled) == BluetoothStatusCodes.SUCCESS
                    else { @Suppress("DEPRECATION") descriptor.value = enabled; @Suppress("DEPRECATION") connection.writeDescriptor(descriptor) }
                check(success) { "Не удалось включить уведомления гарнитуры" }; await("descriptor")
            }
            ready = true
        } catch (e: Exception) { close(); throw e }
    }
    suspend fun send(id: Int, vararg values: Int) = operations.withLock {
        check(ready) { "Гарнитура не подключена" }
        val connection = checkNotNull(gatt); val characteristic = checkNotNull(write)
        val packet = HeadsetProtocol.command(id, *values)
        val type = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val success = if (Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(characteristic, packet, type) == BluetoothStatusCodes.SUCCESS
            else { @Suppress("DEPRECATION") characteristic.value = packet; characteristic.writeType = type; @Suppress("DEPRECATION") connection.writeCharacteristic(characteristic) }
        check(success) { "Не удалось отправить команду гарнитуре" }; await("write")
    }
    suspend fun response(vararg commands: Int): HeadsetProtocol.Packet = withTimeout(15_000) {
        while (true) {
            val (file, packet) = notifications.receive()
            if (!file && packet.command in commands) return@withTimeout packet
        }
        @Suppress("UNREACHABLE_CODE") error("Нет ответа гарнитуры")
    }
    suspend fun videoEnded() { combine(flags, disconnected) { state, lost -> lost || state?.getOrNull(2) == 0 }.first { it } }
    suspend fun state(index: Int, enabled: Boolean) = withTimeout(15_000) {
        // A physical button or firmware limit can stop video before Bob sends stop.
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
        @Suppress("UNREACHABLE_CODE") error("Нет фото гарнитуры")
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
                .filter { it.name?.startsWith("E12", true) == true }.map { "headset:${it.address}" to "Гарнитура ${it.name}" }
        }
    }
}
