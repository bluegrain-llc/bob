package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import com.bluegrain.obdscript.Json
import com.bluegrain.obdscript.Trust
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

internal data class ObdSelectedScript(val bytes: ByteArray, val digest: String,
    val family: ObdAdapterFamily? = null) {
    val bleMapping get() = family?.mapping
}

/** Trust/selection journal is a single atomic transaction, never reset on parse failure. */
internal class ObdScriptPackages(private val context: Context) {
    private val directory = File(context.noBackupFilesDir, "obd-scripts").apply { check(mkdirs() || isDirectory) }
    private val objects = File(directory, "objects").apply { check(mkdirs() || isDirectory) }
    private val journal = AtomicFile(File(directory, "journal.json"))
    companion object {
        private val lock = Any()
        private val updateLock = Any()
        val capabilities = setOf("transport.bytes", "timer.monotonic")
    }
    private fun load(): MutableMap<String, Any?> = if (!journal.baseFile.exists()) mutableMapOf(
        "schema" to 1L, "sequence" to 0L, "root" to null, "catalog" to null, "active" to null,
        "previous" to null, "staged" to null, "quarantined" to emptyList<String>(), "trusted_time" to 0L,
        "seed" to Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }))
    else Json.map(Json.parse(journal.openRead().use { it.readBytes() }, 512 * 1024)).toMutableMap().also {
        require(Json.integer(it["schema"]) == 1L) { "Unsupported script journal; upgrade or restore the app" }
    }
    private fun save(state: Map<String, Any?>) {
        val output = journal.startWrite()
        try { output.write(Json.write(state).toByteArray()); journal.finishWrite(output) }
        catch (error: Throwable) { journal.failWrite(output); throw error }
    }
    private fun bundled() = context.assets.open("obd/scripts/standard-elm.payload.json").use { it.readBytes() }
    fun embeddedRoot(): ByteArray? = try { context.assets.open("obd/scripts/root.gaobd").use { it.readBytes() } }
        catch (_: FileNotFoundException) { null }
    fun currentRootBytes(): ByteArray? = synchronized(lock) { load()["root"]?.let { Trust.base64(it) } ?: embeddedRoot() }
    fun trustState(): Triple<Trust.Root, Long, Long>? = synchronized(lock) {
        val state = load()
        val root = state["root"]?.let { Trust.base64(it) } ?: embeddedRoot() ?: return@synchronized null
        Triple(Trust.Root(root), Json.integer(state["sequence"]), Json.integer(state["trusted_time"]))
    }
    fun checkAllowed(digest: String, sourceDigest: String = digest, newConnection: Boolean = false) = synchronized(lock) {
        val state = load()
        val root = (state["root"]?.let { Trust.base64(it) } ?: embeddedRoot())?.let { Trust.Root(it) }
        require(root?.denied(digest) != true && root?.denied(sourceDigest) != true) { "OBD script revoked" }
        val catalog = state["catalog"]?.let { Json.map(Json.parse(Trust.payload(Trust.base64(it), Trust.CATALOG_LIMIT), Trust.CATALOG_LIMIT)) }
        val denied = catalog?.get("withdrawals")?.let(Json::array).orEmpty().any { row ->
            val item = Json.map(row)
            (newConnection || item["mode"] == "deny") && item["sha256"] in setOf(digest, sourceDigest)
        }
        require(!denied) { "OBD script withdrawn" }
        require(!Json.array(state["quarantined"]).contains(sourceDigest + ":" + BuildConfig.OBD_SCRIPT_HOST_SHA256)) { "OBD script quarantined" }
    }
    fun selectedPayload(accept: (ObdSelectedScript) -> Boolean = { true }): ObdSelectedScript = synchronized(lock) {
        val state = load()
        if (state["staged"] != null && !ObdScriptProcesses.alive()) {
            if (state["staged"] != state["active"]) {
                state["previous"] = state["active"]; state["active"] = state["staged"]
            }
            state["staged"] = null; save(state)
        }
        val root = (state["root"]?.let { Trust.base64(it) } ?: embeddedRoot())?.let { Trust.Root(it) }
        for (candidate in listOf(state["active"], state["previous"], null).distinct()) {
            val digest = candidate?.let(Json::string)
            try {
                val bytes = if (digest == null) bundled() else {
                    require(digest.matches(Regex("[a-f0-9]{64}")))
                    val envelope = File(objects, "$digest.gaobd").readBytes()
                    require(Trust.sha(envelope) == digest)
                    checkNotNull(root).verify(envelope, "PACKAGE", Trust.PACKAGE_LIMIT)
                }
                Trust.packagePayload(bytes, BuildConfig.VERSION_CODE, capabilities)
                val source = Trust.sha(bytes)
                checkAllowed(digest ?: source, source, newConnection = true)
                val selection = ObdSelectedScript(bytes, digest ?: source, obdPackageFamily(bytes))
                if (accept(selection)) return@synchronized selection
            } catch (error: Exception) {
                if (digest == null) throw ObdTransportException("No authorized compatible OBD package: ${error.message}")
            }
        }
        error("No compatible OBD script")
    }
    fun quarantine(sourceDigest: String) = synchronized(lock) {
        val state = load(); val previous = Json.array(state["quarantined"]).map(Json::string)
        state["quarantined"] = (previous + (sourceDigest + ":" + BuildConfig.OBD_SCRIPT_HOST_SHA256)).distinct().takeLast(128); save(state)
    }
    fun accept(rootBytes: ByteArray, catalogBytes: ByteArray, rootChain: List<ByteArray>, fetch: (String, Int) -> ByteArray) = synchronized(updateLock) {
        val root = Trust.Root(rootBytes)
        val now = Instant.now().epochSecond
        val (snapshot, catalog) = synchronized(lock) {
            val state = load()
            val oldRoot = state["root"]?.let { Trust.Root(Trust.base64(it)) } ?: embeddedRoot()?.let { Trust.Root(it) }
            require(oldRoot != null && root.version >= oldRoot.version)
            var authenticated = oldRoot
            require(rootChain.size <= 32)
            for (next in rootChain) authenticated = checkNotNull(authenticated).next(next)
            require(Json.write(root.document) == Json.write(checkNotNull(authenticated).document)) { "Unauthenticated root replacement" }
            require(now >= Json.integer(state["trusted_time"]) - 300) { "Device clock moved backwards" }
            root.fresh(now)
            state["root"] = Base64.getEncoder().encodeToString(rootBytes); save(state); ObdScriptProcesses.recheck()
            val catalog = Trust.catalog(root, catalogBytes, "stable", Json.integer(state["sequence"]), now)
            if (Json.integer(catalog["sequence"]) == Json.integer(state["sequence"]) && state["catalog"] != null)
                require(Trust.sha(Trust.base64(state["catalog"])) == Trust.sha(catalogBytes)) { "Catalog sequence reused" }
            // Apply authenticated denials even if the subsequent package download fails.
            state["catalog"] = Base64.getEncoder().encodeToString(catalogBytes)
            state["sequence"] = catalog["sequence"]; state["trusted_time"] = now
            state["staged"] = null; save(state)
            state to catalog
        }
        ObdScriptProcesses.recheck()
        val entry = Json.array(catalog["entries"]).map(Json::map).singleOrNull { it["id"] == "standard-elm" }
        val staged = entry?.let {
            Json.fields(entry, "id", "version", "sha256", "length", "release_sequence", "basis_points", "rollout_salt", "baseline_sha256", "baseline_length", "baseline_version")
            val basis = Json.integer(entry["basis_points"]).also { require(it in 0..10000) }
            val salt = Json.string(entry["rollout_salt"]).also { require(it.length in 1..128) }
            val seed = Trust.base64(snapshot["seed"])
            val fields = listOf("GarageAid/OBD-COHORT/v1", Base64.getEncoder().encodeToString(seed), "standard-elm", salt)
            val input = java.io.ByteArrayOutputStream()
            fields.forEach { field -> val b = field.toByteArray(); input.write(ByteBuffer.allocate(4).putInt(b.size).array()); input.write(b) }
            val bucket = java.math.BigInteger(Trust.sha(input.toByteArray()).take(16), 16).mod(java.math.BigInteger.valueOf(10000)).toLong()
            val candidate = bucket < basis
            val digest = Json.string(entry[if (candidate) "sha256" else "baseline_sha256"])
            val length = Json.integer(entry[if (candidate) "length" else "baseline_length"]).also { require(it in 1..Trust.PACKAGE_LIMIT.toLong()) }.toInt()
            require(digest.matches(Regex("[a-f0-9]{64}")) && !root.denied(digest))
            require(Json.array(catalog["withdrawals"]).map(Json::map).none { it["sha256"] == digest }) { "Selected digest withdrawn" }
            val objectFile = File(objects, "$digest.gaobd")
            // Only updateLock is held during HTTP; active exchanges can still check the journal.
            val envelope = if (objectFile.exists()) objectFile.readBytes() else fetch(digest, length)
            require(envelope.size == length && Trust.sha(envelope) == digest)
            val payload = root.verify(envelope, "PACKAGE", Trust.PACKAGE_LIMIT)
            val pack = Trust.packagePayload(payload, BuildConfig.VERSION_CODE, capabilities)
            require(obdPackageFamily(payload)?.transport != "private_only") { "A private-only adapter fix cannot enter the shared catalog" }
            require(pack["id"] == "standard-elm" && pack["version"] == entry[if (candidate) "version" else "baseline_version"])
            val source = Trust.sha(payload)
            require(!root.denied(source))
            Triple(digest, envelope, source)
        }
        synchronized(lock) {
            // Selection and quarantine can change while HTTP is in flight.
            val state = load()
            state["staged"] = null
            if (staged != null && !Json.array(state["quarantined"]).contains(staged.third + ":" + BuildConfig.OBD_SCRIPT_HOST_SHA256)) {
                val (digest, envelope, _) = staged
                val objectFile = File(objects, "$digest.gaobd")
                if (!objectFile.exists()) {
                    val protected = listOf(state["active"], state["previous"], digest).filterNotNull().toSet()
                    for (old in objects.listFiles().orEmpty().sortedBy { it.lastModified() }) {
                        if (objects.listFiles().orEmpty().sumOf { it.length() } + envelope.size <= 8 * 1024 * 1024) break
                        if (old.name.removeSuffix(".gaobd") !in protected) old.delete()
                    }
                    require(objects.listFiles().orEmpty().sumOf { it.length() } + envelope.size <= 16 * 1024 * 1024) { "Script cache full" }
                    val temp = File.createTempFile("staged-", ".tmp", objects)
                    try { temp.outputStream().use { it.write(envelope); it.fd.sync() }; check(temp.renameTo(objectFile)) }
                    finally { temp.delete() }
                }
                state["staged"] = digest
            }
            save(state)
        }
        ObdScriptProcesses.recheck()
    }
}
