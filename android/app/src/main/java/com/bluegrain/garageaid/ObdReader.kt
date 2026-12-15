package com.bluegrain.garageaid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant

internal data class ObdEvent(val observedAt: String, val protocol: Int, val request: String, val text: String,
    val adapterEvidence: Map<String, Any?> = emptyMap())
internal data class ObdSetupEvent(val observedAt: String, val command: String, val text: String, val complete: Boolean,
    val adapterEvidence: Map<String, Any?> = emptyMap())
internal data class ObdRead(val events: List<ObdEvent>, val interrupted: Boolean,
    val selectedEcu: ObdEcu? = null, val results: List<ObdResult> = emptyList(),
    val setupEvents: List<ObdSetupEvent> = emptyList(), val failure: String? = null,
    val discoveredProtocol: Int? = null,
    val adapter: String = "User-configured ELM-compatible TCP endpoint, unverified")

internal data class ObdSetupReading(val ecu: ObdEcu, val metric: ObdMetric, val value: Double,
    val unit: String, val reply: String)
internal data class ObdSetupProbe(val protocol: Int, val vehicleReplied: Boolean,
    val metricAdvertised: Boolean, val reading: ObdSetupReading?)

/** Finite functional reads; selection filters complete response addresses, never unions ECUs. */
internal object ObdReader {
    internal val requests = listOf("0101", "0900", "0902", "0904", "0906", "03", "07",
        "020200", "020500", "020C00", "020D00")

    private val access = kotlinx.coroutines.sync.Mutex()
    private const val adapterSetupRetries = 2
    private class TrailingReplyData(command: String) : ObdTransportException(
        "The adapter sent extra data after replying to $command. Check the selected adapter profile and try again.")

