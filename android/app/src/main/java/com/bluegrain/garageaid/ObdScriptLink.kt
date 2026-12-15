package com.bluegrain.garageaid

import android.content.*
import android.os.*
import com.bluegrain.obdscript.Json
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Command boundary allows adapter languages/framing to change independently of ECU decoders. */
internal interface ObdCommandLink : ObdLink {
    val unfinished: String
    fun evidence(): Map<String, Any?>
    suspend fun initialize(trace: MutableList<ObdSetupEvent>): Pair<Int, String>
    suspend fun exchange(command: String, timeoutMillis: Long): String
}

internal class ObdScriptRuntimeException : IOException(MESSAGE) {
    companion object {
        const val MESSAGE = "The adapter software stopped. Run a fresh setup check. If it happens again, update GarageAid."
    }
}

internal class ObdScriptConnector(private val context: Context, private val native: ObdConnector,
    private val selection: ObdSelectedScript, override val transport: String? = native.transport,
    private val observeBle: (List<Map<String, Any?>>) -> Unit = {},
    private val authorize: () -> Unit = {}) : ObdConnector {
    private val packageBytes = selection.bytes
    private val digest = MessageDigest.getInstance("SHA-256").digest(packageBytes).joinToString("") { "%02x".format(it) }
    override val description = native.description + " · package ${selection.digest} · source $digest · bridge 1 / Rhino 1.9.2"
    override val protocols get() = native.protocols
    override suspend fun open(): ObdLink {
        val manifest = com.bluegrain.obdscript.Trust.packagePayload(packageBytes, BuildConfig.VERSION_CODE, ObdScriptPackages.capabilities)
        require(transport == null || Json.array(manifest["supported_transports"]).contains(transport)) { "Script does not support selected transport" }
        authorize()
        return ObdScriptLink(context.applicationContext, native, packageBytes, digest, selection.digest, transport,
            selection.family?.transport == "private_only", observeBle, authorize).also { it.bind() }
    }
}

