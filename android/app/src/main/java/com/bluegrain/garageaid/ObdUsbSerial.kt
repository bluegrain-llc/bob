package com.bluegrain.garageaid

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal data class ObdUsbProfile(val id: String, val product: Int, val label: String)
internal object ObdUsbProfiles {
    val all = listOf(ObdUsbProfile("ftdi_6001", 0x6001, "FTDI FT232R-compatible"),
        ObdUsbProfile("ftdi_6015", 0x6015, "FTDI FT-X-compatible"))
    val baudRates = listOf(115200, 38400, 9600)
    fun find(vendor: Int, product: Int, classes: List<Int>): ObdUsbProfile? =
        if (vendor == 0x0403 && classes == listOf(0xff)) all.firstOrNull { it.product == product } else null
    fun controls(baud: Int) = listOf(Triple(0, 0, 1), Triple(1, 0x0303, 1), Triple(2, 0, 1),
        Triple(3, divisor(baud), 0), Triple(4, 8, 1), Triple(9, 16, 1))
    // FTDI's 3 MHz base clock, encoded eighth-divisors for these three UART rates.
    fun divisor(baud: Int) = when (baud) { 115200 -> 26; 38400 -> 0xc04e; 9600 -> 0x4138
        else -> throw ObdTransportException("Unsupported USB baud rate. Choose 115200, 38400 or 9600") }
}

internal data class ObdUsbIdentity(val name: String, val deviceId: Int, val vendor: Int, val product: Int)
internal data class ObdUsbRow(val identity: ObdUsbIdentity, val label: String, val profile: ObdUsbProfile?, val permitted: Boolean)

/** Every open owns one selected interface; camera and composite interfaces are excluded. */
internal interface ObdUsbSerialDriver : Closeable {
    suspend fun configure(baud: Int)
    /** One full-speed packet (at most 64 bytes), including its two FTDI status bytes; null is a bounded timeout. */
    fun readPacket(): ByteArray?
    fun write(bytes: ByteArray): Int
}

internal class ObdUsbSerialLink(private val driver: ObdUsbSerialDriver) : ObdLink {
    private val pipe = ObdBytePipe()
    private val closed = AtomicBoolean(false)
    private val failure = AtomicReference<IOException?>(null)
    private var terminalByte: Int? = null
    private fun fail(error: IOException) { failure.compareAndSet(null, error); pipe.fail(error) }
    init {
        thread(name = "obd-usb-reader", isDaemon = true) {
            try {
                while (!closed.get()) {
                    val packet = driver.readPacket() ?: continue
                    if (packet.size !in 2..64) throw ObdTransportException("Invalid FTDI USB packet. Reconnect the adapter")
                    val terminal = when {
                        packet[1].toInt() and 0x1e != 0 -> ObdTransportException("USB serial overrun, parity, framing or break error. Check the selected baud rate")
                        pipe.available() + packet.size - 2 > 16 * 1024 -> ObdTransportException("USB response queue overflow. Reconnect the adapter")
                        else -> null
                    }
                    // Latch failure before publishing a damaged packet's payload/prompt.
                    if (terminal != null) failure.compareAndSet(null, terminal)
                    pipe.receive(packet.copyOfRange(2, packet.size))
                    if (terminal != null) { pipe.fail(terminal); return@thread }
                }
            } catch (error: IOException) { fail(error) }
            catch (_: Exception) { fail(ObdTransportException("USB access was lost. Reconnect and grant access again")) }
        }
    }
    override fun available() = pipe.available() + if (terminalByte == null) 0 else 1
    override fun pollReceived(): Int? = terminalByte?.also { terminalByte = null } ?: pipe.poll()
    override suspend fun read(): Int {
        failure.get()?.let { throw it }
        val byte = pipe.read()
        failure.get()?.let { terminalByte = byte; throw it }
        return byte
    }
    override suspend fun write(bytes: ByteArray) {
        currentCoroutineContext().ensureActive()
        failure.get()?.let { throw it }
        if (closed.get()) throw ObdTransportException("USB connection is closed")
        if (driver.write(bytes) != bytes.size) throw ObdTransportException("USB write was incomplete. Reconnect the adapter")
        currentCoroutineContext().ensureActive()
    }
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            fail(ObdTransportException("USB adapter disconnected or connection closed"))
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
