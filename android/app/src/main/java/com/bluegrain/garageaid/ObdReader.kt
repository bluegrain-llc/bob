package com.bluegrain.garageaid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Instant

internal data class ObdEvent(val observedAt: String, val protocol: Int, val request: String, val text: String)
internal data class ObdSetupEvent(val observedAt: String, val command: String, val text: String, val complete: Boolean)
internal data class ObdRead(val events: List<ObdEvent>, val interrupted: Boolean,
    val selectedEcu: ObdEcu? = null, val results: List<ObdResult> = emptyList(),
    val setupEvents: List<ObdSetupEvent> = emptyList(), val failure: String? = null,
    val discoveredProtocol: Int? = null)

/** Finite functional reads; selection filters complete response addresses, never unions ECUs. */
internal object ObdReader {
    internal val requests = listOf("0101", "0900", "0902", "0904", "0906", "03", "07",
        "020200", "020500", "020C00", "020D00")

    private class Session(val socket: Socket, val active: () -> Unit, val commandMillis: Long) {
        val deadline = System.nanoTime() + 90_000_000_000L
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        var unfinished = ""
        var received = 0
        fun exchange(command: String): String {
            unfinished = ""
            active()
            if (received >= 16 * 1024) throw IOException("The capture reached its size limit")
            if (System.nanoTime() >= deadline) throw IOException("The capture timed out")
            if (input.available() != 0) throw IOException("Unexpected adapter data. Reconnect the adapter")
            unfinished = ""
            output.write((command + "\r").toByteArray(Charsets.US_ASCII)); output.flush()
            val until = minOf(deadline, System.nanoTime() + commandMillis * 1_000_000)
            val reply = StringBuilder()
            try {
                while (System.nanoTime() < until) {
                    active()
                    val byte = try { input.read() } catch (_: SocketTimeoutException) { continue }
                    if (byte < 0) throw IOException("The adapter disconnected")
                    if (byte == '>'.code) {
                        if (input.available() != 0) throw IOException("Unexpected data after the adapter response")
                        return reply.toString()
                    }
                    if (byte !in 9..13 && byte !in 32..126) throw IOException("Invalid adapter response format")
                    if (reply.length >= 8192) throw IOException("The adapter response is too long")
                    reply.append(byte.toChar()); received++
                }
                throw IOException("The adapter timed out")
            } finally { unfinished = reply.toString() }
        }
        fun setup(trace: MutableList<ObdSetupEvent> = mutableListOf()): Pair<Int, String> {
            fun setupExchange(command: String): String {
                var complete = false
                try { return exchange(command).also { complete = true } }
                finally { trace += ObdSetupEvent(Instant.now().toString(), command, unfinished, complete) }
            }
            for (command in listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATSP0")) {
                val lines = setupExchange(command).split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() && it != command }
                if (lines != listOf("OK")) throw IOException("The adapter does not support setting $command")
            }
            val discovery = setupExchange("0100")
            val protocol = setupExchange("ATDPN").trim().uppercase().removePrefix("A").toIntOrNull(16)
                ?.takeIf { it in 1..9 } ?: throw IOException("Vehicle protocol could not be identified")
            return protocol to discovery
        }
    }
    private suspend fun <T> connection(host: String, port: Int, commandMillis: Long, block: suspend (Session) -> T): T = withContext(Dispatchers.IO) {
        require(port in 1..65535 && Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(host) && host.split('.').all { it.toInt() in 0..255 }) {
            "Enter the adapter IPv4 address and port"
        }
        val context = currentCoroutineContext()
        Socket().use { socket ->
            context.ensureActive()
            socket.connect(InetSocketAddress(host, port), 3000)
            socket.soTimeout = 100
            block(Session(socket, { context.ensureActive() }, commandMillis))
        }
    }
    suspend fun discover(host: String, port: Int, onRetained: suspend (ObdRead) -> Unit = {},
        commandMillis: Long = 8000): ObdDiscovery = connection(host, port, commandMillis) { session ->
        val trace = mutableListOf<ObdSetupEvent>()
        var protocol: Int? = null
        var interrupted = true
        var failure: String? = null
        try {
            val (detected, text) = session.setup(trace)
            protocol = detected
            val ecus = ObdPlan.replies(text, detected, "0100").map { ObdEcu(detected, it.ecu) }.distinct()
                .filter { ObdPlan.bitmap(text, it, 0) != null }.take(16)
            interrupted = false
            ObdDiscovery(detected, ecus)
        } catch (error: IOException) { failure = error.message; throw error }
        finally {
            if (trace.isNotEmpty()) withContext(NonCancellable) {
                onRetained(ObdRead(emptyList(), interrupted,
                    results = ObdPlan.metrics.map { ObdResult(it.request, "not_attempted") },
                    setupEvents = trace.toList(), failure = failure, discoveredProtocol = protocol))
            }
        }
    }

    suspend fun snapshot(host: String, port: Int, ecu: ObdEcu,
        progress: (String) -> Unit = {}, onRetained: suspend (ObdRead) -> Unit = {},
        commandMillis: Long = 8000): ObdRead = connection(host, port, commandMillis) { session ->
        val events = mutableListOf<ObdEvent>()
        val setupEvents = mutableListOf<ObdSetupEvent>()
        var failure: String? = null
        val results = ObdPlan.metrics.associate { it.request to ObdResult(it.request, "not_attempted") }.toMutableMap()
        var interrupted = true
        fun result() = ObdRead(events.toList(), interrupted, ecu, results.values.toList(), setupEvents.toList(), failure)
        try {
            val (protocol, discovery) = session.setup(setupEvents)
            events += ObdEvent(Instant.now().toString(), protocol, "0100", discovery)
            if (protocol != ecu.protocol) throw IOException("Vehicle protocol changed. Discover ECUs again")
            suspend fun read(request: String): String {
                progress("ECU ${ecu.address} · $request · ${events.size} replies retained")
                val text = try { session.exchange(request) } catch (e: Exception) {
                    events += ObdEvent(Instant.now().toString(), protocol, request, session.unfinished)
                    throw e
                }
                events += ObdEvent(Instant.now().toString(), protocol, request, text)
                if (text.trim() == "?" || "BUFFER FULL" in text.uppercase()) throw IOException("Adapter rejected the read")
                return text
            }
            val bitmaps = mutableMapOf<Int, Long>()
            ObdPlan.bitmap(discovery, ecu, 0)?.let { bitmaps[0] = it }
            for (base in listOf(32, 64)) {
                if (bitmaps[base - 32]?.and(1L) != 1L) break
                val text = read("01%02X".format(base))
                val bitmap = ObdPlan.bitmap(text, ecu, base) ?: break
                bitmaps[base] = bitmap
            }
            for (metric in ObdPlan.metrics) {
                val supported = ObdPlan.advertised(bitmaps, metric.request.drop(2).toInt(16))
                results[metric.request] = when (supported) {
                    false -> ObdResult(metric.request, "unsupported")
                    null -> ObdResult(metric.request, "support_unknown")
                    true -> {
                        val index = events.size
                        results[metric.request] = ObdResult(metric.request, "interrupted", index)
                        val text = read(metric.request)
                        ObdResult(metric.request, ObdPlan.status(text, ecu, metric), index)
                    }
                }
            }
            for (request in requests + if (protocol >= 6) listOf("0A") else emptyList()) read(request)
            interrupted = false
            result()
        } catch (error: IOException) { failure = error.message ?: "The read was interrupted"; result() }
        finally {
            // Cancellation cannot erase completed evidence or the unfinished reply.
            if (events.isNotEmpty() || setupEvents.isNotEmpty()) withContext(NonCancellable) { onRetained(result()) }
        }
    }
}
