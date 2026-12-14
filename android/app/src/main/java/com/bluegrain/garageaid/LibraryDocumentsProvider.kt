package com.bluegrain.garageaid

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/** System Files manages the ready files; the private index still serves dialogs and voice tools. */
class LibraryDocumentsProvider : DocumentsProvider() {
    companion object {
        const val AUTHORITY = BuildConfig.APPLICATION_ID + ".files"
        private val documentColumns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        private val rootColumns = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES)
        fun owner(prefs: GarageAidPreferences) = prefs.accountKey.take(24)
        fun mime(item: LibraryDatabase.Media): String = when (item.type) {
            "photo" -> if (item.source == "file:picker") {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(item.path, bounds)
                bounds.outMimeType ?: "image/jpeg"
            } else "image/jpeg"
            "video" -> if (item.source == "file:picker") {
                runCatching { android.media.MediaMetadataRetriever().use {
                    it.setDataSource(item.path)
                    it.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                } }.getOrNull() ?: "application/octet-stream"
            } else "video/mp4"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(item.path).extension.lowercase()) ?: "text/plain"
        }
        fun notify(context: android.content.Context) {
            val root = owner(GarageAidPreferences(context))
            context.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(AUTHORITY, root), null)
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(AUTHORITY), null)
        }
    }
    override fun onCreate() = true
    private fun prefs() = GarageAidPreferences(requireNotNull(context))
    private fun requireRoot(id: String) {
        if (id != owner(prefs())) throw FileNotFoundException("Folder unavailable")
    }
    private fun media(id: String, library: LocalLibrary): LibraryDatabase.Media {
        val prefix = owner(prefs()) + ":"
        if (!id.startsWith(prefix)) throw FileNotFoundException("File unavailable")
        return library.index.media(id.removePrefix(prefix))?.takeIf { File(it.path).isFile }
            ?: throw FileNotFoundException("File unavailable")
    }
    private fun MatrixCursor.addDocument(id: String, item: LibraryDatabase.Media? = null) {
        val values = mapOf(Document.COLUMN_DOCUMENT_ID to id,
            Document.COLUMN_DISPLAY_NAME to (item?.let { displayName(it) } ?: "GarageAid"),
            Document.COLUMN_MIME_TYPE to (item?.let { mime(it) } ?: Document.MIME_TYPE_DIR),
            Document.COLUMN_FLAGS to (if (item == null) 0 else Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME),
            Document.COLUMN_SIZE to item?.let { File(it.path).length() },
            Document.COLUMN_LAST_MODIFIED to item?.created)
        addRow(columnNames.map { values[it] }.toTypedArray())
    }
    private fun displayName(item: LibraryDatabase.Media): String {
        val extension = File(item.path).extension
        return if (extension.isEmpty() || item.label.endsWith(".$extension", true)) item.label else "${item.label}.$extension"
    }
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: rootColumns).apply {
        val id = owner(prefs())
        val values = mapOf(Root.COLUMN_ROOT_ID to id, Root.COLUMN_DOCUMENT_ID to id,
            Root.COLUMN_TITLE to "GarageAid", Root.COLUMN_FLAGS to Root.FLAG_LOCAL_ONLY,
            Root.COLUMN_ICON to R.drawable.ui_media, Root.COLUMN_MIME_TYPES to "*/*")
        addRow(columnNames.map { values[it] }.toTypedArray())
    }
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: documentColumns).apply {
            if (documentId == owner(prefs())) addDocument(documentId)
            else LocalLibrary(requireNotNull(context), prefs()).use { addDocument(documentId, media(documentId, it)) }
        }
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        requireRoot(parentDocumentId)
        return MatrixCursor(projection ?: documentColumns).apply {
            LocalLibrary(requireNotNull(context), prefs()).use { library ->
                library.index.media().filter { File(it.path).isFile }.forEach { addDocument("$parentDocumentId:${it.id}", it) }
            }
            setNotificationUri(requireNotNull(context).contentResolver,
                DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId))
        }
    }
    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        requireRoot(parentDocumentId)
        return LocalLibrary(requireNotNull(context), prefs()).use { runCatching { media(documentId, it) }.isSuccess }
    }
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Saved files are read-only; copy to edit")
        signal?.throwIfCanceled()
        return LocalLibrary(requireNotNull(context), prefs()).use {
            ParcelFileDescriptor.open(File(media(documentId, it).path), ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }
    override fun deleteDocument(documentId: String) {
        LocalLibrary(requireNotNull(context), prefs()).use { it.deleteMedia(media(documentId, it).id) }
        notify(requireNotNull(context))
    }
    override fun renameDocument(documentId: String, displayName: String): String {
        val name = displayName.trim()
        require(name.isNotEmpty() && name.length <= 160 && name.none { it.isISOControl() || it == '/' || it == '\\' })
        LocalLibrary(requireNotNull(context), prefs()).use { library ->
            val item = media(documentId, library)
            // The stable path and ID keep saved dialog references intact.
            library.index.renameMedia(item.id, name)
        }
        notify(requireNotNull(context))
        return documentId
    }
}
