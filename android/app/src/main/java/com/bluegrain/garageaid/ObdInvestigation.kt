package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import android.content.Context

internal fun obdAdapterDigest(scope: String, transport: String, address: String, host: String, port: Int, baud: Int, usb: String?): String {
    val endpoint = when (transport) {
        "classic", "ble" -> address.uppercase()
        "tcp", "udp" -> "$host:$port"
        "usb" -> "$usb:$baud"
        else -> ""
    }
    return MessageDigest.getInstance("SHA-256").digest("$scope\u0000$transport\u0000$endpoint".toByteArray())
        .joinToString("") { "%02x".format(it) }
}

internal fun obdInvestigationTarget(deviceId: String, digest: String, adapter: String, transport: String, access: String) =
    JSONObject().put("installation_id", deviceId)
        .put("adapter_sha256", digest)
        .put("adapter", obdAdapterDescription(adapter)).put("transport", transport).put("access", access)

internal fun obdConfiguredAdapterDigest(prefs: GarageAidPreferences) = obdAdapterDigest(prefs.obdScope,
    prefs.obdTransport, prefs.obdBluetoothAddress, prefs.obdHost, prefs.obdPort, prefs.obdUsbBaud, prefs.obdUsbIdentity?.toString())

internal fun obdTrialConnector(context: Context, prefs: GarageAidPreferences, script: ObdSelectedScript? = null,
    authorize: () -> Unit): ObdConnector {
    authorize()
    val target = when (prefs.obdTransport) {
        "tcp" -> ObdDriverTarget("elm_tcp", host = prefs.obdHost, port = prefs.obdPort)
        "udp" -> ObdDriverTarget("wican_pro_udp", host = prefs.obdHost, port = prefs.obdPort)
        "usb" -> ObdDriverTarget("elm_ftdi", usb = checkNotNull(prefs.obdUsbIdentity) { "Select the attached USB adapter first" }, baud = prefs.obdUsbBaud)
        "ble" -> ObdDriverTarget(ObdCxProfile.ID, address = prefs.obdBluetoothAddress)
        "classic" -> ObdDriverTarget("elm_spp", address = prefs.obdBluetoothAddress)
        else -> error("Select an OBD adapter first")
    }
    return ObdDrivers.connector(context, target, scriptOverride = script, authorize = authorize)
}

internal fun obdConnectionInvestigation(prefs: GarageAidPreferences, connection: ObdConnectionState, usb: ObdUsbRow? = null): JSONObject {
    val draft = connection.draft
    val access = when {
        usb != null && usb.profile == null -> "unidentified"
        draft.transport == "usb" && connection.selectedUsb != null -> if (connection.usbAllowed) "granted" else "denied"
        draft.bluetooth && connection.phone.power == BluetoothPower.PERMISSION_REQUIRED -> "denied"
        draft.bluetooth && connection.phone.power == BluetoothPower.ON && BluetoothReadiness.validAddress(draft.address) -> "granted"
        draft.bluetooth && !BluetoothReadiness.validAddress(draft.address) -> "unidentified"
        else -> "unknown"
    }
    val adapter = usb?.label ?: draft.adapter.ifBlank { DongleTransport.from(draft.transport).title + " adapter" }
    val digest = obdAdapterDigest(prefs.obdScope, draft.transport, draft.address, draft.host, draft.port.toIntOrNull() ?: 0,
        draft.baud, (usb?.identity ?: connection.selectedUsb?.identity)?.toString())
    return obdInvestigationTarget(prefs.deviceId, digest, adapter, draft.transport, access).also { target ->
        (usb ?: connection.selectedUsb)?.takeIf { draft.transport == "usb" }?.let { row ->
            target.put("usb_descriptor", JSONObject().put("vendor", row.identity.vendor).put("product", row.identity.product)
                .put("interfaces", JSONArray(row.interfaces.map { itf ->
                    JSONObject().put("class", itf.interfaceClass).put("subclass", itf.subclass).put("protocol", itf.protocol)
                        .put("endpoints", JSONArray(itf.endpoints.map { ep ->
                            JSONObject().put("type", ep.type).put("direction", ep.direction).put("packet_size", ep.packetSize)
                        }))
                })))
        }
    }
}

