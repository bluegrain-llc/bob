package com.bluegrain.garageaid

import android.content.Context
import androidx.room.Room
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class LocalLibrary(context: Context, prefs: GarageAidPreferences) : AutoCloseable {
    // Changing server credentials opens another private index; AI cannot select an owner.
    private val owner = prefs.accountKey.take(24)
    val root = File(context.filesDir, "library/$owner").apply { mkdirs() }
    private val db = Room.databaseBuilder(context, LibraryDatabase::class.java, "library-$owner.db").allowMainThreadQueries().build()
    val index = db.index()
    fun recover() {
        index.recoverMessages()
        index.unfinished().forEach { item ->
            // Raw intermediates are never entries in media(), even after an unclean process exit.
            File(root, item.id).deleteRecursively(); item.status = "failed"; index.save(item)
        }
    }
    fun newSession(title: String = "New dialog", configuration: Boolean = false): LibraryDatabase.Session = LibraryDatabase.Session().apply {
        id = UUID.randomUUID().toString(); this.title = title.take(160); created = System.currentTimeMillis(); this.configuration = configuration; index.save(this)
    }
    fun savePhoto(frame: VisualFrame, session: String?): LibraryDatabase.Media {
        val item = LibraryDatabase.Media().apply {
            id = UUID.randomUUID().toString(); type = "photo"; label = "Photo"; created = System.currentTimeMillis()
            source = frame.sourceId; this.session = session; width = frame.width; height = frame.height
        }
        val dir = File(root, item.id).apply { mkdirs() }; val target = File(dir, "photo.jpg")
        item.path = target.absolutePath; index.save(item)
        try { target.outputStream().use { it.write(frame.jpeg); it.fd.sync() }; item.status = "ready"; index.save(item) }
        catch (e: Exception) { item.status = "failed"; index.save(item); throw e }
        return item
    }
    fun staged() = index.media().filter { it.staged }
    fun deleteMedia(id: String) { val item = index.media(id) ?: return; item.status = "deleting"; index.save(item); File(root, id).deleteRecursively(); index.deleteMedia(id) }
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
