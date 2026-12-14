package com.bluegrain.garageaid

import android.content.Context
import com.bluegrain.obdscript.Json
import com.bluegrain.obdscript.Trust
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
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
internal fun obdSetupExchange(event: ObdSetupEvent): JSONObject? {
    val command = event.command
    if (!setupCommand.matches(command)) return null
    val evidence = event.adapterEvidence
    val wire = runCatching {
        Base64.getDecoder().decode(evidence["wire_command_base64"] as String).toString(Charsets.US_ASCII) to
            Base64.getDecoder().decode(evidence["wire_reply_base64"] as String).toString(Charsets.ISO_8859_1)
    }.getOrNull() ?: return null
    val reply = wire.second
    if (wire.first != "$command\r" || reply.length > 2048 ||
        reply.any { it.code !in 32..126 && it !in "\t\r\n" } ||
        reply.count { it == '>' } != if (event.complete) 1 else 0) return null
    if (event.complete && !reply.endsWith('>')) return null
    val allowed = reply.removeSuffix(">").split('\r', '\n').all { raw ->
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

    fun report(): JSONObject? = reports.guided(adapter)
    fun case(report: JSONObject): JSONObject? = reports.investigation(report.getString("id"))
    fun receipt(report: JSONObject): JSONObject? = reports.receipt(report.getString("id"))
    fun result(report: JSONObject): JSONObject? = trials.result(report.getString("id"))
    fun trial(report: JSONObject): ObdTrial? = runCatching { trials.cached(report.getString("id"), installation, adapter) }.getOrNull()
    fun downloadedBefore(report: JSONObject): Boolean = trials.downloadedBefore(report.getString("id"))
    fun active(): ObdTrial? = trials.active(installation, adapter)
    fun revert() { pinned(); trials.revert(adapter, false) }

    val blocked: String? get() = when {
        unidentifiedUsb || transport == "udp" -> null // A descriptor-only case explains the native limitation.
        connection.draft.bluetooth && !BluetoothReadiness.validAddress(connection.draft.address) ->
            "Choose the adapter’s exact Bluetooth device in Connection."
        !connection.guidedTestReady -> connection.issue?.instructions ?: "Complete adapter access and connection settings."
        else -> null
    }

    /** True when the standard bridge verified a vehicle reply and setup can finish. */
    suspend fun collect(): Boolean {
        pinned()
        connection.refresh()
        val unsupportedUsb = if (unidentifiedUsb) checkNotNull(connection.usbRows.singleOrNull { row ->
            obdConnectionInvestigation(prefs, connection, row).getString("adapter_sha256") == adapter
        }) { "The USB attachment changed. Reopen the device list and select it again." } else null
        val baseline = packages.selectedPayload { it.family == null }
        val observed = obdConnectionInvestigation(prefs, connection)
        val attempt = when {
            unidentifiedUsb -> emptyAttempt(baseline, "unsupported_transport")
            transport == "udp" -> emptyAttempt(baseline, "open")
            blocked != null -> emptyAttempt(baseline, "access")
            else -> {
                authorize()
                inspect(baseline, ::authorize).also {
                    connection.recordGuidedLinkCheck(when (it.getString("step")) {
                        "open" -> AdapterLinkCheck.FAILED
                        "ble_mapping", "initialization", "unsupported_protocol", "vehicle_reply", "ready" ->
                            AdapterLinkCheck.REACHED
                        else -> null
                    })
                }
            }
        }
        pinned()
        currentCoroutineContext().ensureActive()
        if (attempt.getString("step") == "ready") {
            connection.completeGuidedSetup()
            return true
        }
        val target = obdInvestigationTarget(installation, adapter, when (transport) {
            "ble" -> "Bluetooth LE adapter"
            "classic" -> "Bluetooth Classic adapter"
            "usb" -> "USB adapter"
            else -> "Wi-Fi adapter"
        }, transport, unsupportedUsb?.let { if (it.permitted) "granted" else "denied" } ?: observed.getString("access"))
        target.put("package_sha256", baseline.digest)
        target.put("usb_descriptor", descriptor)
        target.put("setup", JSONObject().put("app_version", BuildConfig.VERSION_NAME)
            .put("bridge_major", 1).put("attempt", attempt))
        val claims = JSONObject().put("evidence_origin", "live_user_connection").put("operation", "discovery")
            .put("symptom", "Adapter setup").put("expected", "").put("observed_behavior", "")
            .put("engine", "").put("transmission", "").put("controller", "")
        val report = reports.create(null, claims, investigation = target)
        reports.selectGuided(adapter, report.getString("id"))
        return false
    }

    private fun emptyAttempt(script: ObdSelectedScript, step: String): JSONObject = JSONObject()
        .put("step", step).put("package_sha256", script.digest).put("source_sha256", Trust.sha(script.bytes))
        .put("host_sha256", BuildConfig.OBD_SCRIPT_HOST_SHA256)
        .put("package_version", Json.string(Json.map(Json.parse(script.bytes, Trust.PACKAGE_LIMIT))["version"]))
        .put("exchanges", JSONArray()).put("ble_services", JSONArray())

    private suspend fun inspect(script: ObdSelectedScript, checkTarget: () -> Unit): JSONObject {
        check(withTimeoutOrNull(5000) {
            while (ObdScriptProcesses.alive()) delay(25)
            true
        } == true) { "The previous adapter connection is still closing. Start a fresh check." }
        checkTarget()
        var inventory = emptyList<Map<String, Any?>>()
        var retained: ObdRead? = null
        var error: Exception? = null
        val discovery = try {
            ObdReader.discover(connection.guidedConnector(script, checkTarget) { inventory = it }, onRetained = { retained = it })
        } catch (error: CancellationException) { throw error }
        catch (failure: Exception) {
            error = failure
            null
        }
        checkTarget()
        val trace = retained?.setupEvents.orEmpty()
        if (trace.isEmpty() && error is ObdScriptRuntimeException) throw error
        val failure = error?.message
        val safe = trace.mapNotNull(::obdSetupExchange)
        val protocol = discovery?.protocol ?: retained?.discoveredProtocol
        val supportReply = safe.lastOrNull { it.optString("command") == "0100" }?.optString("reply").orEmpty()
        val noVehicleReply = supportReply.split('\r', '\n').any {
            it.trim().removeSuffix(">").trim().uppercase() in setOf("NO DATA", "UNABLE TO CONNECT", "BUS INIT: ERROR")
        }
        val step = when {
            protocol != null && protocol !in 6..9 && discovery?.ecus?.isNotEmpty() != true -> "unsupported_protocol"
            trace.size != safe.size || safe.any { !it.getBoolean("complete") || !it.getBoolean("acknowledged") } -> "interrupted"
            discovery?.ecus?.isNotEmpty() == true -> "ready"
            discovery != null || noVehicleReply && failure == "Vehicle protocol could not be identified" -> "vehicle_reply"
            safe.isNotEmpty() && (failure?.startsWith("Adapter rejected setting ") == true ||
                failure == "Vehicle protocol could not be identified") -> "initialization"
            inventory.isNotEmpty() && failure == "No unambiguous supported BLE layout" && trace.isEmpty() -> "ble_mapping"
            trace.isNotEmpty() -> "interrupted"
            else -> "open"
        }
        return emptyAttempt(script, step).put("exchanges", JSONArray(safe)).put("ble_services", JSONArray(inventory))
            .put("protocol", protocol)
    }

    private suspend fun <T> network(task: suspend (BackendClient) -> T): T {
        pinned()
        val client = BackendClient(prefs)
        try { return withTimeout(20_000) { task(client) }.also { pinned() } }
        finally { client.close() }
    }

    suspend fun send(report: JSONObject) {
        reports.submit(report) { payload -> network { JSONObject(it.json("/v1/diagnostics/reports", payload)) } }
    }

    suspend fun refresh(report: JSONObject): JSONObject {
        val id = report.getString("id")
        val detail = network { JSONObject(it.json("/v1/diagnostics/reports/$id/investigation")) }
        reports.saveInvestigation(id, detail)
        trials.reconcile(id, detail)
        if (detail.optBoolean("trial_available") && trial(report) == null) {
            val bytes = network { it.knowledgeBytes("/v1/diagnostics/reports/$id/trial?installation_id=$installation", Trust.PACKAGE_LIMIT) }
            trials.download(detail, installation, bytes)
        }
        return detail
    }

    suspend fun test(report: JSONObject, trial: ObdTrial): JSONObject {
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
        trials.saveResult(id, attempt, result)
        fun authorizedTest() {
            authorize()
            check(wifiRoute() == route) { "The phone changed Wi-Fi networks. Start a fresh test." }
            check(trials.cached(id, installation, adapter)?.envelopeDigest == trial.envelopeDigest) {
                "The private fix expired or was withdrawn."
            }
        }
        val original = report.getJSONObject("investigation").getJSONObject("setup").getJSONObject("attempt")
        val before = inspect(baseline, ::authorizedTest)
        val step = before.getString("step")
        if (step != original.getString("step") || step !in setOf("ble_mapping", "initialization", "vehicle_reply") ||
            !obdRepeatsSetup(before, original)) {
            result.put("detail", "The original failure did not recur with the same evidence.")
        } else {
            val after = inspect(checkNotNull(trial.selection), ::authorizedTest)
            if (after.getString("step") == "ready" && after.optInt("protocol") in 6..9 &&
                obdAttemptInventory(before) == obdAttemptInventory(after)) {
                result.put("status", "Worked").put("detail", "The fix received a complete ECU support reply.")
                result.put("submission", JSONObject().put("id", attempt).put("installation_id", installation)
                    .put("adapter_sha256", adapter).put("envelope_sha256", trial.envelopeDigest)
                    .put("baseline", before).put("candidate", after))
            } else {
                result.put("detail", "The fix did not receive a complete, verifiable ECU support reply.")
            }
        }
        currentCoroutineContext().ensureActive()
        authorizedTest()
        trials.saveResult(id, attempt, result)
        return result
    }

    suspend fun sendResult(report: JSONObject, outcome: JSONObject): JSONObject {
        val id = report.getString("id")
        val submission = outcome.getJSONObject("submission")
        val attempt = submission.getString("id")
        val path = "/v1/diagnostics/reports/$id/trial-result"
        val receipt = network { JSONObject(it.json(path, submission)) }
        val readback = network { JSONObject(it.json("$path?installation_id=$installation&attempt_id=$attempt")) }
        check(Json.write(Json.parse(receipt.toString(), 32 * 1024)) == Json.write(Json.parse(readback.toString(), 32 * 1024))
            && readback.getString("status") == "archived" && readback.getString("case_id") == id &&
            readback.getString("attempt_id") == attempt &&
            readback.getString("envelope_sha256") == outcome.getString("envelope_sha256") &&
            readback.getString("package_sha256") == submission.getJSONObject("candidate").getString("package_sha256")) {
            "The private archive could not be verified. Retry sending the same result."
        }
        outcome.put("archive", readback)
        trials.saveResult(id, attempt, outcome)
        return outcome
    }

    fun use(trial: ObdTrial) {
        authorize()
        trials.enable(trial, installation, adapter)
    }
}

internal fun guidedAdapterReportExists(context: Context, prefs: GarageAidPreferences, connection: ObdConnectionState): Boolean =
    runCatching {
        val adapter = obdConnectionInvestigation(prefs, connection).getString("adapter_sha256")
        ObdReportStore(context, prefs.accountKey).hasGuided(adapter)
    }.getOrDefault(false)
