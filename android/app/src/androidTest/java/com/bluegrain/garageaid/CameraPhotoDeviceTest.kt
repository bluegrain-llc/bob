package com.bluegrain.garageaid

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Cold-open exposure and encoding probe; no backend, audio, or saved user media. */
class CameraPhotoDeviceTest {
    @Test fun coldOpensPrepareStillPhotosAndMeasureEncoding() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidCameraPhotoE2E") == "true")
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val wanted = prefs.wanted
        context.stopService(Intent(context, GarageAidService::class.java))
        delay(500)
        val activity = instrumentation.startActivitySync(Intent(context, CaptureHarnessActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("visualOnly", true)) as CaptureHarnessActivity
        fun whites(bitmap: Bitmap): Double {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return pixels.count { (it shr 16 and 255) >= 245 && (it shr 8 and 255) >= 245 && (it and 255) >= 245 }.toDouble() / pixels.size
        }
        try {
            repeat(3) { sample ->
                val first = CompletableDeferred<Bitmap>()
                val source = withContext(Dispatchers.Main) {
                    CameraSource.open(context, activity, "camera:0", onFrame = { first.complete(it) }, onLost = {})
                }
                try {
                    val started = SystemClock.elapsedRealtime()
                    val frame = source.capture()
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val firstBitmap = withTimeout(3000) { first.await() }
                    val still = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size)
                    try {
                        assertTrue(frame.jpeg.size > 1000)
                        assertTrue(maxOf(still.width, still.height) <= 1280)
                        val variants = JSONArray()
                        for ((edge, quality) in listOf(1280 to 85, 1280 to 75, 960 to 80, 960 to 75)) {
                            val bitmap = still.fit(edge)
                            val start = SystemClock.elapsedRealtimeNanos()
                            val bytes = ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray() }
                            variants.put(JSONObject().put("edge", edge).put("quality", quality).put("bytes", bytes.size)
                                .put("encode_ms", (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0))
                            if (bitmap !== still) bitmap.recycle()
                        }
                        Log.i("GarageAidCameraPhotoProbe", JSONObject().put("sample", sample).put("capture_ms", elapsed)
                            .put("first_preview_white_fraction", whites(firstBitmap)).put("still_white_fraction", whites(still))
                            .put("saved_bytes", frame.jpeg.size).put("variants", variants).toString())
                    } finally { still.recycle() }
                } finally { withContext(Dispatchers.Main) { source.close() } }
                delay(300)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            prefs.wanted = wanted
        }
    }
}