    private class Session(private val connector: ObdConnector, val active: () -> Unit, val commandMillis: Long,
        private val onConnection: (Boolean) -> Unit) : Closeable {
        private var currentLink: ObdLink? = null
        val link: ObdLink get() = checkNotNull(currentLink)

        suspend fun open() {
            active()
            currentLink = connector.open()
            onConnection(true)
        }

        override fun close() {
            val closing = currentLink
            currentLink = null
            closing?.close()
        }

        fun event(protocol: Int, request: String, text: String) = ObdEvent(Instant.now().toString(), protocol, request, text,
            if (text.isEmpty()) emptyMap() else (link as? ObdCommandLink)?.evidence().orEmpty())
        var deadline = Long.MAX_VALUE
        var unfinished = ""
        var received = 0
        suspend fun exchange(command: String): String {
            val link = link
            if (link is ObdCommandLink) {
                active(); unfinished = ""
                if (received >= 16 * 1024 || System.nanoTime() >= deadline) throw IOException("The capture reached its limit")
                val remaining = minOf(commandMillis, ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1))
                try { return link.exchange(command, remaining).also {
                    val wire = link.evidence()["wire_reply_base64"] as? String
                    received += maxOf(it.length, wire?.let { raw -> java.util.Base64.getDecoder().decode(raw).size } ?: 0)
                } }
                finally { unfinished = link.unfinished }
            }
            unfinished = ""
            active()
            if (received >= 16 * 1024) throw IOException("The capture reached its size limit")
            if (System.nanoTime() >= deadline) throw IOException("The capture timed out")
            unfinished = ""
            val until = minOf(deadline, System.nanoTime() + commandMillis * 1_000_000)
            val reply = StringBuilder()
            var promptSeen = false
            var contiguous = true
            var postPromptFailure = false
            try {
                if (link.available() != 0) throw IOException("Unexpected adapter data. Reconnect the adapter")
                val remainingMillis = ((until - System.nanoTime()) / 1_000_000).coerceAtLeast(1)
                if (withTimeoutOrNull(remainingMillis) { link.write((command + "\r").toByteArray(Charsets.US_ASCII)); true } != true)
                    throw IOException("The adapter write timed out")
                while (System.nanoTime() < until) {
                    active()
                    val byte = try { link.read() } catch (_: SocketTimeoutException) { continue }
                    if (byte < 0) throw IOException("The adapter disconnected")
                    if (byte == '>'.code) {
                        promptSeen = true
                        try {
                            if (link.available() != 0) throw TrailingReplyData(command)
                        } catch (error: IOException) { postPromptFailure = true; throw error }
                        return reply.toString()
                    }
                    if (byte !in 9..13 && byte !in 32..126) {
                        contiguous = false
                        throw IOException("Invalid adapter response format")
                    }
                    if (reply.length >= 8192) throw IOException("The adapter response is too long")
                    reply.append(byte.toChar()); received++
                }
                throw IOException("The adapter timed out")
            } finally {
                // Preserve the separator when trailing data/status makes a complete frame fail.
                if (postPromptFailure && reply.length < 8192) reply.append('>')
                // A response can arrive before its GATT write acknowledgement or cancellation.
                while (contiguous && (!promptSeen || postPromptFailure) && reply.length < 8192) {
                    val byte = try { link.pollReceived() } catch (_: IOException) { null } ?: break
                    if (byte == '>'.code && !postPromptFailure) { promptSeen = true; break }
                    if (byte !in 9..13 && byte !in 32..126) break
                    reply.append(byte.toChar()); received++
                }
                unfinished = reply.toString()
            }
        }
        suspend fun setup(trace: MutableList<ObdSetupEvent> = mutableListOf()): Pair<Int, String> {
            deadline = System.nanoTime() + 90_000_000_000L
            val link = link
            if (link is ObdCommandLink) return link.initialize(trace)
            suspend fun setupExchange(command: String): String {
                var complete = false
                try { return exchange(command).also { complete = true } }
                finally { trace += ObdSetupEvent(Instant.now().toString(), command, unfinished, complete) }
            }
            for (attempt in 0..adapterSetupRetries) {
                try {
                    configureAdapter(::setupExchange)
                    break
                } catch (error: TrailingReplyData) {
                    // A prompt was received. Restart only adapter configuration, before any ECU request.
                    if (attempt == adapterSetupRetries) throw error
                    close()
                    onConnection(false)
                    delay(250)
                    open()
                    trace.clear()
                    received = 0
                }
            }
            val discovery = setupExchange("0100")
            if (discovery.contains("UNABLE TO CONNECT", ignoreCase = true)) {
                // Some adapters fail their automatic search despite a working
                // standard protocol. Only a definitive failed support probe may
                // enter this bounded search; timeouts never replay a command.
                for (candidate in listOf(3, 4, 5, 6, 7, 8, 9, 1, 2).filter { it in connector.protocols }) {
                    if (trace.size + 3 > 32) break // Reserve one complete bounded attempt.
                    val command = "ATSP${candidate.toString(16).uppercase()}"
                    val acknowledgement = setupExchange(command).split('\r', '\n').map { it.trim() }
                        .filter { it.isNotEmpty() && it != command }
                    if (acknowledgement != listOf("OK")) continue
                    val reply = setupExchange("0100")
                    if (reply.contains("UNABLE TO CONNECT", ignoreCase = true)) continue
                    val reported = setupExchange("ATDPN").trim().uppercase().removePrefix("A").toIntOrNull(16)
                    if (reported != candidate) continue
                    if (ObdPlan.replies(reply, candidate, "0100").any { row ->
                            ObdPlan.bitmap(reply, ObdEcu(candidate, row.ecu), 0) != null })
                        return candidate to reply
                }
                throw ObdTransportException("The dongle responded, but could not connect to the vehicle. Check ignition and close other diagnostic apps, then retry.")
            }
            val protocol = setupExchange("ATDPN").trim().uppercase().removePrefix("A").toIntOrNull(16)
                ?.takeIf { it in 1..9 } ?: throw IOException("Vehicle protocol could not be identified")
            return protocol to discovery
        }