/** One connection, one generation, no reconnect/retry. Cancellation closes before unbinding. */
internal class ObdScriptLink(private val context: Context, private val connector: ObdConnector,
    private val payload: ByteArray, private val digest: String, private val packageDigest: String,
    private val transport: String?, private val privateRepair: Boolean, private val observeBle: (List<Map<String, Any?>>) -> Unit,
    private val authorize: () -> Unit) : ObdCommandLink {
    private val generation = System.nanoTime()
    private val stopped = AtomicBoolean()
    private val signals = Channel<String>(32)
    private val connected = CompletableDeferred<IObdScriptRuntime>()
    private var runtime: IObdScriptRuntime? = null
    private var bound = false
    private val transportLock = Any()
    @Volatile private var link: ObdLink? = null
    private var rateStarted = SystemClock.elapsedRealtime()
    private var rateBytes = 0
    private var rateWrites = 0
    private fun charge(bytes: Int, writing: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - rateStarted >= 1000) { rateStarted = now; rateBytes = 0; rateWrites = 0 }
        rateBytes += bytes; if (writing) rateWrites++
        require(rateBytes <= 262144 && rateWrites <= 256) { "Bridge transport rate limit" }
    }
    private var request = 0L
    private val operations = mutableSetOf<String>()
    private data class SetupExchange(val command: ByteArray, val reply: StringBuilder = StringBuilder(), var acknowledged: Boolean = false)
    private fun SetupExchange.searchStatus() = ObdScriptReadPolicy.hasBleSetupSearchStatus(transport,
        command.toString(Charsets.US_ASCII).removeSuffix("\r"), reply)
    private val setupWire = mutableListOf<SetupExchange>()
    private var initializing = false
    private var expectedCommand: String? = null
    private var configured = false
    private val wire = StringBuilder()
    override var unfinished: String
        get() = wire.toString()
        private set(value) { wire.setLength(0); wire.append(value) }
    private var normalized = false
    private var wireSnapshot = ""
    private var writeStarted = false
    private var writeCompleted = false
    override fun evidence() = mapOf("package_sha256" to packageDigest, "source_sha256" to digest,
        "host_sha256" to BuildConfig.OBD_SCRIPT_HOST_SHA256,
        "bridge_major" to 1, "rhino" to "1.9.2", "normalized" to normalized,
        "write_may_have_been_accepted" to writeStarted, "write_completed" to writeCompleted,
        "wire_reply_base64" to java.util.Base64.getEncoder().encodeToString((wireSnapshot.ifEmpty { unfinished }).toByteArray(Charsets.ISO_8859_1)))
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            try { ObdScriptProcesses.claim(binder, { ObdScriptPackages(context).checkAllowed(packageDigest, digest) }, { close() }) }
            catch (error: Exception) { connected.completeExceptionally(error); return }
            val service = IObdScriptRuntime.Stub.asInterface(binder)
            runtime = service; connected.complete(service)
        }
        override fun onServiceDisconnected(name: ComponentName) { fail() }
        override fun onBindingDied(name: ComponentName) { fail() }
        override fun onNullBinding(name: ComponentName) { fail() }
    }
    private val callback = object : IObdScriptCallback.Stub() {
        override fun onActions(gen: Long, actions: String) {
            if (gen != generation || stopped.get()) return
            if (actions.toByteArray().size > 32768 || !signals.trySend(actions).isSuccess) fail()
        }
        override fun onFailure(gen: Long, reason: String) {
            if (gen == generation && !stopped.get()) {
                if (reason in setOf("startup_failed", "script_failed", "script_watchdog"))
                    runCatching { ObdScriptPackages(context).quarantine(digest) }
                fail()
            }
        }
    }
    private fun fail() {
        val error = ObdScriptRuntimeException()
        signals.close(error)
        connected.completeExceptionally(error)
        runCatching { link?.close() }
    }
    suspend fun bind() {
        try {
            check(!ObdScriptProcesses.alive()) { "Previous OBD runtime has not stopped" }
            bound = context.bindIsolatedService(Intent(context, ObdScriptService::class.java), Context.BIND_AUTO_CREATE,
                "obd" + UUID.randomUUID().toString().replace("-", ""), context.mainExecutor, connection)
            check(bound) { "Script service could not bind" }
            val remote = withTimeoutOrNull(12_000) { connected.await() } ?: throw ObdScriptRuntimeException()
            val file = AppCache.createTemporaryFile(context.cacheDir, "obd-script-", ".json")
            try {
                file.outputStream().use { it.write(payload); it.fd.sync() }
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    remote.start(fd, digest, generation, callback)
                }
                val started = withTimeoutOrNull(12_000) { signals.receive() }
                if (started != "[]") throw ObdScriptRuntimeException()
            } finally { AppCache.release(file) }
        } catch (error: Throwable) { close(); throw error }
    }
    private fun turn(method: String, data: Map<String, Any?>) {
        check(!stopped.get()); checkNotNull(runtime).turn(generation, method, Json.write(data))
    }
    private suspend fun pump(): Map<String, Any?> {
        while (true) {
            val actions = Json.array(Json.parse(withTimeout(1500) { signals.receive() }, 32768))
            require(actions.size in 1..32)
            for (raw in actions) {
                val action = Json.map(raw); Json.fields(action, "method", "args")
                val args = Json.array(action["args"]); val method = Json.string(action["method"])
                if (method == "emit") {
                    require(args.size == 1 && actions.size == 1)
                    ObdScriptPackages(context).checkAllowed(packageDigest, digest)
                    authorize()
                    return Json.map(args.single())
                }
                require(actions.size == 1) { "One transport action per event is supported by bridge 1.0" }
                require(args.size in 1..3)
                val id = Json.string(args[0]).also { require(it.length in 1..64 && operations.add(it)) }
                require(operations.size <= 100000) { "Script session operation limit" }
                val event = mutableMapOf<String, Any?>("operation_id" to id, "status" to "completed")
                try {
                    ObdScriptPackages(context).checkAllowed(packageDigest, digest)
                    authorize()
                    when (method) {
                        "open" -> {
                            require(args.size == 2 && Json.map(args[1]).isEmpty() && link == null)
                            val opened = connector.open()
                            synchronized(transportLock) {
                                if (stopped.get()) {
                                    runCatching { opened.close() }
                                    throw ObdTransportException("Script connection closed during transport opening")
                                }
                                link = opened
                            }
                            (opened as? ObdConfigurableLink)?.let {
                                event["services"] = it.services().also(observeBle)
                            }
                        }
                        "configure" -> {
                            require(args.size == 2 && initializing && !configured && setupWire.isEmpty())
                            withTimeout(12000) { (link as? ObdConfigurableLink ?: throw ObdTransportException("Transport configuration unsupported")).configure(Json.map(args[1])) }
                            configured = true
                        }
                        "write" -> {
                            require(args.size == 3)
                            val bytes = Json.array(args[1]).also { require(it.size in 1..4096) }
                                .map { Json.integer(it).also { n -> require(n in 0..255) }.toByte() }.toByteArray()
                            val timeout = Json.integer(args[2]).also { require(it in 1..8000) }
                            val transport = checkNotNull(link)
                            ObdScriptReadPolicy.checkWrite(bytes, initializing, expectedCommand)
                            if (initializing) {
                                setupWire.lastOrNull()?.let { previous ->
                                    if (!privateRepair || !previous.searchStatus()) ObdScriptReadPolicy.reply(previous.reply)
                                }
                            } else check(!writeStarted) { "A read requires exactly one write" }
                            require(transport.available() == 0) { "Unexpected adapter data" }
                            if (initializing) { require(setupWire.size < 32); setupWire += SetupExchange(bytes) }
                            charge(bytes.size, true)
                            writeStarted = true; writeCompleted = false
                            withTimeout(timeout) { transport.write(bytes) }
                            writeCompleted = true
                            if (initializing) setupWire.last().acknowledged = true
                        }
                        "read" -> {
                            require(args.size == 3)
                            val maximum = Json.integer(args[1]).also { require(it in 1..4096) }.toInt()
                            val timeout = Json.integer(args[2]).also { require(it in 1..8000) }
                            val transport = checkNotNull(link); val bytes = mutableListOf<Long>()
                            check(writeCompleted && (if (initializing) setupWire.last().reply else wire).none { it == '>' }) {
                                "A read requires a pending adapter reply"
                            }
                            withTimeout(timeout) {
                                while (bytes.isEmpty()) {
                                    currentCoroutineContext().ensureActive()
                                    val first = try { transport.read() } catch (_: SocketTimeoutException) { continue }
                                    if (first < 0) throw IOException("Adapter disconnected")
                                    recordWire(first); bytes += first.toLong()
                                }
                                while (bytes.size < maximum && transport.available() > 0) {
                                    val byte = transport.pollReceived() ?: break
                                    recordWire(byte); bytes += byte.toLong()
                                }
                            }
                            charge(bytes.size, false)
                            event["bytes"] = bytes
                        }
                        "timer" -> { require(args.size == 2); delay(Json.integer(args[1]).also { require(it in 1..8000) }) }
                        else -> throw ObdTransportException("Unsupported bridge operation $method")
                    }
                } catch (error: CancellationException) {
                    // Only the operation's own deadline becomes an event; caller cancellation propagates.
                    currentCoroutineContext().ensureActive()
                    if (method == "write") throw ObdTransportException("Adapter write timed out; start a fresh test")
                    event["status"] = "timeout"
                } catch (error: IOException) {
                    if (method == "write" || error is ObdBleDiscoveryException) throw error
                    event["status"] = "failed"
                }
                turn("onEvent", event)
            }
        }
    }
    private fun recordWire(byte: Int) {
        require(wire.length < 65536) { "Wire response limit" }
        wire.append(byte.toChar())
        if (initializing) setupWire.lastOrNull()?.reply?.append(byte.toChar())
    }
    private fun preservePendingWire() {
        while (wire.length < 65536) {
            val byte = runCatching { link?.pollReceived() }.getOrNull() ?: break
            recordWire(byte)
        }
        wireSnapshot = unfinished
    }
    override suspend fun initialize(trace: MutableList<ObdSetupEvent>): Pair<Int, String> {
        initializing = true
        val result = try { turn("start", mapOf("capabilities" to ObdScriptPackages.capabilities.toList(),
            "transport" to transport,
            "bridge_major" to 1, "bridge_minor" to 0, "limits" to mapOf("chunk_bytes" to 4096, "response_bytes" to 65536)));
            withTimeout(90000) { pump() }.also {
                if (it["kind"] != "ready") preservePendingWire()
            } }
        catch (error: Throwable) { preservePendingWire(); throw error }
        finally {
            initializing = false
            setupWire.forEach { (commandBytes, raw, acknowledged) ->
                val command = commandBytes.toString(Charsets.US_ASCII).removeSuffix("\r").let { s -> if (s.length <= 64 && s.all { it.code in 32..126 }) s else "adapter_init" }
                val suffix = ObdScriptReadPolicy.hasBleSetupSearchStatus(transport, command, raw)
                val complete = raw.endsWith(">") && raw.count { it == '>' } == 1 || suffix
                val text = if (complete) raw.toString().substringBefore('>') else raw.toString()
                val metadata = evidence() + mapOf("wire_command_base64" to java.util.Base64.getEncoder().encodeToString(commandBytes),
                    "wire_reply_base64" to java.util.Base64.getEncoder().encodeToString(raw.toString().toByteArray(Charsets.ISO_8859_1)),
                    "write_completed" to acknowledged)
                trace += ObdSetupEvent(Instant.now().toString(), command,
                    if (text.all { it.code in 9..13 || it.code in 32..126 }) text else "Binary adapter reply retained in wire evidence", complete, metadata)
            }
        }
        if (result["kind"] != "ready") throw ObdTransportException(Json.string(result["detail"]))
        val protocol = Json.integer(result["protocol"]).toInt()
        require(link?.available() == 0) { "Unexpected data after the adapter response" }
        val protocolWire = setupWire.last().also { require(it.command.contentEquals("ATDPN\r".toByteArray())) }.reply
        val observedProtocol = ObdScriptReadPolicy.reply(protocolWire).trim().uppercase().removePrefix("A").toIntOrNull(16)
        require(writeCompleted && protocol == observedProtocol && protocol in connector.protocols)
        wireSnapshot = setupWire.dropLast(1).last().also { require(it.command.contentEquals("0100\r".toByteArray())) }.reply.toString()
        val discovery = ObdScriptReadPolicy.verifyReply(wireSnapshot, Json.string(result["discovery"]))
        unfinished = ""
        return protocol to discovery
    }
    override suspend fun exchange(command: String, timeoutMillis: Long): String {
        unfinished = ""; wireSnapshot = ""; normalized = false; writeStarted = false; writeCompleted = false; val id = "request-${++request}"
        expectedCommand = command
        return try {
            turn("submit", mapOf("request_id" to id, "command" to command, "timeout_ms" to timeoutMillis.coerceIn(1,8000)))
            val result = withTimeout(timeoutMillis + 1500) { pump() }
            require(result["request_id"] == id)
            if (result["kind"] != "complete") throw ObdTransportException(Json.string(result["detail"]))
            require(writeCompleted && link?.available() == 0) { "Script result has no complete adapter exchange" }
            val text = ObdScriptReadPolicy.verifyReply(wire, Json.string(result["text"]))
            wireSnapshot = unfinished; unfinished = text
            text
        } catch (error: Throwable) {
            // Script-emitted failures and validation failures preserve the same
            // broker-owned bytes as cancellation or transport exceptions.
            preservePendingWire()
            throw error
        } finally { expectedCommand = null }
    }
    override fun available() = 0
    override fun pollReceived(): Int? = null
    override suspend fun read(): Int = error("Use the script command interface")
    override suspend fun write(bytes: ByteArray): Unit = error("Use the script command interface")
    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        val owned = synchronized(transportLock) { link.also { link = null } }
        runCatching { owned?.close() }; signals.close()
        runCatching { runtime?.stop(generation) }
        if (bound) runCatching { context.unbindService(connection) }
        runtime = null
    }
}