internal data class ObdInvestigationEvidence(val target: JSONObject, val capture: JSONObject?)

internal fun obdMetricInvestigation(deviceId: String, sessionId: String, session: JSONObject?, request: String,
    ecu: String, cursor: JSONObject?, rows: List<JSONObject>, support: List<JSONObject>): ObdInvestigationEvidence {
    val exact = cursor?.takeIf { it.optString("request") == request && it.optString("ecu") == ecu }
    val through = cursor?.optLong("seq") ?: Long.MAX_VALUE
    val visible = rows.filter { it.optLong("seq") <= through }
    val window = if (exact == null) visible else listOf(exact)
    val subject = exact ?: visible.lastOrNull { it.optString("request") == request && it.optString("ecu") == ecu }
        ?: support.lastOrNull { it.optLong("seq") <= through && ObdPlan.replies(it.optString("raw_reply"), it.optInt("protocol"), it.optString("request"))
            .any { reply -> reply.ecu == ecu } }
    val pinned = subject?.optJSONObject("investigation_adapter")
    val target = (pinned?.let { JSONObject(it.toString()) }
        ?: obdInvestigationTarget(deviceId, obdAdapterDigest(sessionId, "unknown", "", "", 0, 0, null),
            "Adapter identity unavailable for this reading", "unknown", "unknown"))
        .put("installation_id", deviceId).put("request", request)
    subject?.optJSONObject("adapter_evidence")?.optString("package_sha256")
        ?.takeIf { it.isNotEmpty() }?.let { target.put("package_sha256", it) }
    subject?.optString("decoder_version")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        ?.let { target.put("definition_sha256", it) }
    val protocol = subject?.optInt("protocol")?.takeIf { it in 1..9 }
    protocol?.let { target.put("protocol", it); if (ecu.isNotBlank()) target.put("ecu", ecu) }
    val times = window.mapNotNull { row -> runCatching { Instant.parse(row.getString("observed_at")) }.getOrNull() }
    if (times.isNotEmpty()) target.put("window_start", times.min().toString()).put("window_end", times.max().toString())
    val segment = subject?.optInt("segment")
    fun matches(row: JSONObject) = (segment == null || row.optInt("segment") == segment)
        && (protocol == null || row.optInt("protocol") == protocol)
        && row.optLong("seq") <= through && row.has("raw_reply") && row.optString("status") != "unsupported_or_unknown"
    val candidates = (support.filter(::matches).takeLast(16) + window.filter { it.optString("request") == request && matches(it) }.takeLast(32))
        .distinctBy { listOf(it.optString("request"), it.optString("observed_at"), it.optString("raw_reply")) }
        .sortedBy { Instant.parse(it.getString("observed_at")) }
    val events = JSONArray()
    var size = 0
    for (row in candidates.asReversed()) {
        val event = JSONObject().put("observed_at", row.getString("observed_at")).put("protocol", row.getInt("protocol"))
            .put("request", row.getString("request")).put("text", row.getString("raw_reply"))
            .put("adapter_evidence", row.optJSONObject("adapter_evidence"))
        size += event.toString().toByteArray().size + 1
        if (size > 240 * 1024) break
        events.put(event)
    }
    val capture = if (events.length() == 0) null else JSONObject().put("schema_version", 1).put("origin", "local_reader_unverified")
        .put("vehicle", session?.optJSONObject("vehicle")?.let { vehicle ->
            JSONObject().put("reference", ObdVehicle.from(vehicle).reference).put("dataset", vehicle.getString("dataset")).put("year", vehicle.getInt("year"))
        } ?: JSONObject().put("reference", "unassigned").put("dataset", "unassigned").put("year", 0))
        .put("adapter", target.getString("adapter")).put("events", JSONArray((events.length() - 1 downTo 0).map(events::getJSONObject)))
        .put("provenance", subject?.optJSONObject("reader_provenance"))
    return ObdInvestigationEvidence(target, capture)
}