        private suspend fun configureAdapter(exchange: suspend (String) -> String) {
            // ATD only restores defaults and can leave the vehicle interface unable to initialize.
            val reset = exchange("ATZ").split('\r', '\n').map { it.trim() }
                .filter { it.isNotEmpty() && it != "ATZ" }
            if (reset.isEmpty() || reset.any { line -> line == "?" ||
                    line.contains("ERROR", ignoreCase = true) || line.contains("UNABLE", ignoreCase = true) })
                throw IOException("The adapter did not complete its reset")
            for (command in listOf("ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATSP0")) {
                val lines = exchange(command).split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() && it != command }
                if (lines != listOf("OK")) throw IOException("The adapter does not support setting $command")
            }
        }
    }
    private suspend fun <T> connection(connector: ObdConnector, commandMillis: Long,
        idle: PhoneBluetoothTarget? = null, block: suspend (Session) -> T): T = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val target = idle ?: connector.phoneBluetooth
        if (idle == null) PhoneObdLink.releaseIdle()
        check(access.tryLock()) { "The OBD adapter is already in use" }
        var observation: PhoneObdLink.Observation? = null
        var connected = false
        try {
            observation = target?.let { PhoneObdLink.begin(it, context[kotlinx.coroutines.Job]) }
            Session(connector, { context.ensureActive() }, commandMillis) { isConnected ->
                connected = isConnected
                if (isConnected) observation?.connected() else observation?.report(ActivityPhase.CONNECTING)
            }.use { session ->
                session.open()
                block(session)
            }
        } finally {
            try { observation?.ended(connected, !context.isActive) }
            finally { access.unlock() }
        }
    }

    suspend fun holdBluetooth(connector: ObdConnector, target: PhoneBluetoothTarget) {
        connection(connector, 8000, idle = target) { session ->
            // Wait for link loss without sending any vehicle commands.
            while (session.link.read() >= 0) currentCoroutineContext().ensureActive()
        }
    }
    /** One command in flight; support remains separate for every complete response address. */
    suspend fun monitor(connector: ObdConnector, metrics: () -> List<ObdMetric>,
        sample: suspend (ObdEvent, ObdEcu?, String) -> Unit, cycles: Int = Int.MAX_VALUE,
        continueReading: () -> Boolean = { true }, includeFaults: Boolean = false,
        linkReady: () -> Unit = {}, metricFor: (ObdEcu, ObdMetric) -> ObdMetric = { _, metric -> metric }) = connection(connector, 8000) { session ->
        linkReady()
        val (protocol, initial) = session.setup()
        session.deadline = Long.MAX_VALUE
        require(protocol in connector.protocols)
        val ecus = ObdPlan.replies(initial, protocol, "0100").map { ObdEcu(protocol, it.ecu) }.distinct()
            .filter { ObdPlan.bitmap(initial, it, 0) != null }
        check(ecus.isNotEmpty()) { "No complete ECU support replies" }
        val support = ecus.associateWith { mutableMapOf<Int, Long>() }
        for (base in listOf(0, 32, 64)) {
            session.received = 0
            val request = "01%02X".format(base)
            val raw = try { if (base == 0) initial else session.exchange(request) } catch (error: Exception) {
                withContext(NonCancellable) { sample(session.event(protocol, request, session.unfinished), null, "interrupted") }
                throw error
            }
            sample(session.event(protocol, request, raw), null, "support_evidence")
            ecus.forEach { ecu -> if (base == 0 || support.getValue(ecu)[base - 32]?.and(1) == 1L)
                ObdPlan.bitmap(raw, ecu, base)?.let { support.getValue(ecu)[base] = it } }
            if (ecus.none { support.getValue(it)[base]?.and(1) == 1L }) break
        }
        if (includeFaults) {
            for (request in ObdBasicFaults.requests.filter { it != "0A" || protocol >= 6 }) {
                session.received = 0
                val raw = try { session.exchange(request) } catch (e: Exception) {
                    sample(session.event(protocol, request, session.unfinished), null, "interrupted")
                    throw e
                }
                val event = session.event(protocol, request, raw)
                ecus.forEach { ecu -> sample(event, ecu, "fault_reply_retained_unverified") }
            }
        }
        var remaining = cycles
        while (remaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val started = System.nanoTime()
            for (metric in metrics()) {
                val eligible = ecus.filter { ObdPlan.advertised(support.getValue(it), metric.request.drop(2).toInt(16)) == true }
                if (eligible.isEmpty()) {
                    sample(session.event(protocol, metric.request, ""), null, "unsupported_or_unknown")
                    continue
                }
                session.received = 0
                val raw = try { session.exchange(metric.request) } catch (e: Exception) {
                    sample(session.event(protocol, metric.request, session.unfinished), null, "interrupted")
                    throw e
                }
                val event = session.event(protocol, metric.request, raw)
                eligible.forEach { sample(event, it, ObdPlan.status(raw, it, metricFor(it, metric))) }
            }
            if(!continueReading()) break
            kotlinx.coroutines.delay((1000 - (System.nanoTime() - started) / 1_000_000).coerceAtLeast(10))
        }
    }

    suspend fun discover(host: String, port: Int, onRetained: suspend (ObdRead) -> Unit = {},
        commandMillis: Long = 8000) = discover(ObdTcpConnector(host, port), onRetained, commandMillis)

    /** Explicit foreground definition trial. One reviewed Service 01 request to the selected session. */
    suspend fun probeMetric(connector: ObdConnector, ecu: ObdEcu, metric: ObdMetric,
        retain: suspend (ObdRead) -> Unit): ObdEvent = connection(connector, 8000) { session ->
        require(ObdPlan.metrics.any { it.request == metric.request })
        val setup = mutableListOf<ObdSetupEvent>()
        var event: ObdEvent? = null
        var started = false
        var complete = false
        try {
            val (protocol, discovery) = session.setup(setup)
            check(protocol == ecu.protocol && ObdPlan.bitmap(discovery, ecu, 0) != null) {
                "The intended ECU did not return complete support on the trial protocol"
            }
            started = true
            val text = session.exchange(metric.request)
            session.event(protocol, metric.request, text).also { event = it; complete = true }
        } finally {
            if (started && event == null) event = session.event(ecu.protocol, metric.request, session.unfinished)
            if (setup.isNotEmpty() || event != null) withContext(NonCancellable) {
                retain(ObdRead(listOfNotNull(event), !complete, ecu, setupEvents = setup, adapter = connector.description))
            }
        }
    }

    suspend fun discover(connector: ObdConnector, onRetained: suspend (ObdRead) -> Unit = {},
        commandMillis: Long = 8000): ObdDiscovery = connection(connector, commandMillis) { session ->
        val trace = mutableListOf<ObdSetupEvent>()
        var protocol: Int? = null
        var interrupted = true
        var failure: String? = null
        try {
            val (detected, text) = session.setup(trace)
            protocol = detected
            if (detected !in connector.protocols) throw ObdTransportException("This adapter profile does not support vehicle protocol $detected")
            val ecus = ObdPlan.replies(text, detected, "0100").map { ObdEcu(detected, it.ecu) }.distinct()
                .filter { ObdPlan.bitmap(text, it, 0) != null }.take(16)
            interrupted = false
            ObdDiscovery(detected, ecus)
        } catch (error: IOException) { failure = error.message; throw error }
        finally {
            if (trace.isNotEmpty()) withContext(NonCancellable) {
                onRetained(ObdRead(emptyList(), interrupted,
                    results = ObdPlan.metrics.map { ObdResult(it.request, "not_attempted") },
                    setupEvents = trace.toList(), failure = failure, discoveredProtocol = protocol, adapter = connector.description))
            }
        }
    }

    /** Discover advertised capabilities without requesting live values or faults. */
    suspend fun discoverForSetup(connector: ObdConnector, commandMillis: Long = 8000): ObdSetupDiscovery =
        connection(connector, commandMillis) { session ->
            val (protocol, initial) = session.setup()
            if (protocol !in connector.protocols) throw ObdTransportException("This adapter profile does not support vehicle protocol $protocol")
            val support = ObdPlan.replies(initial, protocol, "0100").map { ObdEcu(protocol, it.ecu) }.distinct()
                .take(16).mapNotNull { ecu ->
                    ObdPlan.bitmap(initial, ecu, 0)?.let { ecu to mutableMapOf(0 to it) }
                }.toMap()
            if (support.isEmpty()) return@connection ObdSetupDiscovery(emptyMap(), null)
            for (base in ObdPlan.extendedSupportBases) {
                val sources = support.filterValues { it[base - 32]?.and(1L) == 1L }
                if (sources.isEmpty()) break
                val reply = try { session.exchange("01%02X".format(base)) }
                catch (_: IOException) {
                    // The command stream may be out of sync. Retain prior evidence and stop.
                    return@connection ObdSetupDiscovery(support, null, incomplete = true)
                }
                sources.forEach { (ecu, pages) -> ObdPlan.bitmap(reply, ecu, base)?.let { pages[base] = it } }
            }
            val vin = try { obdSetupVin(session.exchange("0902"), protocol) }
            catch (_: IOException) { null } // A VIN failure does not invalidate earlier support replies.
            ObdSetupDiscovery(support, vin)
        }

    /** Discover and verify one advertised metric in the same foreground connection. */
    suspend fun checkSetup(connector: ObdConnector, decoder: ObdDecoder,
        retain: (List<ObdSetupEvent>) -> Unit, onVehicleCheck: () -> Unit = {},
        commandMillis: Long = 8000): ObdSetupProbe = connection(connector, commandMillis) { session ->
        val trace = mutableListOf<ObdSetupEvent>()
        try {
            val (protocol, support) = session.setup(trace)
            if (protocol !in connector.protocols) return@connection ObdSetupProbe(protocol, false, false, null)
            val bitmaps = ObdPlan.replies(support, protocol, "0100").map { ObdEcu(protocol, it.ecu) }
                .distinct().mapNotNull { ecu -> ObdPlan.bitmap(support, ecu, 0)?.let { ecu to it } }
            if (bitmaps.isEmpty()) return@connection ObdSetupProbe(protocol, false, false, null)
            onVehicleCheck()
            var advertised = false
            for (request in listOf("010C", "0105", "010D")) {
                val metric = ObdPlan.metrics.first { it.request == request }
                val sources = bitmaps.filter { (_, bits) ->
                    ObdPlan.advertised(mapOf(0 to bits), request.drop(2).toInt(16)) == true
                }
                if (sources.isEmpty()) continue
                advertised = true
                // An interrupted exchange can leave the link unframed. Do not send another command.
                val reply = try { session.exchange(request) }
                catch (_: IOException) { return@connection ObdSetupProbe(protocol, true, true, null) }
                for ((ecu, _) in sources) {
                    if (ObdPlan.status(reply, ecu, metric) != "reply_retained_unverified") continue
                    val line = reply.lineSequence().singleOrNull { raw ->
                        ObdPlan.replies(raw, protocol, request).singleOrNull()?.let {
                            ObdPlan.matchesEcu(protocol, it.ecu, ecu.address)
                        } == true
                    } ?: continue
                    val payload = ObdPlan.replies(line, protocol, request).single().payload
                    val decoded = decoder.decode(request, payload)
                    val value = decoded.optDouble("value")
                    if (decoded.optString("status") == "decoded" && value.isFinite()) {
                        val compact = line.filterNot(Char::isWhitespace).uppercase()
                        val reading = ObdSetupReading(ecu, metric, value, decoded.getString("unit"),
                            if (protocol >= 6) compact.take(ecu.address.length + 2 + 2 * payload.size) else compact)
                        return@connection ObdSetupProbe(protocol, true, true, reading)
                    }
                }
            }
            ObdSetupProbe(protocol, true, advertised, null)
        } finally {
            retain(trace.toList())
        }
    }

    suspend fun snapshot(host: String, port: Int, ecu: ObdEcu,
        progress: (String) -> Unit = {}, onRetained: suspend (ObdRead) -> Unit = {},
        commandMillis: Long = 8000) = snapshot(ObdTcpConnector(host, port), ecu, progress, onRetained, commandMillis)

    suspend fun snapshot(connector: ObdConnector, ecu: ObdEcu,
        progress: (String) -> Unit = {}, onRetained: suspend (ObdRead) -> Unit = {},
        commandMillis: Long = 8000): ObdRead = connection(connector, commandMillis) { session ->
        val events = mutableListOf<ObdEvent>()
        val setupEvents = mutableListOf<ObdSetupEvent>()
        var failure: String? = null
        val results = ObdPlan.metrics.associate { it.request to ObdResult(it.request, "not_attempted") }.toMutableMap()
        var interrupted = true
        fun result() = ObdRead(events.toList(), interrupted, ecu, results.values.toList(), setupEvents.toList(), failure, adapter = connector.description)
        try {
            val (protocol, discovery) = session.setup(setupEvents)
            events += session.event(protocol, "0100", discovery)
            if (protocol !in connector.protocols) throw ObdTransportException("This adapter profile does not support vehicle protocol $protocol")
            if (protocol != ecu.protocol) throw IOException("Vehicle protocol changed. Discover ECUs again")
            if (ObdPlan.bitmap(discovery, ecu, 0) == null)
                throw IOException("Selected ECU did not provide a complete support reply. Test vehicle connection again")
            suspend fun read(request: String): String {
                progress("ECU ${ecu.address} · $request · ${events.size} replies retained")
                val text = try { session.exchange(request) } catch (e: Exception) {
                    events += session.event(protocol, request, session.unfinished)
                    throw e
                }
                events += session.event(protocol, request, text)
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
