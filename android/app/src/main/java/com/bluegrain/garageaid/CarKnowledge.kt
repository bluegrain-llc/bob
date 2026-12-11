package com.bluegrain.garageaid

import android.content.Context
import com.bluegrain.obdscript.Json
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** An in-memory snapshot pins every component for the lifetime of a reading. */
internal data class CarKnowledgeSnapshot(val digest: String, val manifest: JSONObject, val components: List<JSONObject>) {
    fun core(): JSONObject = components.single { it.getString("kind") == "standard_core" }.getJSONObject("data")
    fun query(section: String, query: String, offset: Int = 0): JSONObject {
        require(offset in 0..100000 && query.length <= 256 && section in setOf("manifest", "definitions", "references", "vehicle", "engine", "transmission", "ecu", "manufacturer"))
        if (section == "manifest") return JSONObject().put("package_sha256", digest).put("manifest", manifest)
        val matches = JSONArray()
        val words = query.lowercase().split(Regex("\\s+")).filter(String::isNotBlank)
        val descriptors = manifest.getJSONArray("components")
        var matched = 0
        var next: Int? = null
        fun pieces(value: Any, path: String): List<JSONObject> {
            if (value.toString().toByteArray().size <= 24 * 1024) return listOf(JSONObject().put("path", path).put("value", value))
            return when (value) {
                is JSONObject -> value.keys().asSequence().toList().sorted().flatMap { pieces(value.get(it), "$path/$it") }
                is JSONArray -> (0 until value.length()).flatMap { pieces(value.get(it), "$path/$it") }
                else -> listOf(JSONObject().put("path", path).put("excerpt", value.toString().take(8000)).put("truncated", true))
            }
        }
        for ((index, component) in components.withIndex()) {
            if (component.getString("kind") != section) continue
            val data = component.getJSONObject("data")
            val sourceRecords = data.optJSONArray("definitions") ?: data.optJSONArray("records")
            val records = if (sourceRecords == null) JSONArray().put(data) else JSONArray().apply {
                val metadata = JSONObject(data.toString()).apply { remove("definitions"); remove("records") }
                if (metadata.length() > 0) put(JSONObject().put("component_metadata", metadata))
                for (i in 0 until sourceRecords.length()) put(sourceRecords.get(i))
            }
            for (i in 0 until records.length()) {
                val row = records.getJSONObject(i)
                for (piece in pieces(row, "/$section/$i")) {
                    if (words.all { it in piece.toString().lowercase() }) {
                        if (matched++ < offset) continue
                        val result = JSONObject().put("component_sha256", descriptors.getJSONObject(index).getString("sha256"))
                            .put("requires", descriptors.getJSONObject(index).optJSONObject("requires") ?: JSONObject.NULL).put("data", piece)
                        if (matches.length() >= 10 || matches.toString().toByteArray().size + result.toString().toByteArray().size > 96 * 1024) { next = matched - 1; break }
                        matches.put(result)
                    }
                }
                if (next != null) break
            }
            if (next != null) break
        }
        return JSONObject().put("package_sha256", digest).put("section", section).put("results", matches)
            .put("next_offset", next ?: JSONObject.NULL)
            .put("fitment_verified", false).put("conditional_components_are_not_selected", true)
    }
}

