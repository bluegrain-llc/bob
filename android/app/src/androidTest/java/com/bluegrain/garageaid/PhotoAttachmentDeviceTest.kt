package com.bluegrain.garageaid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PhotoAttachmentDeviceTest {
    @Test fun smallerCameraUploadPreservesOriginalAndScreenText() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("photo-attachment-", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(1280, 960, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.LTGRAY)
        val paint = Paint().apply { color = Color.BLACK; textSize = 36f }
        for (y in 60..900 step 60) canvas.drawText("ALTERNATOR 0123456789 ABC-123", 24f, y.toFloat(), paint)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bitmap.recycle()
        val original = file.readBytes()
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val client = BackendClient(prefs)
        val media = LibraryDatabase.Media().apply {
            id = java.util.UUID.randomUUID().toString(); type = "photo"; status = "ready"
            source = "camera:0"; path = file.absolutePath; width = 1280; height = 960
            created = System.currentTimeMillis()
        }
        try {
            val attachment = MediaAttachments.prepare(context, media, prefs, client)
            val jpeg = Base64.decode(attachment.getJSONArray("frames").getJSONObject(0).getString("jpeg"), Base64.DEFAULT)
            assertTrue(jpeg.size < original.size)
            val uploaded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            try {
                assertEquals(960, uploaded.width)
                assertEquals(720, uploaded.height)
                assertEquals(uploaded.width, attachment.getJSONObject("source").getInt("width"))
                assertEquals(uploaded.height, attachment.getJSONObject("source").getInt("height"))
            } finally { uploaded.recycle() }
            assertArrayEquals(original, file.readBytes())
            media.source = "screen"
            val screen = MediaAttachments.prepare(context, media, prefs, client)
            assertArrayEquals(original, Base64.decode(screen.getJSONArray("frames").getJSONObject(0).getString("jpeg"), Base64.DEFAULT))
            assertEquals(1280, screen.getJSONObject("source").getInt("width"))
            media.status = "processing"
            assertTrue(runCatching { MediaAttachments.prepare(context, media, prefs, client) }.isFailure)
        } finally { client.close(); file.delete() }
    }
}
