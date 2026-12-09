package com.bluegrain.garageaid

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Opt-in native checks use synthetic files and an isolated account. */
class SystemFilesDeviceTest {
    @Test fun systemFilesImportsStagesAndManagesDocumentsWithoutSending() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidFilesE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap()
        val device = UiDevice.getInstance(instrumentation)
        val resolver = context.contentResolver
        val temporary = mutableListOf<Uri>()
        val prefs = GarageAidPreferences(context)
        var scenario: ActivityScenario<MainActivity>? = null
        var library: LocalLibrary? = null
        fun download(name: String, mime: String, bytes: ByteArray): Uri {
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            temporary += uri
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }
        try {
            context.stopService(Intent(context, GarageAidService::class.java))
            val stopDeadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (GarageAidRuntime.state.value.running && android.os.SystemClock.elapsedRealtime() < stopDeadline) kotlinx.coroutines.delay(50)
            assertFalse("Stop the existing service before using a fixture account", GarageAidRuntime.state.value.running)
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "system-files-${UUID.randomUUID()}"
            prefs.source = ""; prefs.wanted = false; prefs.finishSetup()
            GarageAidRuntime.state.value = GarageAidState()
            val local = LocalLibrary(context, prefs); library = local
            val session = local.newSession("File attachment check"); prefs.selectedDialog = session.id
            val text = download("garageaid-test-notes.txt", "text/plain", "Connector pin 1: 12 V\nPin 2: ground".toByteArray())
            val pdfBytes = java.io.ByteArrayOutputStream().use { out ->
                val pdf = PdfDocument()
                try {
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(400, 600, 1).create())
                    page.canvas.drawText("Wiring diagram", 30f, 60f, Paint().apply { textSize = 24f })
                    pdf.finishPage(page); pdf.writeTo(out)
                } finally { pdf.close() }; out.toByteArray()
            }
            val pdf = download("garageaid-test-diagram.pdf", "application/pdf", pdfBytes)
            val imageBytes = java.io.ByteArrayOutputStream().use { out ->
                val bitmap = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
                try { Canvas(bitmap).drawColor(Color.RED); bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
                finally { bitmap.recycle() }; out.toByteArray()
            }
            val image = download("garageaid-test-image.png", "image/png", imageBytes)
            val imported = FileAttachments.import(context, local, listOf(text, pdf, image), session.id)
            assertEquals(3, local.staged().size)
            assertTrue(local.index.messages(session.id).isEmpty())
            assertArrayEquals(imageBytes, File(imported[2].path).readBytes())
            val backend = BackendClient(prefs)
            try {
                val preparedText = MediaAttachments.prepare(context, imported[0], prefs, backend)
                assertEquals("document", preparedText.getString("kind"))
                assertTrue(preparedText.getString("transcript").contains("12 V"))
                assertEquals(0, preparedText.getJSONArray("frames").length())
                val preparedPdf = MediaAttachments.prepare(context, imported[1], prefs, backend)
                assertEquals(1, preparedPdf.getJSONArray("frames").length())
                assertEquals(960, preparedPdf.getJSONObject("source").getInt("width"))
                val preparedImage = MediaAttachments.prepare(context, imported[2], prefs, backend)
                val bytes = android.util.Base64.decode(preparedImage.getJSONArray("frames").getJSONObject(0).getString("jpeg"), android.util.Base64.DEFAULT)
                assertEquals(0xff.toByte(), bytes[0]); assertEquals(0xd8.toByte(), bytes[1])
            }
            finally { backend.close() }
            val invalid = download("garageaid-test-binary.txt", "text/plain", byteArrayOf(0, 1, 2))
            val count = local.index.media().size
            assertTrue(runCatching { FileAttachments.import(context, local, listOf(text, invalid), session.id) }.isFailure)
            assertEquals(count, local.index.media().size)
            assertEquals(3, local.staged().size)
            val root = LibraryDocumentsProvider.owner(prefs)
            val children = DocumentsContract.buildChildDocumentsUri(LibraryDocumentsProvider.AUTHORITY, root)
            // The app UID can exercise its own provider; external apps need Android's document grants.
            resolver.query(children, null, null, null, null)!!.use { assertEquals(3, it.count) }
            val document = DocumentsContract.buildDocumentUri(LibraryDocumentsProvider.AUTHORITY, "$root:${imported[0].id}")
            DocumentsContract.renameDocument(resolver, document, "Renamed notes.txt")
            local.index.clearStaged(imported[0].id, session.id)
            assertEquals("Renamed notes.txt", local.index.media(imported[0].id)!!.label)
            local.stage(listOf(imported[0].id), session.id, true)
            resolver.openInputStream(document)!!.use { assertTrue(it.readBytes().toString(Charsets.UTF_8).contains("12 V")) }
            assertTrue(runCatching { resolver.openOutputStream(document)?.close() }.isFailure)
            val foreign = DocumentsContract.buildDocumentUri(LibraryDocumentsProvider.AUTHORITY, "other:${imported[0].id}")
            assertTrue(runCatching { resolver.openInputStream(foreign)?.close() }.isFailure)
            scenario = ActivityScenario.launch(MainActivity::class.java)
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("typing")) }
            assertNotNull(device.wait(Until.findObject(By.desc("Attach files")), 5000))
            assertNotNull(device.wait(Until.findObject(By.text("Attached locally · sent with your next question")), 5000))
            val captures = File(context.filesDir, "design-review").apply { mkdirs() }
            assertTrue(device.takeScreenshot(File(captures, "files-conversation.png")))
            device.findObject(By.desc("Attach files")).click()
            assertNotNull(device.wait(Until.findObject(By.pkg("com.google.android.documentsui")), 5000)
                ?: device.wait(Until.findObject(By.pkg("com.android.documentsui")), 5000))
            assertTrue(device.takeScreenshot(File(captures, "files-picker.png")))
            device.pressBack()
            assertEquals(3, local.staged().size)
            assertTrue(local.index.messages(session.id).isEmpty())
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("files")) }
            assertNotNull(device.wait(Until.findObject(By.text("Renamed notes.txt")), 5000))
            assertTrue(device.takeScreenshot(File(captures, "files-management.png")))
            device.pressBack()
            DocumentsContract.deleteDocument(resolver, document)
            local.index.clearStaged(imported[0].id, session.id)
            assertNull(local.index.media(imported[0].id))
            assertFalse(File(imported[0].path).exists())
        } finally {
            scenario?.close()
            library?.let { local ->
                local.index.media().forEach { local.deleteMedia(it.id) }
                local.index.sessions().forEach { local.deleteSession(it.id) }
                local.close()
            }
            temporary.forEach { resolver.delete(it, null, null) }
            val editor = storage.edit().clear()
            original.forEach { (key, value) -> when (value) {
                is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value); is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            } }
            assertTrue(editor.commit()); GarageAidRuntime.state.value = GarageAidState()
        }
    }
}
