package com.bluegrain.garageaid

import android.content.Context
import androidx.room.Room
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class LocalLibrary(private val context: Context, prefs: GarageAidPreferences, account: String = prefs.accountKey) : AutoCloseable {
    companion object { private val activeWrites = mutableSetOf<String>() }
    // Changing server credentials opens another private index; AI cannot select an owner.
    internal val accountKey = account
    internal val owner = accountKey.take(24)
    val root = File(context.filesDir, "library/$owner").apply { mkdirs() }
    private val db = Room.databaseBuilder(context, LibraryDatabase::class.java, "library-$owner.db").allowMainThreadQueries().build()
    val index = db.index()
    internal fun beginWrite(id: String): File = synchronized(activeWrites) {
        File(root, id).also { it.mkdirs(); activeWrites.add(it.absolutePath) }
    }
    internal fun endWrite(id: String) { synchronized(activeWrites) { activeWrites.remove(File(root, id).absolutePath) } }
    fun recover() = synchronized(activeWrites) {
        index.recoverMessages()
        index.unfinished().forEach { item ->
            if (File(root, item.id).absolutePath in activeWrites) return@forEach
            // Raw intermediates are never entries in media(), even after an unclean process exit.
            File(root, item.id).deleteRecursively(); item.status = "failed"; index.save(item)
        }
        index.media().filter { it.type == "video" }.forEach { item ->
            if (File(root, item.id).absolutePath !in activeWrites) {
                listOf("video.mp4", "microphone.pcm", "clean.m4a", "cleanup.json").forEach { name ->
                    val intermediate = File(root, "${item.id}/$name")
                    if (intermediate.canonicalPath != File(item.path).canonicalPath) intermediate.delete()
                }
            }
        }
    }
    fun newSession(title: String = "New dialog", configuration: Boolean = false): LibraryDatabase.Session =
        createSession(UUID.randomUUID().toString(), title, configuration)

    private fun createSession(id: String, title: String, configuration: Boolean): LibraryDatabase.Session =
        LibraryDatabase.Session().apply {
            this.id = id
            this.title = title.take(160)
            created = System.currentTimeMillis()
            this.configuration = configuration
            index.save(this)
        }

    internal fun stageChatCapture(mediaId: String, dialog: String, newChat: Boolean): Boolean {
        var created = false
        db.runInTransaction {
            val existing = index.session(dialog)
            check((existing == null && newChat) || (existing != null && !existing.closed && !existing.configuration)) {
                "Saved in Library. Choose an open chat to attach this file."
            }
            if (existing == null) {
                createSession(dialog, "New dialog", false)
                created = true
            }
            stage(listOf(mediaId), dialog, true)
        }
        return created
    }
    fun savePhoto(frame: VisualFrame, session: String?): LibraryDatabase.Media = savePhoto(frame, session) { file, bytes ->
        file.outputStream().use { it.write(bytes); it.fd.sync() }
    }
    internal fun savePhoto(frame: VisualFrame, session: String?, write: (File, ByteArray) -> Unit): LibraryDatabase.Media {
        val item = LibraryDatabase.Media().apply {
            id = UUID.randomUUID().toString(); type = "photo"; label = "Photo"; created = System.currentTimeMillis()
            source = frame.sourceId; this.session = session; width = frame.width; height = frame.height
        }
        val dir = beginWrite(item.id)
        try {
            val target = File(dir, "photo.jpg")
            item.path = target.absolutePath; index.save(item)
            try { write(target, frame.jpeg); item.status = "ready"; index.save(item) }
            catch (e: Exception) { item.status = "failed"; index.save(item); throw e }
            LibraryDocumentsProvider.notify(context)
            return item
        } finally { endWrite(item.id) }
    }
    fun staged() = index.media().filter { it.staged }
    fun stage(ids: List<String>, session: String, value: Boolean) = db.runInTransaction {
        val exact = ids.map { checkNotNull(index.media(it)) { "File unavailable" } }
        val combined = (index.media().filter { it.staged && it.stagedSession == session }.map { it.id } + ids).toSet()
        if (value) check(combined.size <= 4) { "You can attach up to four files per message" }
        exact.forEach { it.staged = value; it.stagedSession = if (value) session else null; index.save(it) }
    }
    fun mergeMessage(session: String, row: JSONObject) {
        index.save((index.message(row.getString("id")) ?: LibraryDatabase.Message()).apply {
            id = row.getString("id"); this.session = session; role = row.getString("role"); text = row.getString("text")
            created = row.getLong("created") * 1000; status = "sent"
        })
    }
    fun deleteMedia(id: String) { val item = index.media(id) ?: return; item.status = "deleting"; index.save(item); check(!File(root, id).exists() || File(root, id).deleteRecursively()) { "Could not delete file" }; index.deleteMedia(id); LibraryDocumentsProvider.notify(context) }
    fun deleteSession(id: String) { index.messages(id).forEach { File(root, "drafts/${it.id}.json").delete() }; db.runInTransaction { index.deleteMessages(id); index.deleteSession(id) } }
    fun context(): JSONObject = JSONObject().put("sessions", JSONArray(index.sessions().take(100).map { sessionJson(it) })).put("media", JSONArray(index.media().take(100).map { mediaJson(it) }))
    fun sessionJson(item: LibraryDatabase.Session) = JSONObject().put("id", item.id).put("title", item.title).put("created", item.created).put("closed", item.closed).put("configuration", item.configuration)
    fun mediaJson(item: LibraryDatabase.Media) = JSONObject().put("id", item.id).put("kind", item.type).put("label", item.label).put("created", item.created).put("source", item.source).put("duration_ms", item.durationMs).put("staged", item.staged)
    /** Only this dialog's photos, explicitly attached photos, and its staged photos are eligible. */
    fun questionPhotos(session: String?): List<LibraryDatabase.Media> {
        if (session == null) return emptyList()
        val attached = index.messages(session).takeLast(100).flatMap { message ->
            val ids = org.json.JSONArray(message.attachments)
            (0 until ids.length()).map { ids.getString(it) }
        }.toSet()
        return index.media().filter { it.type == "photo" &&
            (it.session == session || it.id in attached || it.staged && it.stagedSession == session) }
    }
    override fun close() = db.close()
}
