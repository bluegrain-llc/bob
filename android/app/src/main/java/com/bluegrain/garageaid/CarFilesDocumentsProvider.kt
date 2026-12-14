package com.bluegrain.garageaid

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.FileNotFoundException

/** Each saved car exposes a writable local folder in the ordinary Android file browser. */
class CarFilesDocumentsProvider : DocumentsProvider() {
    companion object {
        const val AUTHORITY = BuildConfig.APPLICATION_ID + ".carfiles"
        private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SUMMARY)
        fun folder(prefs: GarageAidPreferences, car: String) = "${prefs.accountKey.take(24)}:$car"
        fun document(prefs: GarageAidPreferences, car: String, file: String) = DocumentsContract.buildDocumentUri(AUTHORITY, "${folder(prefs, car)}:$file")
        fun notify(context: Context, prefs: GarageAidPreferences, car: String) {
            context.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(AUTHORITY, folder(prefs, car)), null)
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(AUTHORITY), null)
        }
    }
    private data class Entry(val car: ObdVehicle, val store: CarFileStore, val item: CarFile?)
    override fun onCreate() = true
    private fun prefs() = GarageAidPreferences(requireNotNull(context))
    private fun entry(id: String): Entry {
        val prefs = prefs()
        val parts = id.split(':')
        if (parts.size !in 2..3 || parts[0] != prefs.accountKey.take(24)) throw FileNotFoundException("Folder unavailable")
        val car = VehicleStore(requireNotNull(context), prefs.accountKey).vehicles().firstOrNull { it.id == parts[1] }
            ?: throw FileNotFoundException("Car unavailable")
        val store = CarFileStore(requireNotNull(context), prefs.accountKey, car.id)
        return Entry(car, store, if (parts.size == 3) store.get(parts[2]) else null)
    }
    private fun MatrixCursor.row(id: String, entry: Entry, item: CarFile? = entry.item) {
        val directory = item == null || item.isDirectory
        val file = if (directory) null else entry.store.file(requireNotNull(item).id)
        val flags = if (directory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        val values = mapOf(Document.COLUMN_DOCUMENT_ID to id,
            Document.COLUMN_DISPLAY_NAME to (item?.name ?: "${entry.car.name} (${entry.car.year})"),
            Document.COLUMN_MIME_TYPE to (item?.mime ?: Document.MIME_TYPE_DIR),
            Document.COLUMN_FLAGS to (flags or if (item == null) 0 else Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME),
            Document.COLUMN_SIZE to file?.length(), Document.COLUMN_LAST_MODIFIED to file?.lastModified(),
            Document.COLUMN_SUMMARY to item?.note)
        addRow(columnNames.map { values[it] }.toTypedArray())
    }
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: arrayOf(
        Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
        Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES)).apply {
        val prefs = prefs()
        VehicleStore(requireNotNull(context), prefs.accountKey).vehicles().forEach { car ->
            val id = folder(prefs, car.id)
            val values = mapOf(Root.COLUMN_ROOT_ID to id, Root.COLUMN_DOCUMENT_ID to id,
                Root.COLUMN_TITLE to "${car.name} (${car.year})", Root.COLUMN_SUMMARY to "GarageAid car files",
                Root.COLUMN_FLAGS to (Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD),
                Root.COLUMN_ICON to R.drawable.ui_attach, Root.COLUMN_MIME_TYPES to "*/*")
            addRow(columnNames.map { values[it] }.toTypedArray())
        }
    }
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: columns).apply { row(documentId, entry(documentId)) }
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val entry = entry(parentDocumentId)
        if (entry.item != null && !entry.item.isDirectory) throw FileNotFoundException("Not a folder")
        return MatrixCursor(projection ?: columns).apply {
            val prefix = folder(prefs(), entry.car.id)
            entry.store.children(entry.item?.id).forEach { row("$prefix:${it.id}", entry, it) }
            setNotificationUri(requireNotNull(context).contentResolver, DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId))
        }
    }
    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = entry(parentDocumentId)
        val child = entry(documentId)
        if (parent.car.id != child.car.id || child.item == null || parentDocumentId == documentId) return false
        if (parent.item == null) return true
        if (!parent.item.isDirectory) return false
        var ancestor = child.item.parent
        while (ancestor != null) {
            if (ancestor == parent.item.id) return true
            ancestor = child.store.get(ancestor).parent
        }
        return false
    }
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        val entry = entry(documentId)
        val file = entry.store.file(entry.item?.id ?: throw FileNotFoundException("Not a file"))
        val access = ParcelFileDescriptor.parseMode(mode)
        return if (mode == "r") ParcelFileDescriptor.open(file, access) else
            ParcelFileDescriptor.open(file, access, Handler(Looper.getMainLooper())) { changed(entry.car.id, parentId(entry)) }
    }
    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val entry = entry(parentDocumentId)
        if (entry.item != null && !entry.item.isDirectory) throw FileNotFoundException("Not a folder")
        val item = entry.store.create(displayName, mimeType, entry.item?.id)
        changed(entry.car.id, parentDocumentId)
        return "${folder(prefs(), entry.car.id)}:${item.id}"
    }
    override fun renameDocument(documentId: String, displayName: String): String {
        val entry = entry(documentId)
        entry.store.rename(entry.item?.id ?: throw FileNotFoundException("Car folders cannot be renamed here"), displayName)
        changed(entry.car.id, parentId(entry))
        return documentId
    }
    override fun deleteDocument(documentId: String) {
        val entry = entry(documentId)
        entry.store.delete(entry.item?.id ?: throw FileNotFoundException("Car folders cannot be deleted here"))
        changed(entry.car.id, parentId(entry))
    }
    private fun parentId(entry: Entry) = folder(prefs(), entry.car.id) + entry.item?.parent?.let { ":$it" }.orEmpty()
    private fun changed(car: String, parent: String = folder(prefs(), car)) {
        notify(requireNotNull(context), prefs(), car)
        requireNotNull(context).contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(AUTHORITY, parent), null)
    }
}
