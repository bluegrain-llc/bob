package com.bluegrain.garageaid

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

internal object CameraInventory {
    suspend fun list(context: Context, prefs: GarageAidPreferences, screenReady: Boolean = false): JSONArray {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val native = CameraSource.cameras(context)
        val usb = UsbCameraSource.cameras(context)
        val manager = context.getSystemService(UsbManager::class.java)
        val result = JSONArray()
        (native + usb + HeadsetConnection.devices(context)).distinctBy { it.first }.forEach { (id, label) ->
            val usbDevices = manager.deviceList.values.filter { "usb:${it.vendorId}:${it.productId}" == id }
            val access = granted && (!id.startsWith("usb:") || usbDevices.size == 1 && manager.hasPermission(usbDevices.single()))
            result.put(JSONObject().put("id", id).put("name", label).put("type", id.substringBefore(':'))
                .put("photo", true).put("video", supportsVideo(id)).put("connected", true).put("available", access)
                .put("permission_required", !access).put("selected", prefs.source == id).put("configured_default", prefs.configuredCamera == id))
        }
        result.put(JSONObject().put("id", "screen").put("name", "Screen (photo only)").put("type", "screen")
            .put("photo", true).put("video", false).put("connected", true).put("available", screenReady).put("permission_required", !screenReady)
            .put("selected", prefs.source == "screen").put("configured_default", prefs.configuredCamera == "screen"))
        listOf(prefs.source, prefs.configuredCamera).filter { it.isNotBlank() }.distinct().forEach { id ->
            if ((0 until result.length()).none { result.getJSONObject(it).optString("id") == id })
                result.put(JSONObject().put("id", id).put("name", "Disconnected camera").put("type", id.substringBefore(':'))
                    .put("photo", true).put("video", supportsVideo(id)).put("available", false).put("connected", false)
                    .put("permission_required", false).put("selected", prefs.source == id).put("configured_default", prefs.configuredCamera == id))
        }
        return result
    }
    fun resolve(rows: JSONArray, query: String): String? {
        val normalized = query.lowercase()
        val matches = (0 until rows.length()).map { rows.getJSONObject(it) }.filter {
            it.optBoolean("connected") && (it.optString("id") == query || it.optString("name").equals(query, true) ||
                normalized in setOf("front", "rear") && it.optString("name").startsWith(normalized, true))
        }
        return matches.singleOrNull()?.getString("id")
    }
}
