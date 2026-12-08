package com.bluegrain.garageaid

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal object CameraInventory {
    suspend fun list(context: Context, prefs: GarageAidPreferences, screenReady: Boolean = false, selectedCamera: String = prefs.source): JSONArray {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val native = CameraSource.cameras(context)
        val usb = UsbCameraSource.cameras(context)
        val manager = context.getSystemService(UsbManager::class.java)
        val selected = selectedCamera
        val configured = prefs.configuredCamera
        val result = JSONArray()
        (native + usb + HeadsetConnection.devices(context)).distinctBy { it.first }.forEach { (id, label) ->
            val usbDevices = manager.deviceList.values.filter { "usb:${it.vendorId}:${it.productId}" == id }
            val access = granted && (!id.startsWith("usb:") || usbDevices.size == 1 && manager.hasPermission(usbDevices.single()))
            result.put(JSONObject().put("id", id).put("name", label).put("type", id.substringBefore(':'))
                .put("photo", true).put("video", supportsVideo(id)).put("connected", true).put("available", access)
                .put("permissions", JSONArray(listOf(Manifest.permission.CAMERA) + if (id.startsWith("usb:")) listOf("Android USB device consent") else emptyList()))
                .put("permission_required", !access).put("selected", selected == id).put("configured_default", configured == id))
        }
        result.put(JSONObject().put("id", "screen").put("name", "Screen (photo only)").put("type", "screen")
            .put("photo", true).put("video", false).put("connected", true).put("available", screenReady).put("permission_required", !screenReady)
            .put("permissions", JSONArray(listOf("Android screen-sharing consent for each sharing session")))
            .put("selected", selected == "screen").put("configured_default", configured == "screen"))
        listOf(selected, configured).filter { it.isNotBlank() }.distinct().forEach { id ->
            if ((0 until result.length()).none { result.getJSONObject(it).optString("id") == id })
                result.put(JSONObject().put("id", id).put("name", "Disconnected camera").put("type", id.substringBefore(':'))
                    .put("photo", true).put("video", supportsVideo(id)).put("available", false).put("connected", false)
                    .put("permission_required", false).put("selected", selected == id).put("configured_default", configured == id))
        }
        return result
    }
    /** Enumeration failure must not swallow an ordinary question or its original voice clip. */
    suspend fun resolveRequest(query: String, inventory: suspend () -> JSONArray): String? = try {
        resolveRequest(inventory(), query)
    } catch (_: Exception) { currentCoroutineContext().ensureActive(); null }

    /** Inventory failure is explicit context, so a text or spoken question can still reach AI. */
    suspend fun context(context: Context, prefs: GarageAidPreferences, screenReady: Boolean = false, selectedCamera: String = prefs.source): JSONObject {
        val selected = selectedCamera
        val snapshot = JSONObject().put("selected", selected).put("configured_default", prefs.configuredCamera)
        try { snapshot.put("cameras", list(context, prefs, screenReady, selectedCamera = selected)) }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            snapshot.put("cameras", JSONArray()).put("inventory_error", "Camera inventory is unavailable; no views were captured")
        }
        return snapshot.put("integration_gaps", JSONArray(listOf("IP cameras have no supported transport in this app", "Headset camera transport is disabled", "Identical USB vendor/product cameras cannot be distinguished; connect one at a time")))
    }
    fun resolve(rows: JSONArray, query: String): String? {
        val normalized = query.lowercase()
        val matches = (0 until rows.length()).map { rows.getJSONObject(it) }.filter {
            it.optBoolean("connected") && (it.optString("id") == query || it.optString("name").equals(query, true) ||
                normalized in setOf("front", "rear") && it.optString("name").startsWith(normalized, true))
        }
        return matches.singleOrNull()?.getString("id")
    }
    fun requestedCamera(text: String, helperName: String): String? {
        val command = text.trim().removeSuffix(".").removeSuffix("!")
        return Regex("^(?:${Regex.escape(helperName)},? )?(?:switch to|use) (?:the )?(.+)$", RegexOption.IGNORE_CASE)
            .matchEntire(command)?.groupValues?.get(1)?.trim()
    }
    fun resolveRequest(rows: JSONArray, query: String): String? = resolve(rows, query)
        ?: query.takeIf { it.endsWith(" camera", true) }?.dropLast(7)?.let { resolve(rows, it) }
}
