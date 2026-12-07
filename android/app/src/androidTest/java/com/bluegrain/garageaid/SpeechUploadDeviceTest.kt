package com.bluegrain.garageaid

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant

/** Inspect actual BackendClient HTTP bytes: local mode must never attach microphone audio. */
class SpeechUploadDeviceTest {
    @Test fun localUploadsOnlyTextAndCloudUploadsOnlyAudio() = runBlocking<Unit> {
        val prefs = GarageAidPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        val originalUrl = prefs.serverUrl; val originalToken = prefs.token
        val client = BackendClient(prefs)
        val socket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val jpeg = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it); it.toByteArray() }
        bitmap.recycle()
        val frame = VisualFrame(jpeg, Instant.now().toString(), "camera:test", 8, 8)
        try {
            prefs.serverUrl = "http://127.0.0.1:${socket.localPort}"
            prefs.token = "garageaid-upload-test-token-0000000000000000"
            for (local in listOf(true, false)) {
                val received = async(Dispatchers.IO) {
                    socket.accept().use { connection ->
                        connection.soTimeout = 10_000
                        val input = connection.getInputStream()
                        val headers = StringBuilder()
                        while (!headers.endsWith("\r\n\r\n")) {
                            val next = input.read(); check(next >= 0); headers.append(next.toChar())
                        }
                        val length = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(headers)!!.groupValues[1].toInt()
                        val bytes = ByteArray(length)
                        var used = 0
                        while (used < length) { val count = input.read(bytes, used, length - used); check(count > 0); used += count }
                        val body = bytes.toString(Charsets.UTF_8)
                        val fields = Regex("Content-Disposition: form-data; name=\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList()
                        val id = Regex("name=\"request_id\"[\\s\\S]*?\\r\\n\\r\\n([^\\r]+)").find(body)!!.groupValues[1]
                        val json = JSONObject().put("request_id", id).put("transcript", "garage aid look what part is this").put("answer", "Test answer").toString().toByteArray()
                        val output = connection.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        output.write(json); output.flush()
                        fields
                    }
                }
                val response = withTimeout(15_000) {
                    if (local) client.ask("garage aid look what part is this", frame) else client.ask(wav(ByteArray(32000)), frame)
                }
                assertEquals("Test answer", response.answer)
                val fields = received.await()
                assertEquals(setOf("image", "source", "request_id", if (local) "transcript" else "audio"), fields.toSet())
                assertEquals("Duplicate multipart fields", 4, fields.size)
            }
        } finally { socket.close(); client.close(); prefs.serverUrl = originalUrl; prefs.token = originalToken }
    }
}