/** Account-scoped, content-addressed storage. Journal replacement is the commit point. */
internal class CarKnowledgeStore(private val directory: File) {
    constructor(context: Context, account: String) : this(File(context.filesDir, "car-knowledge/${sha(account.toByteArray())}"))
    private val objects get() = File(directory, "objects")
    private val journal get() = File(directory, "journal.json")
    private fun state(): JSONObject = if (journal.exists()) parse(readBounded(journal, CATALOG_LIMIT), CATALOG_LIMIT).also {
        check(it.getInt("schema_version") == 1) { "Unsupported car knowledge storage. Update the app." }
    } else JSONObject().put("schema_version", 1).put("sequence", 0).put("catalog_sha256", "")
        .put("installed", JSONObject()).put("epochs", JSONObject())
    private fun objectBytes(digest: String): ByteArray {
        require(HASH.matches(digest))
        val file = File(objects, "$digest.json")
        require(file.length() in 1..OBJECT_LIMIT.toLong())
        return file.readBytes().also { require(sha(it) == digest) { "Saved car knowledge failed verification. Download it again." } }
    }
    fun installed(car: ObdVehicle): CarKnowledgeSnapshot? = synchronized(lock) {
        val entry = state().getJSONObject("installed").optJSONObject(car.id) ?: return@synchronized null
        if (entry.getString("dataset") != car.dataset || entry.getInt("year") != car.year) return@synchronized null
        snapshot(entry.getString("sha256"), ::objectBytes, car)
    }
    fun installedCars(): List<ObdVehicle> = synchronized(lock) {
        installedCars(state().getJSONObject("installed"))
    }
    private fun installedCars(installed: JSONObject) = installed.keys().asSequence()
        .map { ObdVehicle.from(installed.getJSONObject(it)) }.toList()

    /** Count stored objects once, including objects awaiting a later collection. */
    fun downloadBytes(): Long = synchronized(lock) {
        storedObjects().sumOf { it.length() }
    }

