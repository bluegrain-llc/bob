package com.bluegrain.garageaid

import android.content.Context
import com.bluegrain.obdscript.Json
import com.bluegrain.obdscript.Trust
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

internal data class ObdBleMapping(val service: String, val notify: String, val write: String)

/** A unique vendor UART with notifications and acknowledged writes. */
internal fun obdBleMapping(services: List<Map<String, Any?>>): ObdBleMapping? {
    return services.flatMap { service ->
        val uuid = service["uuid"] as? String ?: return@flatMap emptyList()
        if (uuid.startsWith("000018") && uuid.endsWith("-0000-1000-8000-00805f9b34fb")) return@flatMap emptyList()
        val chars = (service["characteristics"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        val notifications = chars.filter { ((it["properties"] as? Number)?.toInt() ?: 0) and 16 != 0 && it["cccd"] == true }
        val writers = chars.filter { ((it["properties"] as? Number)?.toInt() ?: 0) and 8 != 0 }
        val notify = notifications.singleOrNull()?.get("uuid") as? String
        val write = writers.singleOrNull()?.get("uuid") as? String
        if (notifications.isNotEmpty() && writers.isNotEmpty()) {
            // Count a service with ambiguous endpoints as an ambiguous match.
            if (notify == null || write == null || notify == write) listOf(null, null)
            else listOf(ObdBleMapping(uuid, notify, write))
        } else emptyList()
    }.singleOrNull()
}

internal data class ObdAdapterFamily(val transport: String, val inventory: List<String>, val mapping: ObdBleMapping?) {
    fun matches(transport: String?, services: List<Map<String, Any?>>): Boolean =
        this.transport == "ble" && transport == "ble.gatt" &&
            mapping != null && mapping == obdBleMapping(services) && inventory == obdBleInventory(services)
}

internal fun obdBleInventory(services: List<Map<String, Any?>>): List<String> = services.map { service ->
    val chars = (service["characteristics"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
    "${service["uuid"]}:" + chars.map { "${it["uuid"]}:${it["properties"]}:${it["cccd"]}" }.sorted().joinToString(",")
}.sorted()

internal fun obdPackageFamily(packageBytes: ByteArray): ObdAdapterFamily? {
    val document = Json.map(Json.parse(packageBytes, Trust.PACKAGE_LIMIT))
    val module = Json.array(document["modules"]).map(Json::map).singleOrNull { it["path"] == "adapter-family.js" }
        ?: return null
    val marker = Json.string(module["source"]).trim()
    require(marker.startsWith("// "))
    val family = Json.map(Json.parse(marker.removePrefix("// "), 32 * 1024))
    val transport = Json.string(family["transport"])
    if (transport == "private_only") return ObdAdapterFamily(transport, emptyList(), null)
    require(transport == "ble")
    val services = Json.array(family["services"]).map(Json::map)
    val mapping = checkNotNull(obdBleMapping(services))
    require(Json.array(family["mapping"]) == listOf(mapping.service, mapping.notify, mapping.write))
    return ObdAdapterFamily(transport, obdBleInventory(services), mapping)
}

private fun obdAttemptInventory(attempt: JSONObject): List<String> =
    obdBleInventory(Json.array(Json.parse(attempt.getJSONArray("ble_services").toString(), 32 * 1024)).map(Json::map))

private fun obdRepeatsSetup(attempt: JSONObject, original: JSONObject): Boolean {
    fun exchanges(attempt: JSONObject): List<Pair<String, String>>? {
        val rows = attempt.getJSONArray("exchanges")
        return List(rows.length()) { rows.getJSONObject(it) }.map { row ->
            if (!row.getBoolean("complete") || !row.getBoolean("acknowledged")) return null
            val command = row.getString("command")
            val reply = row.getString("reply").removeSuffix(">").split('\r', '\n')
                .map(String::trim).filter { it.isNotEmpty() && !it.equals(command, ignoreCase = true) }
                .joinToString(" ").uppercase()
            command to reply
        }
    }
    return obdAttemptInventory(attempt) == obdAttemptInventory(original) &&
        listOf("host_sha256", "source_sha256", "package_sha256").all { attempt.optString(it) == original.optString(it) } &&
        exchanges(attempt)?.let { it == exchanges(original) } == true
}

private val setupCommand = Regex("AT(?:D|Z|E0|L0|S1|H1|CAF1|CFC1|SP[0-9]|DPN)|0100")
private val banner = Regex("ELM(?:327|329) V[0-9.A-F]{1,8}")
private val support = Regex("(?:[0-9A-F]{3}|[0-9A-F]{8})064100[0-9A-F]{8}(?:[0-9A-F]{2})?")
private val statuses = setOf("OK", "?", "NO DATA", "UNABLE TO CONNECT", "BUS INIT: ERROR",
    "BUS ERROR", "CAN ERROR", "STOPPED", "SEARCHING...")

/** Discard unexpected reply bytes before any guided case or result can be sent. */
internal fun obdSetupExchange(event: ObdSetupEvent, transport: String? = null): JSONObject? {
    val command = event.command
    if (!setupCommand.matches(command)) return null
    val evidence = event.adapterEvidence
    val wire = runCatching {
        Base64.getDecoder().decode(evidence["wire_command_base64"] as String).toString(Charsets.US_ASCII) to
            Base64.getDecoder().decode(evidence["wire_reply_base64"] as String).toString(Charsets.ISO_8859_1)
    }.getOrNull() ?: return null
    val reply = wire.second
    val suffix = ObdScriptReadPolicy.hasBleSetupSearchStatus(transport, command, reply)
    if (wire.first != "$command\r" || reply.length > 2048 ||
        reply.any { it.code !in 32..126 && it !in "\t\r\n" } ||
        reply.count { it == '>' } != if (event.complete) 1 else 0) return null
    if (event.complete && !reply.endsWith('>') && !suffix) return null
    val allowed = suffix || reply.removeSuffix(">").split('\r', '\n').all { raw ->
        val line = raw.trim().uppercase()
        line.isEmpty() || line == command || line in statuses ||
            command == "ATDPN" && Regex("A?[0-9]").matches(line) ||
            command in setOf("ATD", "ATZ") && banner.matches(line) ||
            command == "0100" && support.matches(line.filterNot(Char::isWhitespace))
    }
    return if (allowed) JSONObject().put("command", command).put("reply", reply)
        .put("acknowledged", evidence["write_completed"] == true).put("complete", event.complete) else null
}

internal class ObdAdapterSetup(
    private val context: Context, private val prefs: GarageAidPreferences, private val connection: ObdConnectionState,
    selected: JSONObject,
) {
    private val account = prefs.accountKey
    private val scope = prefs.obdScope
    private val installation = prefs.deviceId
    private val fingerprint = connection.fingerprint
    val adapter = selected.getString("adapter_sha256")
    val transport = selected.getString("transport")
    private val descriptor = selected.optJSONObject("usb_descriptor")
    private val unidentifiedUsb = transport == "usb" && selected.optString("access") == "unidentified"
    private val reports = ObdReportStore(context, account)
    private val packages = ObdScriptPackages(context)
    private val trials = ObdTrialStore(context, account)
    private val decoder by lazy { ObdDecoder.load(context) }
    val scopeKey get() = scope

    fun run(): JSONObject? = reports.setupRun(adapter)
    fun checkpoint(run: JSONObject) = reports.saveSetupRun(adapter, run)
    fun approvedReport(run: JSONObject): JSONObject? = reports.setupReport(run.getString("id"))

    private fun pinned() {
        check(prefs.accountKey == account && prefs.obdScope == scope && prefs.deviceId == installation &&
            connection.fingerprint == fingerprint) { "Adapter or account changed. Reopen adapter setup." }
    }
    private fun authorize() {
        pinned()
        check(!ObdMonitoringService.sourceBusy && connection.busy.isEmpty()) { "Stop the active adapter operation first." }
        check(obdConnectionInvestigation(prefs, connection).getString("adapter_sha256") == adapter) {
            "The selected adapter changed. Reopen adapter setup."
        }
    }

    fun case(report: JSONObject): JSONObject? = reports.investigation(report.getString("id"))
    fun active(): ObdTrial? = trials.active(installation, adapter)

    val blocked: String? get() = when {
        unidentifiedUsb -> "This adapter needs native transport support."
        !connection.guidedTestReady -> connection.issue?.guidance() ?: "Complete adapter access and connection settings."
        else -> null
    }

    private fun AdapterIssue.guidance() = listOf(title, instructions).filter(String::isNotBlank).joinToString(". ")

    suspend fun collect(id: String, onVehicleCheck: () -> Unit): JSONObject {
        pinned()
        connection.refresh()
        check(blocked == null) { blocked.orEmpty() }
        val baseline = packages.selectedPayload { it.family == null }
        val observed = obdConnectionInvestigation(prefs, connection)
        authorize()
        val attempt = inspect(baseline, ::authorize, onVehicleCheck)
        pinned()
        currentCoroutineContext().ensureActive()
        val step = attempt.getString("step")
        connection.recordGuidedLinkCheck(when (step) {
            "open" -> AdapterLinkCheck.FAILED
            "ble_discovery", "ble_mapping", "initialization", "unsupported_protocol", "vehicle_reply", "ready",
            "invalid_reading", "unsupported_reading" -> AdapterLinkCheck.REACHED
            else -> null
        })
        if (step == "ready") {
            finishStandard()
            return attempt
        }
        if (!repairSupported(attempt)) return attempt
        val target = obdInvestigationTarget(installation, adapter, when (transport) {
            "ble" -> "Bluetooth LE adapter"
            "classic" -> "Bluetooth Classic adapter"
            "usb" -> "USB adapter"
            else -> "Wi-Fi adapter"
        }, transport, observed.getString("access"))
        target.put("package_sha256", baseline.digest)
        target.put("usb_descriptor", descriptor)
        target.put("setup", JSONObject().put("app_version", BuildConfig.VERSION_NAME)
            .put("bridge_major", 1).put("verification_version", 2)
            .put("attempt", JSONObject(attempt.toString()).apply { remove("failed_command") }))
        val claims = JSONObject().put("evidence_origin", "live_user_connection").put("operation", "discovery")
            .put("symptom", "Adapter setup").put("expected", "").put("observed_behavior", "")
            .put("engine", "").put("transmission", "").put("controller", "")
        reports.create(null, claims, investigation = target, id = id)
        return attempt
    }

    private fun repairSupported(attempt: JSONObject): Boolean {
        if (attempt.getString("step") == "ble_mapping") {
            val services = Json.array(Json.parse(attempt.getJSONArray("ble_services").toString(), 32 * 1024)).map(Json::map)
            return obdBleMapping(services) != null
        }
        if (attempt.getString("step") != "initialization") return false
        val exchanges = attempt.getJSONArray("exchanges")
        val last = exchanges.optJSONObject(exchanges.length() - 1) ?: return false
        val command = last.getString("command")
        val reply = last.getString("reply")
        if (ObdScriptReadPolicy.hasBleSetupSearchStatus("ble.gatt".takeIf { transport == "ble" }, command, reply))
            return true
        val lines = reply.removeSuffix(">").lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && it != command }.toList()
        return when (command) {
            "ATD" -> lines.singleOrNull()?.matches(Regex("ELM327 v[0-9.]{1,8}")) == true
            "ATL0" -> lines == listOf("?")
            "ATCFC1" -> lines == listOf("SEARCHING...", "OK")
            else -> false
        }
    }

    fun finishStandard() {
        pinned()
        trials.revert(adapter, false)
        connection.refresh()
        connection.completeGuidedSetup()
    }

    private fun emptyAttempt(script: ObdSelectedScript, step: String): JSONObject = JSONObject()
        .put("step", step).put("package_sha256", script.digest).put("source_sha256", Trust.sha(script.bytes))
        .put("host_sha256", BuildConfig.OBD_SCRIPT_HOST_SHA256)
        .put("package_version", Json.string(Json.map(Json.parse(script.bytes, Trust.PACKAGE_LIMIT))["version"]))
        .put("exchanges", JSONArray()).put("ble_services", JSONArray())

    private suspend fun inspect(script: ObdSelectedScript, checkTarget: () -> Unit,
        onVehicleCheck: () -> Unit): JSONObject {
        check(withTimeoutOrNull(5000) {
            while (ObdScriptProcesses.alive()) delay(25)
            true
        } == true) { "The previous adapter connection is still closing. Start a fresh check." }
        checkTarget()
        var inventory = emptyList<Map<String, Any?>>()
        var trace = emptyList<ObdSetupEvent>()
        var error: Exception? = null
        val probe = try {
            ObdReader.checkSetup(connection.guidedConnector(script, checkTarget) { inventory = it },
                decoder, { trace = it }, onVehicleCheck)
        } catch (error: CancellationException) { throw error }
        catch (failure: Exception) {
            error = failure
            null
        }
        checkTarget()
        if (trace.isEmpty() && error is ObdScriptRuntimeException) throw error
        if (trace.isEmpty() && error is IllegalStateException) throw error
        val failure = error?.message
        val safe = trace.mapNotNull { obdSetupExchange(it, "ble.gatt".takeIf { transport == "ble" }) }
        val protocol = probe?.protocol
        val supportReply = safe.lastOrNull { it.optString("command") == "0100" }?.optString("reply").orEmpty()
        val noVehicleReply = supportReply.split('\r', '\n').any {
            it.trim().removeSuffix(">").trim().uppercase() in setOf("NO DATA", "UNABLE TO CONNECT", "BUS INIT: ERROR")
        }
        val step = when {
            probe?.reading != null -> "ready"
            probe?.vehicleReplied == true -> if (probe.metricAdvertised) "invalid_reading" else "unsupported_reading"
            error is ObdBleDiscoveryException -> "ble_discovery"
            protocol != null && protocol !in 6..9 -> "unsupported_protocol"
            trace.size != safe.size || safe.any { !it.getBoolean("complete") || !it.getBoolean("acknowledged") } -> "interrupted"
            probe != null || noVehicleReply -> "vehicle_reply"
            safe.isNotEmpty() && (failure?.startsWith("Adapter rejected setting ") == true ||
                safe.last().let { ObdScriptReadPolicy.hasBleSetupSearchStatus("ble.gatt".takeIf { transport == "ble" },
                    it.getString("command"), it.getString("reply")) } ||
                failure == "Vehicle protocol could not be identified") -> "initialization"
            inventory.isNotEmpty() && failure == "No unambiguous supported BLE layout" && trace.isEmpty() -> "ble_mapping"
            trace.isNotEmpty() -> "interrupted"
            else -> "open"
        }
        return emptyAttempt(script, step).put("exchanges", JSONArray(safe)).put("ble_services", JSONArray(inventory))
            .put("protocol", protocol).apply {
                probe?.reading?.let {
                    put("reading", JSONObject().put("command", it.metric.request).put("reply", it.reply)
                        .put("ecu", it.ecu.address).put("name", it.metric.name).put("value", it.value).put("unit", it.unit))
                }
                if (step == "initialization" || step == "interrupted") {
                    trace.lastOrNull()?.command?.takeIf(setupCommand::matches)?.let { put("failed_command", it) }
                }
            }
    }

    suspend fun test(report: JSONObject, trial: ObdTrial, onVehicleCheck: () -> Unit): JSONObject {
        authorize()
        val id = report.getString("id")
        val baseline = packages.selectedPayload { it.family == null }
        check(baseline.digest == trial.baseline) { "The installed package changed. Collect evidence again." }
        fun wifiRoute(): Long? = if (transport == "tcp")
            ObdDrivers.wifiNetwork(context, java.net.InetAddress.getByName(connection.draft.host))?.networkHandle
            else null
        val route = wifiRoute()
        val attempt = UUID.randomUUID().toString()
        val result = JSONObject().put("attempt", attempt).put("envelope_sha256", trial.envelopeDigest)
            .put("status", "Inconclusive").put("detail", "Test interrupted. Start a fresh test to try again.")
        fun authorizedTest() {
            authorize()
            check(wifiRoute() == route) { "The phone changed Wi-Fi networks. Start a fresh test." }
            check(trials.cached(id, installation, adapter)?.envelopeDigest == trial.envelopeDigest) {
                "The private fix expired or was withdrawn."
            }
        }
        val original = report.getJSONObject("investigation").getJSONObject("setup").getJSONObject("attempt")
        val before = inspect(baseline, ::authorizedTest, onVehicleCheck)
        val step = before.getString("step")
        if (step == "ready") {
            return result.put("status", "Standard ready").put("reading", before.getJSONObject("reading"))
        }
        if (step in setOf("open", "interrupted", "ble_discovery")) {
            result.put("status", "Interrupted").put("detail",
                "The adapter connection did not finish. Check the connection before resuming.")
        } else if (step != original.getString("step") || step !in setOf("ble_mapping", "initialization", "vehicle_reply") ||
            !obdRepeatsSetup(before, original)) {
            result.put("detail", "The original failure did not recur with the same evidence.")
        } else {
            val after = inspect(checkNotNull(trial.selection), ::authorizedTest, onVehicleCheck)
            if (after.getString("step") == "ready" && after.optInt("protocol") in 6..9 &&
                after.getJSONArray("exchanges").length() > 0 &&
                obdAttemptInventory(before) == obdAttemptInventory(after)) {
                val reading = after.getJSONObject("reading")
                result.put("status", "Worked").put("detail", "The fix verified a live reading.").put("reading", reading)
                after.put("reading", JSONObject().put("command", reading.getString("command"))
                    .put("reply", reading.getString("reply")).put("ecu", reading.getString("ecu")))
                result.put("submission", JSONObject().put("id", attempt).put("installation_id", installation)
                    .put("adapter_sha256", adapter).put("envelope_sha256", trial.envelopeDigest)
                    .put("baseline", before.apply { remove("failed_command") }).put("candidate", after))
            } else {
                result.put("detail", "The fix did not verify a live reading on this vehicle.")
                if (after.getString("step") in setOf("open", "interrupted", "ble_discovery")) {
                    result.put("status", "Interrupted").put("detail",
                        "The adapter connection was interrupted during the comparison. Reconnect the adapter before resuming.")
                }
            }
        }
        currentCoroutineContext().ensureActive()
        authorizedTest()
        return result
    }

    fun use(trial: ObdTrial, outcome: JSONObject) {
        authorize()
        trials.saveResult(trial.caseId, outcome.getString("attempt"), outcome)
        trials.enable(trial, installation, adapter)
        connection.refresh()
        connection.completeGuidedSetup()
    }
}

internal fun guidedAdapterReportExists(context: Context, prefs: GarageAidPreferences, connection: ObdConnectionState): Boolean =
    runCatching {
        val adapter = obdConnectionInvestigation(prefs, connection).getString("adapter_sha256")
        ObdReportStore(context, prefs.accountKey).setupRun(adapter) != null
    }.getOrDefault(false)
