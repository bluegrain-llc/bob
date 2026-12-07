package com.bluegrain.garageaid

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Bounded opt-in investigation. No Wi-Fi, video, firmware, reset or deletion commands. */
class HeadsetResolutionDeviceTest {
    @Test fun reportsActualBluetoothPhotoDimensions() = runBlocking<Unit> {
        assumeTrue("Headset support is parked", BuildConfig.HEADSET_ENABLED)
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidHeadsetResolutionProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.stopService(Intent(context, GarageAidService::class.java)); delay(500)
        val results = JSONArray()
        fun report() { File(context.filesDir, "headset-resolution.json").writeText(JSONObject().put("target_width", 640).put("target_height", 480).put("results", results).toString()) }
        val source = HeadsetConnection.devices(context).single().first
        suspend fun probe(name: String, send: suspend (HeadsetConnection) -> Unit) {
            val result = JSONObject().put("mode", name); results.put(result); report()
            try {
                HeadsetConnection(context, source.removePrefix("headset:")).use { connection ->
                    connection.connect(); connection.discardNotifications(); send(connection)
                    val bytes = connection.photoBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    check(bounds.outWidth > 0 && bounds.outHeight > 0)
                    result.put("width", bounds.outWidth).put("height", bounds.outHeight).put("bytes", bytes.size)
                }
            } catch (e: Exception) { result.put("error", e.toString()) }
            report(); delay(600)
        }
        probe("GlassX AI photo 0x22/0x31") { it.send(0x22, 0x31) }
        assertTrue(results.getJSONObject(0).has("width"))
        probe("stored photo retrieval 0x37/0x36 index 0") { it.send(0x37, 0); it.send(0x36, 0) }
        // Adjacent photo-mode value only; unsupported firmware may ignore it.
        probe("alternate photo mode 0x22/0x32") { it.send(0x22, 0x32) }
    }
}