    fun downloadedCars(): List<Pair<ObdVehicle, Long?>> = synchronized(lock) {
        val installed = state().getJSONObject("installed")
        val references = runCatching { objectReferences(installed) }.getOrNull()
        val counts = references?.values?.flatten()?.groupingBy { it }?.eachCount()
        installedCars(installed).map { car ->
            car to references?.get(car.id)?.filter { counts?.get(it) == 1 }?.sumOf(::objectLength)
        }
    }
    fun epoch(car: ObdVehicle): Long = synchronized(lock) { state().getJSONObject("epochs").optLong(car.id, 0) }
    fun updateTicket(car: ObdVehicle): Long? = synchronized(lock) {
        val current = state()
        if (!current.getJSONObject("installed").has(car.id)) null else current.getJSONObject("epochs").optLong(car.id, 0)
    }
    fun summary(car: ObdVehicle): JSONObject? = synchronized(lock) {
        state().getJSONObject("installed").optJSONObject(car.id)?.takeIf { entry ->
            entry.getString("dataset") == car.dataset && entry.getInt("year") == car.year
        }?.let { entry ->
            ObdVehicle.from(entry).identityJson().put("sha256", entry.getString("sha256")).put("update", updateStatus(car) ?: JSONObject.NULL)
        }
    }
    fun updateStatus(car: ObdVehicle): JSONObject? = synchronized(lock) {
        val file = File(directory, "updates/${car.id}.json")
        if (file.exists()) parse(readBounded(file, 8192), 8192) else null
    }
    fun recordUpdate(car: ObdVehicle, error: String?) = synchronized(lock) {
        write(File(directory, "updates/${car.id}.json"), JSONObject().put("checked_at", java.time.Instant.now().toString())
            .put("error", error?.take(1000) ?: JSONObject.NULL).toString().toByteArray())
    }
    fun catalog(bytes: ByteArray): JSONObject = synchronized(lock) {
        val doc = parse(bytes, CATALOG_LIMIT)
        require(doc.getInt("schema_version") == 1 && doc.getLong("sequence") > 0)
        val rows = doc.getJSONArray("packages"); require(rows.length() in 1..50000)
        val keys = mutableSetOf<String>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i); descriptor(row)
            require(DATASET.matches(row.getString("dataset")) && row.getInt("year") in 2000..2099)
            require(keys.add("${row.getString("dataset")}:${row.getInt("year")}"))
        }
        val current = state(); val sequence = current.getLong("sequence")
        require(doc.getLong("sequence") >= sequence) { "Server offered an older car knowledge catalog" }
        require(doc.getLong("sequence") != sequence || current.getString("catalog_sha256") == sha(bytes)) { "Server reused a car knowledge catalog version" }
        current.put("sequence", doc.getLong("sequence")).put("catalog_sha256", sha(bytes))
        write(journal, current.toString().toByteArray())
        doc
    }
    suspend fun install(car: ObdVehicle, catalog: JSONObject, expectedEpoch: Long, fetch: suspend (String, Int) -> ByteArray): CarKnowledgeSnapshot = downloads.withLock {
        val rows = catalog.getJSONArray("packages")
        val entry = (0 until rows.length()).map { rows.getJSONObject(it) }.singleOrNull { it.getString("dataset") == car.dataset && it.getInt("year") == car.year }
            ?: error("No car knowledge package is published for ${car.dataset} ${car.year}. Your saved car and readings are retained.")
        val staged = mutableMapOf<String, ByteArray>()
        suspend fun obtain(row: JSONObject): ByteArray {
            descriptor(row)
            val digest = row.getString("sha256"); val length = row.getInt("bytes")
            val cached = staged[digest] ?: synchronized(lock) { runCatching { objectBytes(digest) }.getOrNull() }
            val bytes = cached ?: fetch(digest, length)
            require(bytes.size == length && sha(bytes) == digest) { "Downloaded car knowledge failed verification" }
            staged[digest] = bytes
            require(staged.values.sumOf { it.size.toLong() } <= 64 * 1024 * 1024) { "Car knowledge exceeds storage limit" }
            return bytes
        }
        val digest = entry.getString("sha256")
        val manifest = parse(obtain(entry), OBJECT_LIMIT)
        validateManifest(manifest, car)
        val components = manifest.getJSONArray("components")
        for (i in 0 until components.length()) obtain(components.getJSONObject(i))
        val snapshot = snapshot(digest, { staged.getValue(it) }, car, manifest)
        // Unsupported decoding must never replace a working package.
        ObdDecoder.fromKnowledge(snapshot)
        val downloadContext = currentCoroutineContext()
        downloadContext.ensureActive()
        synchronized(lock) {
            downloadContext.ensureActive()
            val current = state()
            check(current.getJSONObject("epochs").optLong(car.id, 0) == expectedEpoch) { "Car knowledge was removed while downloading. Download again if needed." }
            check(current.getLong("sequence") == catalog.getLong("sequence")) { "A newer knowledge catalog was accepted. Retry the update." }
            for ((hash, bytes) in staged) write(File(objects, "$hash.json"), bytes)
            downloadContext.ensureActive()
            current.getJSONObject("installed").put(car.id, car.identityJson().put("sha256", digest))
            write(journal, current.toString().toByteArray())
            runCatching { collect(current) } // Collection failure cannot undo an accepted package.
        }
        snapshot
    }
    fun remove(car: ObdVehicle) = synchronized(lock) {
        val current = state()
        current.getJSONObject("installed").remove(car.id)
        current.getJSONObject("epochs").put(car.id, current.getJSONObject("epochs").optLong(car.id, 0) + 1)
        write(journal, current.toString().toByteArray())
        runCatching { collect(current) }.getOrDefault(false)
    }
    private fun collect(current: JSONObject): Boolean {
        val keep = objectReferences(current.getJSONObject("installed")).values.flatten().toSet()
        var complete = true
        storedObjects().filter { it.nameWithoutExtension !in keep }.forEach { file ->
            if (!file.delete() && file.exists()) complete = false
        }
        return complete
    }

    private fun storedObjects(): List<File> {
        val directory = objects
        if (!directory.exists()) return emptyList()
        return checkNotNull(directory.listFiles()) { "Could not inspect offline files." }
            .filter { it.extension == "json" && HASH.matches(it.nameWithoutExtension) }
    }

    private fun objectLength(digest: String): Long = File(objects, "$digest.json").length()

    private fun objectReferences(installed: JSONObject): Map<String, Set<String>> {
        val manifests = mutableMapOf<String, Set<String>>()
        return installed.keys().asSequence().associateWith { id ->
            val digest = installed.getJSONObject(id).getString("sha256")
            // Corrupt manifests prevent collection; never delete another car's dependencies.
            manifests.getOrPut(digest) {
                val rows = parse(objectBytes(digest), OBJECT_LIMIT).getJSONArray("components")
                buildSet {
                    add(digest)
                    for (i in 0 until rows.length()) {
                        val component = rows.getJSONObject(i).getString("sha256")
                        require(HASH.matches(component))
                        add(component)
                    }
                }
            }
        }
    }
    companion object {
        const val OBJECT_LIMIT = 8 * 1024 * 1024
        const val CATALOG_LIMIT = 2 * 1024 * 1024
        private val lock = Any()
        private val downloads = Mutex()
        val HASH = Regex("[a-f0-9]{64}")
        private val DATASET = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun parse(bytes: ByteArray, limit: Int): JSONObject {
            Json.map(Json.parse(bytes, limit))
            return JSONObject(bytes.toString(Charsets.UTF_8))
        }
        private fun descriptor(row: JSONObject) {
            require(HASH.matches(row.getString("sha256")) && row.getInt("bytes") in 1..OBJECT_LIMIT)
        }
        private fun validateManifest(m: JSONObject, car: ObdVehicle) {
            require(m.getInt("schema_version") == 1 && m.getString("kind") == "car_manifest" && m.getInt("reader_version") == 1)
            require(m.getString("dataset") == car.dataset && m.getInt("year") == car.year)
            val rows = m.getJSONArray("components"); require(rows.length() in 1..256)
            val hashes = mutableSetOf<String>()
            val bindings = mutableSetOf<Pair<String, Map<String, String>>>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i); descriptor(row)
                require(row.getString("kind") in setOf("standard_core", "definitions", "references", "vehicle", "engine", "transmission", "ecu", "manufacturer"))
                var conditions = emptyMap<String, String>()
                row.optJSONObject("requires")?.let { predicates ->
                    require(predicates.length() > 0 && predicates.keys().asSequence().all { it in setOf("engine", "transmission", "ecu", "calibration", "market") && predicates.getString(it).isNotBlank() })
                    conditions = predicates.keys().asSequence().associateWith { predicates.getString(it) }
                }
                val shared = row.getString("kind") in setOf("engine", "transmission", "ecu", "manufacturer")
                require(!shared || conditions.isNotEmpty())
                val hash = row.getString("sha256")
                require(bindings.add(hash to conditions))
                require(hashes.add(hash) || shared)
            }
        }
        private fun snapshot(digest: String, read: (String) -> ByteArray, car: ObdVehicle, parsedManifest: JSONObject? = null): CarKnowledgeSnapshot {
            val manifest = parsedManifest ?: parse(read(digest), OBJECT_LIMIT); validateManifest(manifest, car)
            val rows = manifest.getJSONArray("components")
            val parsed = mutableMapOf<String, JSONObject>()
            val components = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index); val bytes = read(row.getString("sha256"))
                require(bytes.size == row.getInt("bytes") && sha(bytes) == row.getString("sha256"))
                parsed.getOrPut(row.getString("sha256")) { parse(bytes, OBJECT_LIMIT) }.also { require(it.getInt("schema_version") == 1 && it.getString("kind") == row.getString("kind") && it.getString("id") == row.getString("id")) }
            }
            require(components.count { it.getString("kind") == "standard_core" } == 1 && components.count { it.getString("kind") == "vehicle" } == 1)
            return CarKnowledgeSnapshot(digest, manifest, components)
        }
        fun write(file: File, bytes: ByteArray) {
            require(bytes.size in 1..OBJECT_LIMIT)
            if (file.name == "journal.json") require(bytes.size <= CATALOG_LIMIT)
            check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
            val temporary = File.createTempFile("knowledge-", ".tmp", file.parentFile)
            try {
                FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { temporary.delete() }
        }
        fun readBounded(file: File, limit: Int): ByteArray {
            require(file.length() in 1..limit.toLong())
            return file.inputStream().use { input ->
                val output = java.io.ByteArrayOutputStream(); val chunk = ByteArray(8192)
                while (true) { val count = input.read(chunk); if (count < 0) break
                    require(output.size() + count <= limit); output.write(chunk, 0, count)
                }
                output.toByteArray()
            }
        }
    }
}
