package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class HeadsetDeviceTest {
    @Test fun bondedHeadsetRespondsToDirectCameraProtocol() = runBlocking<Unit> {
        assumeTrue("Headset support is parked", BuildConfig.HEADSET_ENABLED)
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidHeadsetProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (InstrumentationRegistry.getArguments().getString("garageaidHeadsetWifi") == "true") {
            context.startActivity(android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            delay(1800)
        }
        fun report(value: org.json.JSONObject) { java.io.File(context.filesDir, "headset-probe.json").writeText(value.toString()) }
        report(org.json.JSONObject().put("status", "running"))
        try {
        val source = HeadsetConnection.devices(context).single()
        HeadsetConnection(context, source.first.removePrefix("headset:")).use { connection ->
            connection.connect()
            connection.send(0x17, 0)
            val battery = connection.response(0x17)
            assertTrue(battery.payload.isNotEmpty())
            android.util.Log.i("GarageAidHeadsetProbe", "E12 camera protocol connected; battery bytes=${battery.payload.size}")
            if (InstrumentationRegistry.getArguments().getString("garageaidHeadsetCapture") == "true") {
                connection.discardNotifications()
                connection.send(0x22, 0x31)
                val bytes = connection.photoBytes()
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                assertTrue(bounds.outWidth > 0 && bounds.outHeight > 0)
                android.util.Log.i("GarageAidHeadsetProbe", "Direct photo: ${bounds.outWidth}x${bounds.outHeight}, ${bytes.size} bytes")
            }
            if (InstrumentationRegistry.getArguments().getString("garageaidHeadsetWifi") == "true") {
                HeadsetTransfer.open(context, connection).use { transfer ->
                    val list = transfer.list()
                    report(org.json.JSONObject().put("status", "wifi_listed").put("media", org.json.JSONArray(list.map { org.json.JSONObject().put("path", it.path).put("date", it.date).put("size", it.size) })))
                    android.util.Log.i("GarageAidHeadsetProbe", "Wi-Fi list: ${list.size} media, ${list.count { it.video }} videos; metadata=${list.take(5).map { listOf(it.path.substringAfterLast('.'), it.date, it.size) }}")
                }
                HeadsetTransfer.finish(connection)
            }

        }
        } catch (e: Throwable) { report(org.json.JSONObject().put("status", "failed").put("error", e.toString())); throw e }
    }
}
