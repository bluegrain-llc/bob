package com.bluegrain.garageaid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Instant

internal data class ObdEvent(val observedAt: String, val protocol: Int, val request: String, val text: String)
internal data class ObdRead(val events: List<ObdEvent>, val interrupted: Boolean)

/** Deliberate, finite standard-emissions snapshot. No caller-supplied commands. */
internal object ObdReader {
    // Service 04/08, OEM sessions, coding and adapter persistent parameters are absent.
    internal val requests = listOf("0101", "0105", "010C", "010D", "010F", "0110", "0111",
        "0120", "0140", "0160", "0900", "0902", "0904", "0906", "03", "07",
        "020200", "020500", "020C00", "020D00")

    suspend fun snapshot(host: String, port: Int, progress: (Int) -> Unit = {}): ObdRead = withContext(Dispatchers.IO) {
        require(host.isNotBlank() && host.length <= 253 && host.none { it.isWhitespace() } && port in 1..65535)
        val context = currentCoroutineContext()
        Socket().use { socket ->
            // DNS-free literals keep connect and cancellation bounded; adapters use local IP addresses.
            require(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(host) && host.split('.').all { it.toInt() in 0..255 }) {
                "Enter the adapter IPv4 address"
            }
            socket.connect(InetSocketAddress(host, port), 3000)
            socket.soTimeout = 250
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val sessionDeadline = System.nanoTime() + 90_000_000_000L
            fun exchange(command: String): String {
                context.ensureActive()
                if (input.available() != 0) throw IOException("Unexpected adapter data. Reconnect the adapter")
                output.write((command + "\r").toByteArray(Charsets.US_ASCII)); output.flush()
                val deadline = minOf(sessionDeadline, System.nanoTime() + 8_000_000_000L)
                val reply = StringBuilder()
                while (System.nanoTime() < deadline) {
                    context.ensureActive()
                    val byte = try { input.read() } catch (_: SocketTimeoutException) { continue }
                    if (byte < 0) throw IOException("The adapter disconnected")
                    if (byte == '>'.code) {
                        if (input.available() != 0) throw IOException("Unexpected data after the adapter response")
                        return reply.toString()
                    }
                    if (byte !in 9..13 && byte !in 32..126) throw IOException("Invalid adapter response format")
                    reply.append(byte.toChar())
                    if (reply.length > 8192) throw IOException("The adapter response is too long")
                }
                throw IOException("The adapter timed out")
            }
            for (command in listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATSP0")) {
                val lines = exchange(command).split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() && it != command }
                if (lines != listOf("OK")) throw IOException("The adapter does not support setting $command")
            }
            val discovery = exchange("0100")
            val protocolReply = exchange("ATDPN").trim().uppercase()
            val protocol = protocolReply.removePrefix("A").toIntOrNull(16)
                ?.takeIf { it in 1..9 } ?: throw IOException("Vehicle protocol could not be identified")
            val events = mutableListOf(ObdEvent(Instant.now().toString(), protocol, "0100", discovery))
            progress(events.size)
            try {
                for (request in requests + if (protocol >= 6) listOf("0A") else emptyList()) {
                    val reply = exchange(request)
                    events += ObdEvent(Instant.now().toString(), protocol, request, reply)
                    progress(events.size)
                    // Error/NO DATA is retained as evidence, never converted to zero or "healthy".
                    if (reply.trim() == "?" || "BUFFER FULL" in reply.uppercase()) return@withContext ObdRead(events, true)
                }
                ObdRead(events, false)
            } catch (e: IOException) {
                context.ensureActive()
                ObdRead(events, true)
            }
        }
    }
}
