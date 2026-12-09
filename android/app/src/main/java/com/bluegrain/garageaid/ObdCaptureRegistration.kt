package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Register the retained capture claim without replacing an edited car profile. */
internal suspend fun registerObdCaptureVehicle(context: Context, prefs: GarageAidPreferences, client: BackendClient, capture: JSONObject) {
    val claim = capture.getJSONObject("vehicle")
    val reference = claim.getString("reference")
    if (!reference.startsWith("vehicle:")) return
    val account = prefs.accountKey
    val id = reference.removePrefix("vehicle:")
    val car = withContext(Dispatchers.IO) { VehicleStore(context, account).vehicles().firstOrNull { it.id == id } }
    check(prefs.accountKey == account) { "Account changed" }
    if (car != null) client.json("/v1/diagnostics/vehicles", car.json())
    if (car == null || car.dataset != claim.getString("dataset") || car.year != claim.getInt("year")) {
        // The legacy registration preserves this historical dataset/year in the
        // owner's version ledger while leaving a newer profile intact.
        val snapshot = JSONObject().put("id", id).put("name", car?.name ?: "Saved capture car")
            .put("dataset", claim.getString("dataset")).put("year", claim.getInt("year"))
        check(prefs.accountKey == account) { "Account changed" }
        client.json("/v1/diagnostics/vehicles", snapshot)
    }
}
