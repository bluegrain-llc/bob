package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject

/** Presentation derived from retained evidence, never a live connection receipt. */
internal class ObdCaptureRecovery(private val capture: JSONObject) {
    val acquisition = capture.optJSONObject("acquisition") ?: JSONObject()
    val interrupted = acquisition.optBoolean("interrupted")
    val failure = acquisition.optString("failure").takeUnless { it == "null" }.orEmpty()
    val setup = acquisition.optJSONArray("setup_events") ?: JSONArray()
    private val attempts get() = (0 until setup.length()).map { setup.getJSONObject(it) }
    val confirmedProtocol: Int? get() = attempts.lastOrNull { it.optString("command") == "ATDPN" && it.optBoolean("complete") }
        ?.optString("text")?.trim()?.uppercase()?.removePrefix("A")?.toIntOrNull(16)?.takeIf { it in 1..9 }
    private val unableToConnect = attempts.any { it.optString("command") == "0100" &&
        it.optString("text").uppercase().split('\r', '\n').any { line -> line.trim() == "UNABLE TO CONNECT" } }
    private val adapterReplied = attempts.any { it.optString("command").startsWith("AT") && it.optBoolean("complete") &&
        it.optString("text").trim() == "OK" }
    val title get() = when {
        !interrupted -> "Capture saved on your phone"
        unableToConnect -> "Adapter could not connect to the vehicle"
        failure.contains("protocol changed", true) || failure.contains("Selected ECU", true) -> "Vehicle connection needs a new test"
        failure.contains("protocol could not be identified", true) -> "Vehicle protocol was not confirmed"
        failure.contains("timed out", true) -> "Adapter response timed out"
        failure.contains("disconnected", true) -> "Adapter disconnected during the snapshot"
        failure.contains("does not support", true) || failure.contains("rejected", true) -> "Adapter could not complete the read"
        failure.isBlank() -> "Read stopped before completion"
        else -> "Snapshot interrupted"
    }
    val explanation get() = when {
        unableToConnect -> "The adapter replied to setup commands, then reported UNABLE TO CONNECT. This attempt did not establish vehicle communication."
        interrupted && adapterReplied -> "The adapter replied to setup commands. The snapshot stopped before the read plan finished."
        interrupted -> "The snapshot did not finish. Any received replies and setup attempts are saved on your phone."
        else -> "Received replies are kept locally. Sending the capture is a separate action."
    }
    val requiresDiscovery get() = failure.contains("protocol changed", true) || failure.contains("Selected ECU", true)
    val recovery get() = when {
        requiresDiscovery -> "Test the vehicle connection again and select an ECU from its current replies."
        unableToConnect || (adapterReplied && confirmedProtocol == null) ->
            "Check ignition is on, the adapter is firmly seated and powered, and other OBD apps are closed. Then retry the snapshot. If it fails again, test the vehicle connection again."
        else -> "Check adapter power and its connection. Review adapter access if needed, then retry explicitly."
    }
    val parameterSummary: String get() {
        val results = acquisition.optJSONArray("results") ?: return "Parameter outcomes are unavailable in this older capture."
        val attempted = (0 until results.length()).count { results.getJSONObject(it).optString("status") !in
            setOf("not_attempted", "unsupported", "support_unknown") }
        return if (attempted == 0) "No parameters were read." else "$attempted of ${results.length()} parameters attempted. See details for individual outcomes."
    }
    val protocolSummary: String get() {
        val selected = acquisition.optString("ecu").takeIf { Regex("[0-9A-F]{3}|[0-9A-F]{6}|[0-9A-F]{8}").matches(it) }
        val prior = acquisition.optInt("protocol").takeIf { it in 1..9 }
        val selection = if (selected == null) "Discovery · no ECU selected." else
            "Previously selected ECU $selected${prior?.let { " · protocol $it" }.orEmpty()}."
        return "$selection ${confirmedProtocol?.let { "Protocol $it confirmed during this attempt." } ?: "Protocol not confirmed for this attempt."}"
    }
    /** Bounded diagnostic facts only: no VIN, captured vehicle replies or raw adapter text. */
    fun helpSnapshot() = JSONObject().put("title", title).put("interrupted", interrupted)
        .put("explanation", explanation).put("recovery", recovery).put("parameter_summary", parameterSummary)
        .put("protocol_summary", protocolSummary)
        .put("setup_attempts", setup.length()).put("adapter_replied", adapterReplied)
        .put("vehicle_connection_status", if (unableToConnect) "UNABLE TO CONNECT" else "not established by this summary")
}

/** Local binding authorizes only a new explicit attempt against the same saved target. */
internal fun obdRetryEcu(capture: JSONObject, savedTarget: String?, currentTarget: String, vehicle: ObdVehicle?): ObdEcu? {
    if (savedTarget == null || savedTarget != currentTarget || vehicle == null ||
        capture.optJSONObject("vehicle")?.optString("reference") != vehicle.reference) return null
    val recovery = ObdCaptureRecovery(capture)
    if (!recovery.interrupted || recovery.requiresDiscovery) return null
    val acquisition = recovery.acquisition
    val protocol = acquisition.optInt("protocol")
    val address = acquisition.optString("ecu")
    return if (protocol in 1..9 && Regex("[0-9A-F]{3}|[0-9A-F]{6}|[0-9A-F]{8}").matches(address)) ObdEcu(protocol, address) else null
}
