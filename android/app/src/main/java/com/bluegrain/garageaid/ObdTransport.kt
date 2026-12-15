package com.bluegrain.garageaid

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference

internal open class ObdTransportException(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class ObdBleDiscoveryException(cause: IOException) : ObdTransportException("Could not discover BLE services", cause)

/** Each open starts a fresh link. Setup recovery can restart before any vehicle request. */
internal interface ObdConnector {
    val transport: String? get() = null
    val phoneBluetooth: PhoneBluetoothTarget? get() = null
    val description: String
    val protocols: IntRange get() = 1..9
    suspend fun open(): ObdLink
}
internal interface ObdLink : Closeable {
    fun available(): Int
    fun pollReceived(): Int?
    suspend fun read(): Int
    suspend fun write(bytes: ByteArray)
}
internal interface ObdConfigurableLink : ObdLink {
    fun services(): List<Map<String, Any?>>
    suspend fun configure(options: Map<String, Any?>)
}

/** One command datagram to a configured unicast peer. No discovery or retransmission. */
internal class ObdUdpConnector(private val host: String, private val port: Int,
    private val bindSocket: (java.net.DatagramSocket, java.net.InetAddress) -> Unit) : ObdConnector {
    override val description = "User-selected WiCAN PRO Wi-Fi UDP endpoint, unverified"
    override val transport = "wifi.udp"
    override suspend fun open(): ObdLink = withContext(Dispatchers.IO) {
        require(TaskReadiness.tcpConfigured(host, port)) { "Enter the adapter IPv4 address and port" }
        val address = java.net.InetAddress.getByAddress(host.split('.').map { it.toInt().toByte() }.toByteArray())
        require(!address.isMulticastAddress && !address.isAnyLocalAddress)
        val socket = java.net.DatagramSocket(null)
        try {
            bindSocket(socket, address)
            socket.connect(InetSocketAddress(address, port))
            object : ObdLink {
                private val pending = ArrayDeque<Int>()
                private fun receive(timeout: Int) {
                    val bytes = ByteArray(4097)
                    val packet = java.net.DatagramPacket(bytes, bytes.size)
                    socket.soTimeout = timeout
                    socket.receive(packet)
                    if (packet.length !in 1..4096) throw ObdTransportException("Invalid adapter datagram size")
                    for (i in 0 until packet.length) pending.addLast(bytes[i].toInt() and 255)
                }
                override fun available(): Int {
                    if (pending.isEmpty() && !socket.isClosed) try { receive(1) } catch (_: SocketTimeoutException) { }
                    return pending.size
                }
                override fun pollReceived(): Int? = if (available() == 0) null else pending.removeFirst()
                override suspend fun read(): Int {
                    if (pending.isEmpty()) receive(100)
                    return pending.removeFirst()
                }
                override suspend fun write(bytes: ByteArray) {
                    require(bytes.size in 2..64 && bytes.last() == '\r'.code.toByte())
                    socket.send(java.net.DatagramPacket(bytes, bytes.size))
                }
                override fun close() = socket.close()
            }
        } catch (error: Throwable) { socket.close(); throw error }
    }
}
internal class ObdTcpConnector(private val host: String, private val port: Int,
    private val bindSocket: ((Socket, java.net.InetAddress) -> Unit)? = null) : ObdConnector {
    override val description = "User-configured ELM-compatible TCP endpoint, unverified"
    override suspend fun open(): ObdLink = withContext(Dispatchers.IO) {
        require(port in 1..65535 && Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(host) && host.split('.').all { it.toInt() in 0..255 }) {
            "Enter the adapter IPv4 address and port"
        }
        val socket = Socket()
        try {
            currentCoroutineContext().ensureActive()
            val address = java.net.InetAddress.getByAddress(host.split('.').map { it.toInt().toByte() }.toByteArray())
            bindSocket?.invoke(socket, address)
            socket.connect(InetSocketAddress(address, port), 3000)
            socket.soTimeout = 100
            val input = socket.getInputStream(); val output = socket.getOutputStream()
            object : ObdLink {
                private val receiveLock = Any()
                private val retained = ArrayDeque<Int>()
                private var closed = false
                override fun available() = synchronized(receiveLock) {
                    retained.size + if (closed) 0 else input.available()
                }
                override fun pollReceived(): Int? = synchronized(receiveLock) {
                    if (retained.isNotEmpty()) retained.removeFirst()
                    else if (!closed && input.available() > 0) input.read().takeIf { it >= 0 } else null
                }
                override suspend fun read(): Int = synchronized(receiveLock) {
                    if (retained.isNotEmpty()) retained.removeFirst()
                    else {
                        if (closed) throw ObdTransportException("TCP connection is closed")
                        input.read()
                    }
                }
                override suspend fun write(bytes: ByteArray) {
                    boundedBluetooth({ close() }, 3000, "TCP write timed out. Reconnect the adapter") { output.write(bytes); output.flush() }
                }
                override fun close() = synchronized(receiveLock) {
                    if (closed) return@synchronized
                    try {
                        // Preserve a bounded prefix before socket shutdown unblocks output.
                        // The broker's maximum wire response is 65536 bytes.
                        while (retained.size < 65536 && input.available() > 0) {
                            val byte = input.read()
                            if (byte < 0) break
                            retained.addLast(byte)
                        }
                    } catch (_: IOException) { /* A disconnected socket can still have a retained prefix. */ }
                    finally { closed = true; socket.close() }
                }
            }
        } catch (error: Throwable) { socket.close(); throw error }
    }
}

/** Bounded callback-to-reader queue; disconnect preserves the already received prefix. */
internal class ObdBytePipe(private val capacity: Int = 16 * 1024) {
    private val bytes = ArrayDeque<Int>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var failure: IOException? = null
    @Synchronized fun available() = bytes.size
    @Synchronized fun poll(): Int? = if (bytes.isEmpty()) null else bytes.removeFirst()
    @Synchronized fun receive(packet: ByteArray) {
        if (failure != null || packet.isEmpty()) return
        for (byte in packet) {
            if (bytes.size == capacity) {
                fail(ObdTransportException("Bluetooth response queue overflow. Reconnect the adapter"))
                return
            }
            bytes.addLast(byte.toInt() and 255)
        }
        wake.trySend(Unit)
    }
    suspend fun read(): Int {
        val until = System.nanoTime() + 100_000_000L
        while (true) {
            synchronized(this) {
                poll()?.let { return it }
                failure?.let { throw it }
            }
            // Only a wake token can race cancellation; payload stays in the synchronized queue.
            val remaining = (until - System.nanoTime()) / 1_000_000
            if (remaining <= 0 || withTimeoutOrNull(remaining) { wake.receive(); true } != true) throw SocketTimeoutException()
        }
    }
    @Synchronized fun fail(error: IOException = ObdTransportException("The Bluetooth adapter disconnected")) {
        if (failure == null) failure = error
        wake.trySend(Unit)
    }
}

internal object ObdCxProfile {
    const val ID = "obdlink_cx_fff0"
    const val SERVICE = "0000fff0-0000-1000-8000-00805f9b34fb"
    const val NOTIFY = "0000fff1-0000-1000-8000-00805f9b34fb"
    const val WRITE = "0000fff2-0000-1000-8000-00805f9b34fb"
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"
    fun validate(notifyProperties: Int, writeProperties: Int, hasCccd: Boolean) {
        if (notifyProperties and 0x10 == 0 || writeProperties and 0x08 == 0 || !hasCccd)
            throw ObdTransportException("Unsupported BLE adapter: the OBDLink CX profile needs FFF1 notifications, its CCCD and FFF2 acknowledged writes")
    }
}

/** Serial GATT operations; failed/missing callbacks cannot silently authorize the next step. */
internal class ObdGattEvents {
    private val events = Channel<Pair<String, Int>>(16)
    private val failure = AtomicReference<IOException?>(null)
    fun event(kind: String, status: Int) {
        if (failure.get() != null) return
        if (!events.trySend(kind to status).isSuccess) fail(ObdTransportException("Bluetooth callback queue overflow"))
    }
    fun fail(error: IOException) {
        if (failure.compareAndSet(null, error)) events.close(error)
    }
    suspend fun await(kind: String, timeoutMillis: Long = 12_000) {
        failure.get()?.let { throw it }
        val event = withTimeoutOrNull(timeoutMillis) { events.receive() }
        failure.get()?.let { throw it }
        val error = when {
            event == null -> ObdTransportException("Bluetooth $kind timed out. Pair the adapter and retry")
            event.first != kind || event.second != 0 -> ObdTransportException("Bluetooth $kind failed (${event.first}, ${event.second}). Reconnect the adapter")
            else -> null
        }
        if (error != null) { fail(error); throw error }
    }
}

internal interface ObdGattDriver : Closeable {
    val desiredMtu: Int get() = 23
    val packetBytes: Int get() = 20
    fun requestMtu(): Boolean = false
    fun services(): List<Map<String, Any?>> = emptyList()
    fun select(options: Map<String, Any?>): Unit = throw ObdTransportException("BLE configuration unsupported")
    val events: ObdGattEvents
    val pipe: ObdBytePipe
    fun begin(): Boolean
    fun discover(): Boolean
    fun prepareProfile()
    fun subscribe(): Boolean
    fun write(bytes: ByteArray): Boolean
}

/** Same handshake and ATT fragmentation for the Android driver and simulated GATT. */
internal class ObdGattLink(private val driver: ObdGattDriver) : ObdConfigurableLink {
    private var prepared = false
    suspend fun connect(discoverOnly: Boolean = false) {
        if (!driver.begin()) throw ObdTransportException("Could not open BLE adapter")
        driver.events.await("connect")
        try {
            if (!driver.discover()) throw ObdTransportException("Could not discover BLE services")
            driver.events.await("services")
        } catch (failure: IOException) {
            throw ObdBleDiscoveryException(failure)
        }
        if (!discoverOnly) prepare()
    }
    private suspend fun prepare() {
        driver.prepareProfile()
        if (!driver.subscribe()) throw ObdTransportException("BLE subscription failed. Pair the adapter and retry")
        driver.events.await("subscribe")
        if (driver.desiredMtu > 23) {
            if (!driver.requestMtu()) throw ObdTransportException("BLE MTU negotiation unavailable")
            driver.events.await("mtu")
        }
        prepared = true
    }
    override fun services() = driver.services()
    override suspend fun configure(options: Map<String, Any?>) {
        check(!prepared) { "BLE layout is already configured" }; driver.select(options); prepare()
    }
    override fun available() = driver.pipe.available()
    override fun pollReceived() = driver.pipe.poll()
    override suspend fun read() = driver.pipe.read()
    override suspend fun write(bytes: ByteArray) {
        check(prepared) { "Configure the BLE layout before writing" }
        // Default ATT MTU is 23: acknowledged writes carry at most 20 bytes.
        for (part in bytes.toList().chunked(driver.packetBytes.coerceIn(20,512))) {
            if (!driver.write(part.toByteArray())) throw ObdTransportException("Could not write the BLE command")
            driver.events.await("write")
        }
    }
    override fun close() {
        driver.events.fail(ObdTransportException("BLE connection closed")); driver.pipe.fail()
        driver.close()
    }
}

internal suspend fun <T : Any> boundedBluetooth(close: () -> Unit, timeout: Long = 12_000,
    timeoutMessage: String = "Bluetooth operation timed out. Reconnect the adapter", action: () -> T): T =
    withTimeoutOrNull(timeout) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { runCatching(close) }
            thread(name = "obd-bluetooth-operation", isDaemon = true) {
                try { continuation.resume(action()) } catch (error: Exception) { continuation.resumeWithException(error) }
            }
        }
    } ?: throw ObdTransportException(timeoutMessage)

internal class ObdStreamLink(private val input: java.io.InputStream, private val output: java.io.OutputStream,
    private val closeConnection: () -> Unit) : ObdLink {
    private val pipe = ObdBytePipe()
    init {
        thread(name = "obd-bluetooth-reader", isDaemon = true) {
            try {
                val buffer = ByteArray(1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    pipe.receive(buffer.copyOf(count))
                }
                pipe.fail()
            } catch (error: IOException) { pipe.fail(error) }
        }
    }
    override fun available() = pipe.available()
    override fun pollReceived() = pipe.poll()
    override suspend fun read() = pipe.read()
    override suspend fun write(bytes: ByteArray) {
        // Some SPP adapters acknowledge a command before their vehicle interface
        // is ready for the next one. A short gap also applies after the reset
        // banner; issuing the setup back-to-back can make ISO discovery fail.
        kotlinx.coroutines.delay(100)
        boundedBluetooth(closeConnection, 3000) { output.write(bytes); output.flush() }
    }
    override fun close() { pipe.fail(); runCatching(closeConnection) }
}
