package com.bluegrain.garageaid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.UUID

/** Copies selected files locally. Nothing is uploaded until the user sends a question. */
object FileAttachments {
    const val MAX_BYTES = 20 * 1024 * 1024
    private const val MAX_TEXT_BYTES = 100_000
    private val textExtensions = setOf("txt", "md", "csv", "tsv", "json", "xml", "log", "yaml", "yml")

    suspend fun import(context: Context, library: LocalLibrary, uris: List<Uri>, session: String): List<LibraryDatabase.Media> = withContext(Dispatchers.IO) {
        check(uris.isNotEmpty() && uris.size <= 4) { "Choose up to four files" }
        val added = mutableListOf<LibraryDatabase.Media>()
        try {
            val files = uris.distinct().map { uri ->
                if (uri.authority == LibraryDocumentsProvider.AUTHORITY) {
                    val document = android.provider.DocumentsContract.getDocumentId(uri)
                    val prefix = library.owner + ":"
                    check(document.startsWith(prefix)) { "File unavailable" }
                    checkNotNull(library.index.media(document.removePrefix(prefix))) { "File unavailable" }
                } else {
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }?.take(160)?.replace(Regex("[\\p{Cntrl}/\\\\]"), "_")?.takeIf { it.isNotBlank() } ?: "File"
                    val mime = context.contentResolver.getType(uri).orEmpty()
                    val extension = name.substringAfterLast('.', "").lowercase()
                    val type = when {
                        mime.startsWith("image/") -> "photo"
                        mime.startsWith("video/") -> "video"
                        mime == "application/pdf" || extension == "pdf" -> "document"
                        mime.startsWith("text/") || extension in textExtensions -> "document"
                        else -> error("Choose an image, video, PDF or UTF-8 text document. Export Office documents as PDF first.")
                    }
                    val item = LibraryDatabase.Media().apply {
                        id = UUID.randomUUID().toString(); this.type = type; label = name; source = "file:picker"
                        created = System.currentTimeMillis(); this.session = session
                    }
                    val dir = library.beginWrite(item.id)
                    val file = File(dir, if (type == "document" && (extension == "pdf" || mime == "application/pdf")) "file.pdf" else name)
                    item.path = file.absolutePath; added += item
                    library.index.save(item)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        file.outputStream().use { output ->
                            val buffer = ByteArray(8192); var total = 0
                            while (true) {
                                val count = input.read(buffer); if (count < 0) break
                                total += count; check(total <= MAX_BYTES) { "Each file must be 20 MB or smaller" }
                                output.write(buffer, 0, count)
                            }
                            output.fd.sync()
                        }
                    } ?: error("Could not open $name")
                    check(file.length() > 0) { "$name is empty" }
                    when (type) {
                        "photo" -> {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(item.path, bounds)
                            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unsupported image" }
                            item.width = bounds.outWidth; item.height = bounds.outHeight
                        }
                        "video" -> MediaMetadataRetriever().use {
                            it.setDataSource(item.path)
                            item.durationMs = it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                            check(item.durationMs in 1..120_000) { "Choose a video up to two minutes long" }
                        }
                        else -> if (file.extension == "pdf") pdf(file) { check(it.pageCount in 1..12) { "Choose a PDF with 1–12 pages" } } else text(file)
                    }
                    item.status = "ready"; library.index.save(item); item
                }
            }
            // LocalLibrary validates the complete selection before changing staging.
            library.stage(files.map { it.id }, session, true)
            LibraryDocumentsProvider.notify(context)
            files
        } catch (error: Throwable) {
            added.forEach { item ->
                try {
                    // Consult persisted state: the ready upsert may have failed after changing the object.
                    if (library.index.media(item.id) != null) library.deleteMedia(item.id)
                    else {
                        val directory = File(library.root, item.id)
                        check(!directory.exists() || directory.deleteRecursively()) { "Could not remove the interrupted file" }
                        library.index.deleteMedia(item.id)
                    }
                } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            }
            throw error
        } finally {
            added.forEach { library.endWrite(it.id) }
        }
    }

    private fun <T> pdf(file: File, block: (PdfRenderer) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor -> PdfRenderer(descriptor).use(block) }
    private fun text(file: File): String {
        check(file.length() <= MAX_TEXT_BYTES) { "Text documents must be 100 KB or smaller" }
        val bytes = file.readBytes()
        val content = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        check(content.isNotBlank() && '\u0000' !in content) { "Choose a UTF-8 text document" }
        return content
    }
    fun pageCount(item: LibraryDatabase.Media): Int = if (item.type == "document" && File(item.path).extension == "pdf") pdf(File(item.path)) { it.pageCount } else 0

    fun prepare(item: LibraryDatabase.Media, frameLimit: Int): JSONObject {
        val file = File(item.path); val frames = JSONArray()
        val content = if (file.extension == "pdf") {
            pdf(file) { renderer ->
                check(renderer.pageCount in 1..frameLimit) { "Too many PDF pages for this message. Send fewer files (12 images/pages total)." }
                repeat(renderer.pageCount) { index -> renderer.openPage(index).use { page ->
                    val bitmap = Bitmap.createBitmap(960, 1280, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        val scale = minOf(960f / page.width, 1280f / page.height)
                        val matrix = Matrix().apply { setScale(scale, scale) }
                        page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val jpeg = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it); it.toByteArray() }
                        frames.put(JSONObject().put("timestamp_ms", index).put("jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP)))
                    } finally { bitmap.recycle() }
                } }
            }
            "PDF: ${item.label}. Attached images are pages in order."
        } else text(file)
        return JSONObject().put("id", item.id).put("kind", "document")
            .put("source", JSONObject().put("source_id", "file:picker").put("captured_at", Instant.ofEpochMilli(item.created).toString()).put("width", if (frames.length() > 0) 960 else 0).put("height", if (frames.length() > 0) 1280 else 0))
            .put("frames", frames).put("transcript", content).put("name", item.label)
    }
}
