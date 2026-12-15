package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import com.bluegrain.obdscript.Json
import com.bluegrain.obdscript.Trust
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

internal data class ObdTrial(val baseline: String, val caseId: String, val envelopeDigest: String,
    val selection: ObdSelectedScript? = null, val definition: ObdTrialDefinition? = null,
    val guided: Boolean = false)

/** Private trial files do not participate in the stable updater's selection or catalog. */
internal class ObdTrialStore(private val context: Context, private val account: String) {
    private val directory = File(context.noBackupFilesDir, "obd-trials/$account")
    private val packages = ObdScriptPackages(context)

    private fun record(name: String) = AtomicFile(File(directory, name))
    private fun caseId(id: String): String = UUID.fromString(id).toString().also { require(it == id) }
    private fun digest(id: String): String = id.also { require(it.matches(Regex("[a-f0-9]{64}"))) }
    private fun load(name: String, limit: Int = Trust.PACKAGE_LIMIT): ByteArray? =
        try { record(name).openRead().use { input ->
            val bytes = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                require(bytes.size() + read <= limit)
                bytes.write(chunk, 0, read)
            }
            bytes.toByteArray()
        } }
        catch (_: java.io.FileNotFoundException) { null }
    private fun save(name: String, bytes: ByteArray) {
        require(bytes.size <= Trust.PACKAGE_LIMIT)
        check(directory.mkdirs() || directory.isDirectory)
        val file = record(name)
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (error: Throwable) { file.failWrite(stream); throw error }
    }

    private fun verified(case: JSONObject, installation: String, adapter: String, envelope: ByteArray): ObdTrial {
        check(BuildConfig.OBD_TRIALS_ENABLED)
        val id = caseId(case.getString("id"))
        val now = Instant.now().epochSecond
        val (root, _, trustedTime) = checkNotNull(packages.trustState()) { "Trial signing trust has not been provisioned" }
        check(now >= trustedTime) { "Check the phone clock and refresh package trust" }
        val grant = Trust.trial(root, envelope, case.getString("owner_sha256"), installation,
            id, adapter, case.getString("evidence_sha256"), now)
        val target = case.getJSONObject("target")
        val bytes = Trust.base64(grant["candidate"])
        val digest = Json.string(grant["candidate_sha256"])
        val baseline = Json.string(grant["baseline_sha256"])
        packages.checkAllowed(digest, digest, newConnection = true)
        val envelopeDigest = Trust.sha(envelope)
        packages.checkAllowed(envelopeDigest, digest, newConnection = true)
        return if (grant["kind"] == "bridge") {
            require(baseline == target.getString("package_sha256"))
            require(Trust.packagePayload(bytes, BuildConfig.VERSION_CODE, ObdScriptPackages.capabilities)["id"] == "standard-elm")
            val family = obdPackageFamily(bytes)
            if (family?.transport == "ble") {
                val services = Json.array(Json.parse(case.getJSONArray("ble_services").toString(), 32 * 1024)).map(Json::map)
                require(family.matches("ble.gatt", services))
            }
            ObdTrial(baseline, id, envelopeDigest, selection = ObdSelectedScript(bytes, digest, family),
                guided = case.optBoolean("guided_setup"))
        } else {
            val request = target.getString("request")
            val protocol = target.getInt("protocol")
            val ecu = target.getString("ecu")
            require(baseline == target.getString("definition_sha256") && grant["request"] == request &&
                Json.integer(grant["protocol"]).toInt() == protocol && grant["ecu"] == ecu)
            val definition = ObdTrialDefinition(Trust.definition(root, bytes, request, now), digest, ObdEcu(protocol, ecu))
            ObdTrial(baseline, id, envelopeDigest, definition = definition)
        }
    }

    fun download(case: JSONObject, installation: String, envelope: ByteArray) {
        val trial = verified(case, installation, case.getJSONObject("target").getString("adapter_sha256"), envelope)
        require(case.optString("trial_sha256") == trial.envelopeDigest) { "The available trial changed. Refresh the case before downloading again." }
        if (trial.definition != null) save("${trial.definition.digest}.definition", Trust.base64(
            Json.map(Json.parse(Trust.payload(envelope, Trust.PACKAGE_LIMIT), Trust.PACKAGE_LIMIT))["candidate"]))
        save("${trial.caseId}.case", case.toString().toByteArray())
        save("${trial.caseId}.gaobd", envelope)
    }

    fun cached(id: String, installation: String, adapter: String): ObdTrial? {
        val safe = caseId(id)
        val case = load("$safe.case")?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: return null
        val envelope = load("$safe.gaobd") ?: return null
        return verified(case, installation, adapter, envelope)
    }

    fun downloadedBefore(id: String): Boolean = record("${caseId(id)}.case").baseFile.isFile

    fun remove(id: String) = record("${caseId(id)}.gaobd").delete()

    fun refreshableCases(): List<String> {
        val files = directory.listFiles().orEmpty()
        val activeCases = files.filter { it.name.endsWith(".active") }.mapNotNull { file ->
            runCatching { JSONObject(load(file.name, 4096)!!.toString(Charsets.UTF_8)).getString("case_id") }.getOrNull()
        }
        val cached = files.filter { it.name.matches(Regex("[0-9a-f-]{36}\\.gaobd")) }
            .sortedByDescending { it.lastModified() }.map { it.name.removeSuffix(".gaobd") }.take(8)
        return (activeCases + cached).distinct().filter { runCatching { caseId(it) }.isSuccess }
    }

    fun reconcile(id: String, status: JSONObject) {
        require(status.getString("id") == caseId(id))
        val local = load("$id.gaobd") ?: return
        if (!status.optBoolean("trial_available") || status.optString("trial_sha256") != Trust.sha(local)) remove(id)
    }

    fun result(id: String): JSONObject? = load("${caseId(id)}.result")?.let { JSONObject(it.toString(Charsets.UTF_8)) }

    fun saveResult(id: String, attempt: String, result: JSONObject) {
        val bytes = result.toString().toByteArray()
        save("$id.$attempt.result", bytes)
        save("$id.result", bytes)
    }

    fun active(installation: String, adapter: String, definition: Boolean = false): ObdTrial? = runCatching {
        val use = load(activeFile(adapter, definition), 4096)?.let { JSONObject(it.toString(Charsets.UTF_8)) }
            ?: return null
        cached(use.getString("case_id"), installation, adapter)?.takeIf {
            it.envelopeDigest == use.getString("envelope_sha256") && (!it.guided || use.optBoolean("live_verified"))
        }
    }.getOrNull()

    private fun activeFile(adapter: String, definition: Boolean) = "${digest(adapter)}.${if (definition) "definition" else "bridge"}.active"

    fun revert(adapter: String, definition: Boolean) = record(activeFile(adapter, definition)).delete()

    fun resetBridge(adapter: String) {
        val active = record(activeFile(adapter, false))
        active.delete()
        check(!active.baseFile.exists()) { "Could not clear the applied adapter fix. Try again." }
    }

    private fun archivedLiveReading(trial: ObdTrial, result: JSONObject?): Boolean {
        val archive = result?.optJSONObject("archive") ?: return false
        val submission = result.optJSONObject("submission") ?: return false
        val candidate = submission.optJSONObject("candidate") ?: return false
        return result.optJSONObject("reading") != null && candidate.optJSONObject("reading") != null &&
            archive.optString("status") == "archived" && archive.optString("case_id") == trial.caseId &&
            archive.optString("attempt_id") == submission.optString("id") &&
            archive.optString("envelope_sha256") == trial.envelopeDigest &&
            archive.optString("package_sha256") == trial.selection?.digest
    }

    fun enable(trial: ObdTrial, installation: String, adapter: String) {
        val result = result(trial.caseId)
        val retained = cached(trial.caseId, installation, adapter)
        check(retained != null && retained.envelopeDigest == trial.envelopeDigest &&
            result?.optString("status") == "Worked" && result.optString("envelope_sha256") == trial.envelopeDigest &&
            (!retained.guided || archivedLiveReading(retained, result))) {
            "Test this exact fix before enabling it"
        }
        save(activeFile(adapter, trial.definition != null), JSONObject().put("case_id", trial.caseId)
            .put("envelope_sha256", trial.envelopeDigest).put("live_verified", retained.guided).toString().toByteArray())
    }

    suspend fun compare(trial: ObdTrial,
        connector: suspend (ObdSelectedScript) -> ObdConnector): JSONObject {
        val id = trial.caseId
        val baseline = packages.selectedPayload()
        check(baseline.digest == trial.baseline) { "The stable package changed. Ask for a trial against the installed version." }
        val attempt = UUID.randomUUID().toString()
        val result = JSONObject().put("envelope_sha256", trial.envelopeDigest)
            .put("attempt", attempt).put("status", "Inconclusive")
            .put("detail", "Comparison interrupted. Start a fresh foreground test to try again.")
        fun checkpoint() = saveResult(id, attempt, result)
        checkpoint()
        suspend fun discover(key: String, script: ObdSelectedScript): Pair<ObdDiscovery?, ObdRead?> {
            var trace: ObdRead? = null
            val discovery = try {
                ObdReader.discover(connector(script), onRetained = { read ->
                    trace = read
                    val setup = JSONArray()
                    read.setupEvents.forEach {
                        setup.put(JSONObject().put("command", it.command).put("text", it.text)
                            .put("complete", it.complete).put("observed_at", it.observedAt)
                            .put("adapter_evidence", JSONObject(it.adapterEvidence)))
                    }
                    save("$id.$attempt.$key", JSONObject().put("attempt", attempt)
                        .put("package_sha256", script.digest).put("setup", setup).put("failure", read.failure)
                        .toString().toByteArray())
                })
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                result.put("detail", error.obdMessage("The adapter disconnected before the comparison finished."))
                null
            }
            return discovery to trace
        }
        fun completeAttempt(read: ObdRead?): Boolean = read?.setupEvents?.lastOrNull()?.let {
            it.complete && it.adapterEvidence["write_completed"] == true
        } == true
        val (before, baselineTrace) = discover("baseline", baseline)
        if (!completeAttempt(baselineTrace)) {
            result.put("detail", "The baseline was interrupted or its last write is uncertain. Start a fresh test to continue.")
        } else if (before?.ecus?.isNotEmpty() == true) {
            result.put("detail", "The installed package received a complete ECU support reply. The reported failure did not recur.")
        } else {
            val (after, candidateTrace) = discover("candidate", checkNotNull(trial.selection))
            when {
                !completeAttempt(candidateTrace) -> result.put("detail", "The candidate check ended without a complete adapter reply.")
                after?.ecus?.isNotEmpty() == true -> result.put("status", "Worked").put("detail",
                    "The fix received complete ECU support on protocol ${after.protocol} from ${after.ecus.joinToString { it.address }}.")
                else -> result.put("status", "Failed").put("detail", "The fix completed its check without a complete ECU support reply.")
            }
        }
        checkpoint()
        return result
    }

    suspend fun compareDefinition(trial: ObdTrial, connector: ObdConnector, authorize: () -> Unit): JSONObject {
        val definition = checkNotNull(trial.definition)
        val decoder = ObdDecoder.load(context)
        check(decoder.version == trial.baseline) { "The installed metric definition differs from the trial baseline" }
        val id = trial.caseId
        val attempt = UUID.randomUUID().toString()
        val result = JSONObject().put("envelope_sha256", trial.envelopeDigest)
            .put("attempt", attempt).put("status", "Inconclusive")
            .put("detail", "Comparison interrupted. Start a fresh foreground test to try again.")
        fun checkpoint() = saveResult(id, attempt, result)
        checkpoint()
        authorize()
        val event = try {
            ObdReader.probeMetric(connector, definition.ecu, definition.metric) { read ->
                val raw = read.events.firstOrNull()
                val setup = JSONArray(read.setupEvents.map {
                    JSONObject().put("command", it.command).put("text", it.text).put("complete", it.complete)
                        .put("adapter_evidence", JSONObject(it.adapterEvidence))
                })
                save("$id.$attempt.candidate", JSONObject().put("attempt", attempt).put("setup", setup)
                    .put("reply", raw?.text).put("adapter_evidence", raw?.let { JSONObject(it.adapterEvidence) })
                    .put("interrupted", read.interrupted).toString().toByteArray())
            }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            result.put("detail", error.obdMessage("The ECU check ended before a comparable reply was saved."))
            checkpoint()
            return result
        }
        authorize()
        val payload = ObdPlan.replies(event.text, event.protocol, event.request).singleOrNull {
            ObdPlan.matchesEcu(event.protocol, it.ecu, definition.ecu.address)
        }?.payload
        val previous = payload?.let { runCatching { decoder.decode(event.request, it) }.getOrNull() }
        val candidate = payload?.let { runCatching { definition.decode(it) }.getOrNull() }
        result.put("baseline", previous).put("candidate", candidate)
        when {
            candidate == null -> result.put("status", "Failed").put("detail", "The intended ECU did not supply a valid reply for the reviewed definition.")
            previous != null && previous.opt("value") == candidate.opt("value") && previous.optString("unit") == candidate.optString("unit") ->
                result.put("detail", "Both definitions produced the same value. The reported problem did not recur.")
            else -> result.put("status", "Worked").put("detail",
                "ECU ${definition.ecu.address} returned ${candidate.getDouble("value")} ${candidate.getString("unit")} with the reviewed definition.")
        }
        checkpoint()
        return result
    }
}
