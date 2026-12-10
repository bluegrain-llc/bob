package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal data class CarFile(val id: String, val name: String, val mime: String, val note: String, val parent: String?) {
    val isDirectory get() = mime == "vnd.android.document/directory"
    fun json() = JSONObject().put("id", id).put("name", name).put("mime", mime).put("note", note).put("parent", parent ?: JSONObject.NULL)
}

/** Stable file IDs keep notes attached when Android Files renames or moves a document. */
internal class CarFileStore(private val directory: File) {
    constructor(context: Context, account: String, car: String) : this(File(context.filesDir,
        "car-files/${accountDirectory(account)}/${validId(car)}"))
    companion object {
        private val lock = Any()
        private fun validId(id: String): String { require(UUID.fromString(id).toString() == id); return id }
        private fun accountDirectory(account: String) = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private val metadata get() = File(directory, "metadata")
    private val content get() = File(directory, "content")
    private fun record(id: String) = File(metadata, "${validId(id)}.json")
    fun all(): List<CarFile> = synchronized(lock) {
        metadata.listFiles().orEmpty().filter { it.extension == "json" }.map { file ->
            val row = JSONObject(file.readText())
            CarFile(row.getString("id"), row.getString("name"), row.getString("mime"), row.optString("note"),
                if (row.isNull("parent")) null else row.getString("parent"))
        }.sortedBy { it.name.lowercase() }
    }
    fun children(parent: String?) = all().filter { it.parent == parent }
    fun get(id: String): CarFile = synchronized(lock) {
        validId(id)
        all().firstOrNull { it.id == id } ?: throw java.io.FileNotFoundException("File unavailable")
    }
    fun file(id: String): File = synchronized(lock) {
        check(!get(id).isDirectory)
        File(content, validId(id))
    }
    private fun save(item: CarFile) {
        check(metadata.mkdirs() || metadata.isDirectory)
        val target = record(item.id)
        val temporary = File(metadata, "${item.id}.tmp")
        try {
            temporary.outputStream().use { it.write(item.json().toString().toByteArray()); it.fd.sync() }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }
    private fun name(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 240 && it.none { char -> char.isISOControl() || char == '/' || char == '\\' })
        require(it != "." && it != "..")
    }
    private fun uniqueName(requested: String, parent: String?, except: String? = null): String {
        val clean = name(requested)
        val names = children(parent).filter { it.id != except }.map { it.name }.toSet()
        if (clean !in names) return clean
        val extension = clean.substringAfterLast('.', "").takeIf { '.' in clean && it.isNotEmpty() }
        val base = if (extension == null) clean else clean.dropLast(extension.length + 1)
        var number = 2
        while (true) {
            val candidate = "${base.take(200)} ($number)${extension?.let { ".$it" }.orEmpty()}"
            if (candidate !in names) return name(candidate)
            number++
        }
    }
    fun create(displayName: String, mime: String, parent: String? = null): CarFile = synchronized(lock) {
        if (parent != null) check(get(parent).isDirectory)
        val item = CarFile(UUID.randomUUID().toString(), uniqueName(displayName, parent), mime, "", parent)
        if (!item.isDirectory) {
            check(content.mkdirs() || content.isDirectory)
            check(File(content, item.id).createNewFile())
        }
        try { save(item); item } catch (error: Throwable) { File(content, item.id).delete(); throw error }
    }
    fun import(displayName: String, mime: String, input: InputStream, cancelled: () -> Unit = {}): CarFile {
        val id = UUID.randomUUID().toString()
        check(content.mkdirs() || content.isDirectory)
        val temporary = File(content, "$id.tmp")
        val target = File(content, id)
        try {
            temporary.outputStream().use { output ->
                val bytes = ByteArray(64 * 1024)
                while (true) {
                    cancelled()
                    val length = input.read(bytes)
                    if (length < 0) break
                    output.write(bytes, 0, length)
                }
                output.fd.sync()
            }
            return synchronized(lock) {
                val item = CarFile(id, uniqueName(displayName, null), mime, "", null)
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                try { save(item); item } catch (error: Throwable) { target.delete(); throw error }
            }
        } finally { temporary.delete() }
    }
    fun note(id: String, note: String) = synchronized(lock) {
        require(note.toByteArray().size <= 4000)
        save(get(id).copy(note = note))
    }
    fun rename(id: String, displayName: String) = synchronized(lock) {
        val item = get(id)
        save(item.copy(name = uniqueName(displayName, item.parent, id)))
    }
    fun delete(id: String): Unit = synchronized(lock) {
        val item = get(id)
        if (item.isDirectory) children(id).forEach { delete(it.id) }
        val path = File(content, id)
        check(!path.exists() || path.delete()) { "Could not delete file" }
        check(record(id).delete()) { "Could not delete file note" }
    }
}
