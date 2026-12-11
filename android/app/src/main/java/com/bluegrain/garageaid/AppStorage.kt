package com.bluegrain.garageaid

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Locale

internal data class AppStorageUsage(val total: Long?, val media: Long?, val downloads: Long?, val cache: Long?) {
    val other: Long?
        get() {
            val categorized = (media ?: return null) + (downloads ?: return null) + (cache ?: return null)
            return total?.minus(categorized)?.takeIf { it >= 0 }
        }
}

internal fun appStorageUsage(context: Context, prefs: GarageAidPreferences, account: String): AppStorageUsage {
    val total = runCatching {
        val volume = context.getSystemService(StorageManager::class.java).getUuidForPath(context.filesDir)
        val stats = context.getSystemService(StorageStatsManager::class.java)
            .queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
        stats.appBytes + stats.dataBytes // Android includes cache in dataBytes.
    }.getOrNull()
    val media = runCatching {
        LocalLibrary(context, prefs, account).use { library ->
            library.index.media().sumOf { File(it.path).length() }
        }
    }.getOrNull()
    val downloads = runCatching { CarKnowledgeStore(context, account).downloadBytes() }.getOrNull()
    return AppStorageUsage(total, media, downloads, runCatching { AppCache.bytes(context.cacheDir) }.getOrNull())
}

internal fun storageSize(bytes: Long): String = when {
    bytes >= 1024 * RecordingSpace.MIB -> String.format(Locale.getDefault(), "%.2f GiB", bytes / (1024.0 * RecordingSpace.MIB))
    bytes >= RecordingSpace.MIB -> String.format(Locale.getDefault(), "%.1f MiB", bytes.toDouble() / RecordingSpace.MIB)
    bytes >= 1024 -> String.format(Locale.getDefault(), "%,d KiB", bytes / 1024)
    else -> "$bytes B"
}

internal fun recordingHeadroom(bytes: Long): String =
    "${(bytes + RecordingSpace.MIB - 1) / RecordingSpace.MIB} MiB"

internal fun RecordingSpace.storageProblem(): String? = when {
    available == null -> "Can’t verify free space for recording. Check phone storage in Android."
    !ready -> "Free at least ${recordingHeadroom(required - available)} more to record at current limits, or lower the limits."
    else -> null
}

/** Cache cleanup and temporary file registration share a lock. Never follow cache symlinks. */
internal object AppCache {
    private val active = mutableSetOf<Path>()

    fun createTemporaryFile(directory: File, prefix: String, suffix: String): File = synchronized(active) {
        File.createTempFile(prefix, suffix, directory).also { active.add(it.toPath()) }
    }

    fun release(file: File) = synchronized(active) {
        file.delete()
        active.remove(file.toPath())
    }

    fun bytes(directory: File): Long = Files.walk(directory.toPath()).use { paths ->
        paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.mapToLong { it.toFile().length() }.sum()
    }

    /** Returns false when some cache files are still in use or could not be removed. */
    fun clear(directory: File): Boolean = synchronized(active) {
        val root = directory.toPath()
        var complete = true
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).filter { it != root }.forEach { entry ->
                if (entry in active) {
                    complete = false
                } else if (active.none { it.startsWith(entry) }) {
                    if (runCatching { Files.deleteIfExists(entry) }.isFailure) complete = false
                }
            }
        }
        complete
    }
}
