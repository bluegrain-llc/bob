package com.bluegrain.garageaid

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException

internal data class ObdUsbProfile(val id: String, val product: Int, val label: String)
internal data class ObdUsbEndpoint(val type: Int, val direction: Int, val packetSize: Int)
internal object ObdUsbProfiles {
    const val CDC_ACM = "cdc_acm"
    val all = listOf(ObdUsbProfile("ftdi_6001", 0x6001, "FTDI FT232R-compatible"),
        ObdUsbProfile("ftdi_6015", 0x6015, "FTDI FT-X-compatible"))
    val baudRates = listOf(115200, 38400, 9600)
    fun find(vendor: Int, product: Int, classes: List<Int>, endpoints: List<ObdUsbEndpoint>): ObdUsbProfile? {
        val bulk = endpoints.filter { it.type == 2 }
        val geometry = bulk.size == 2 && bulk.all { it.packetSize == 64 } && bulk.map { it.direction }.toSet() == setOf(0, 0x80)
        return if (vendor == 0x0403 && classes == listOf(0xff) && geometry) all.firstOrNull { it.product == product } else null
    }
    fun cdc(product: Int, classes: List<Int>, controlSubclass: Int, endpoints: List<ObdUsbEndpoint>): ObdUsbProfile? {
        val bulk = endpoints.filter { it.type == 2 }
        if (classes != listOf(2, 10) || controlSubclass != 2 || endpoints.size != 2 ||
            bulk.size != 2 || bulk.map { it.direction }.toSet() != setOf(0, 0x80) ||
            bulk.any { it.packetSize !in setOf(8, 16, 32, 64, 512) }) return null
        return ObdUsbProfile(CDC_ACM, product, "USB CDC/ACM serial")
    }
    fun lineCoding(baud: Int): ByteArray {
        require(baud in baudRates)
        return java.nio.ByteBuffer.allocate(7).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(baud).put(0).put(0).put(8).array()
    }
    fun controls(baud: Int) = listOf(Triple(0, 0, 1), Triple(1, 0x0303, 1), Triple(2, 0, 1),
        Triple(3, divisor(baud), 0), Triple(4, 8, 1), Triple(9, 16, 1))
    // FTDI's 3 MHz base clock, encoded eighth-divisors for these three UART rates.
    fun divisor(baud: Int) = when (baud) { 115200 -> 26; 38400 -> 0xc04e; 9600 -> 0x4138
        else -> throw ObdTransportException("Unsupported USB baud rate. Choose 115200, 38400 or 9600") }
}

internal data class ObdUsbIdentity(val name: String, val deviceId: Int, val vendor: Int, val product: Int)
internal data class ObdUsbInterfaceDescriptor(val interfaceClass: Int, val subclass: Int, val protocol: Int,
    val endpoints: List<ObdUsbEndpoint>)
internal data class ObdUsbRow(val identity: ObdUsbIdentity, val label: String, val profile: ObdUsbProfile?, val permitted: Boolean,
    val interfaces: List<ObdUsbInterfaceDescriptor> = emptyList())

/** Every open owns one selected interface; camera and composite interfaces are excluded. */
internal interface ObdUsbSerialDriver : Closeable {
    val ftdiStatusBytes: Boolean get() = true
    suspend fun configure(baud: Int)
    /** A bounded packet, including status bytes for FTDI; null is a timeout. */
    fun readPacket(timeoutMillis: Int = 100): ByteArray?
    fun write(bytes: ByteArray): Int
}

/** USB payload and its terminal error become visible in one synchronized transaction. */
internal class ObdUsbInbox(private val capacity: Int = 16 * 1024, private val ftdi: Boolean = true) {
    private val bytes = ArrayDeque<Int>()
    private var failure: IOException? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Synchronized fun available() = bytes.size
    @Synchronized fun failed() = failure != null
    @Synchronized fun poll(): Int? = if (bytes.isEmpty()) null else bytes.removeFirst()
    @Synchronized fun check() { failure?.let { throw it } }
    @Synchronized fun receive(packet: ByteArray) {
        if (failure != null) return
        if (packet.size !in (if (ftdi) 2..64 else 1..512)) {
            fail(ObdTransportException("Invalid USB serial packet. Reconnect the adapter")); return
        }
        for (index in (if (ftdi) 2 else 0) until packet.size) {
            if (bytes.size == capacity) {
                fail(ObdTransportException("USB response queue overflow. Reconnect the adapter")); return
            }
            bytes.addLast(packet[index].toInt() and 255)
        }
        if (ftdi && packet[1].toInt() and 0x1e != 0)
            fail(ObdTransportException("USB serial overrun, parity, framing or break error. Check the selected baud rate"))
        wake.trySend(Unit)
    }
    @Synchronized fun fail(error: IOException) { if (failure == null) failure = error; wake.trySend(Unit) }
    suspend fun read(): Int {
        val until = System.nanoTime() + 100_000_000L
        while (true) {
            synchronized(this) {
                failure?.let { throw it }
                poll()?.let { return it }
            }
            val remaining = (until - System.nanoTime()) / 1_000_000
            if (remaining <= 0 || withTimeoutOrNull(remaining) { wake.receive(); true } != true) throw SocketTimeoutException()
        }
    }
}

