package com.bluegrain.garageaid

import org.json.JSONObject

/** Register the retained capture claim without replacing an edited car profile. */
internal suspend fun registerObdCaptureVehicle(client: BackendClient, capture: JSONObject) {
    val snapshot = obdCaptureVehicleRegistration(capture) ?: return
    client.json("/v1/diagnostics/vehicles", snapshot)
}

/** Registration shares only the immutable identity already shown in the upload review. */
internal fun obdCaptureVehicleRegistration(capture: JSONObject): JSONObject? {
    val claim = capture.getJSONObject("vehicle")
    val reference = claim.getString("reference")
    if (!reference.startsWith("vehicle:")) return null
    val id = reference.removePrefix("vehicle:")
    // The legacy payload retains historical dataset/year without publishing a current profile.
    return JSONObject().put("id", id).put("name", claim.getString("dataset"))
        .put("dataset", claim.getString("dataset")).put("year", claim.getInt("year"))
}

internal fun obdCaptureVehicleLabel(claim: JSONObject): String =
    if (claim.optString("reference") == "unassigned") "No car selected"
    else "${claim.getString("dataset")} · ${claim.getInt("year")}"