/** Publishes late registrations into a closed owner by closing them immediately. */
internal class ObdUsbLease(private val closeConnection: () -> Unit) : Closeable {
    private val resources = mutableListOf<Closeable>()
    private var closed = false
    @Synchronized fun check() { if (closed) throw ObdTransportException("USB adapter detached. Reconnect and select it again") }
    @Synchronized fun publish(resource: Closeable) { if (closed) resource.close() else resources.add(resource) }
    @Synchronized fun claim(action: () -> Boolean, release: () -> Unit) {
        check()
        if (!action()) throw ObdTransportException("USB serial interface is busy. Close its other app and retry")
        publish(Closeable(release))
    }
    override fun close() {
        val owned = synchronized(this) {
            if (closed) return
            closed = true
            resources.toList().also { resources.clear() }
        }
        // Each cleanup is attempted even when a receiver or interface release fails.
        try { owned.forEach { runCatching { it.close() } } } finally { closeConnection() }
    }
}

/** USB polling and payload publication stay on the acquisition IO coroutine, without a separate producer. */
internal class ObdUsbSerialLink(private val driver: ObdUsbSerialDriver) : ObdLink {
    private val inbox = ObdUsbInbox(ftdi = driver.ftdiStatusBytes)
    private val closed = AtomicBoolean(false)
    private fun receive(timeoutMillis: Int): Boolean {
        if (closed.get()) return false
        try {
            val packet = driver.readPacket(timeoutMillis) ?: return false
            inbox.receive(packet)
            return true
        }
        catch (error: IOException) { inbox.fail(error); throw error }
        catch (_: Exception) {
            val error = ObdTransportException("USB access was lost. Reconnect and grant access again")
            inbox.fail(error); throw error
        }
    }
    private fun pollPendingPackets() {
        if (inbox.available() != 0 || inbox.failed()) return
        // Skip at most 64 consecutive header-only packets; never hide queued data/error or spin indefinitely.
        repeat(64) {
            if (!receive(1) || inbox.available() != 0 || inbox.failed()) return
        }
        inbox.fail(ObdTransportException("Too many USB status packets. Reconnect the adapter"))
    }
    override fun available(): Int {
        pollPendingPackets()
        // A damaged packet remains drainable through pollReceived for evidence,
        // but must fail the bridge's normal available/read path before success.
        inbox.check()
        return inbox.available()
    }
    override fun pollReceived(): Int? {
        pollPendingPackets()
        return inbox.poll()
    }
    override suspend fun read(): Int {
        currentCoroutineContext().ensureActive()
        inbox.check()
        if (inbox.available() == 0) receive(100)
        // Publish any returned packet before observing cancellation.
        currentCoroutineContext().ensureActive()
        inbox.check()
        if (inbox.available() == 0) throw SocketTimeoutException()
        return inbox.read()
    }
    override suspend fun write(bytes: ByteArray) {
        currentCoroutineContext().ensureActive()
        inbox.check()
        if (closed.get()) throw ObdTransportException("USB connection is closed")
        if (driver.write(bytes) != bytes.size) throw ObdTransportException("USB write was incomplete. Reconnect the adapter")
        currentCoroutineContext().ensureActive()
    }
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            inbox.fail(ObdTransportException("USB adapter disconnected or connection closed"))
            driver.close()
        }
    }
}

internal data class ObdUsbPermissionEvent(val identity: ObdUsbIdentity, val granted: Boolean, val detached: Boolean = false)
internal interface ObdUsbPermissionHost {
    val identity: ObdUsbIdentity
    fun attached(): Boolean
    fun granted(): Boolean
    fun listen(receive: (ObdUsbPermissionEvent) -> Unit): Closeable
    fun request()
    fun cancel()
}
internal suspend fun grantObdUsb(host: ObdUsbPermissionHost, timeout: Long = 30_000) {
    var listener: Closeable? = null
    try {
        if (!host.attached()) throw ObdTransportException("The selected USB adapter disconnected. Select it again after reconnecting")
        if (host.granted()) return
        val result = kotlinx.coroutines.CompletableDeferred<ObdUsbPermissionEvent>()
        listener = host.listen { event -> if (event.identity == host.identity) result.complete(event) }
        if (!host.attached()) throw ObdTransportException("The selected USB adapter disconnected")
        host.request()
        val event = kotlinx.coroutines.withTimeoutOrNull(timeout) { result.await() }
            ?: throw ObdTransportException("USB permission timed out. Close any Android prompt, then select and grant access again")
        if (event.detached || !host.attached()) throw ObdTransportException("The selected USB adapter disconnected. Select it again after reconnecting")
        if (!event.granted || !host.granted()) throw ObdTransportException("USB access was denied. Tap Grant USB access to retry; your saved captures remain available")
    } finally { try { listener?.close() } finally { host.cancel() } }
}

/** An immutable permission PendingIntent carries its unique action, not USB fill-in extras. */
internal class ObdUsbPermissionRoute(private val action: String, private val selected: ObdUsbIdentity,
    private val granted: () -> Boolean) {
    fun event(receivedAction: String?, detached: ObdUsbIdentity? = null): ObdUsbPermissionEvent? = when {
        receivedAction == action -> ObdUsbPermissionEvent(selected, granted())
        detached != null -> ObdUsbPermissionEvent(detached, false, true)
        else -> null
    }
}

internal fun usbDetachAffectsAcquisition(transport: String, selected: ObdUsbIdentity?, detached: ObdUsbIdentity?) =
    transport == "usb" && detached != null && selected == detached

internal fun <T> findObdUsbAttachment(devices: Map<String, T>, selected: ObdUsbIdentity, identify: (T) -> ObdUsbIdentity): T =
    devices[selected.name]?.takeIf { identify(it) == selected }
        ?: throw ObdTransportException("The selected USB adapter disconnected. Reconnect and select it again")
