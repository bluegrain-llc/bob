package dev.bob.assistant

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.*
import java.io.File
import java.time.Instant

/** Optional native-photo import, also used by the explicit hardware diagnostic. */
internal class HeadsetCamera(private val context: Context, source: String) : AutoCloseable {
    val connection = HeadsetConnection(context, source.removePrefix("headset:"))
    suspend fun inventory(): Set<String> {
        BobRuntime.status("Подключаю Wi-Fi гарнитуры. Подтвердите подключение в Android…")
        return transfer { it.list().map { media -> media.path }.toSet() }
    }
    suspend fun fetchNew(before: Set<String>, video: Boolean, target: File, maxBytes: Long) {
        BobRuntime.status("Копирую ${if (video) "видео" else "фото"} с гарнитуры. Оригинал сохраняется…")
        transfer { wifi ->
            val media = withTimeout(12_000) {
                while (true) {
                    val candidates = wifi.list().filter { it.path !in before && it.video == video }
                    check(candidates.size <= 1) { "Гарнитура создала несколько файлов. Импорт остановлен, оригиналы сохранены" }
                    if (candidates.size == 1) return@withTimeout candidates.single()
                    delay(500)
                }
                @Suppress("UNREACHABLE_CODE") error("Нет нового файла гарнитуры")
            }
            wifi.download(media, target, maxBytes)
        }
    }
    private suspend fun <T> transfer(block: suspend (HeadsetTransfer) -> T): T {
        val wifi = HeadsetTransfer.open(context, connection)
        try { return block(wifi) }
        finally { HeadsetTransfer.finish(connection); wifi.closeAndWait() }
    }
    override fun close() = connection.close()
}

internal class HeadsetSource(private val context: Context, override val id: String, private val nativePhoto: Boolean = false) : VisualSource {
    private val camera = HeadsetCamera(context, id)
    override suspend fun capture(): VisualFrame {
        check(BuildConfig.HEADSET_ENABLED) { "Поддержка гарнитуры отключена" }
        if (!nativePhoto) {
            camera.connection.connect(); camera.connection.discardNotifications()
            camera.connection.send(0x22, 0x31)
            val bytes = camera.connection.photoBytes()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 6_000_000) { "Гарнитура передала неверное фото" }
            return VisualFrame(bytes, Instant.now().toString(), id, bounds.outWidth, bounds.outHeight)
        }
        val temp = File.createTempFile("headset-photo-", ".jpg", context.cacheDir)
        try {
            camera.connection.connect()
            val before = camera.inventory()
            camera.connection.discardNotifications()
            camera.connection.send(0x22, 0x30)
            camera.connection.state(0, true); camera.connection.state(0, false)
            val instant = Instant.now().toString()
            camera.fetchNew(before, false, temp, 25L * 1024 * 1024)
            val bytes = withContext(Dispatchers.IO) { temp.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 64_000_000) { "Гарнитура передала неверное фото" }
            return VisualFrame(bytes, instant, id, bounds.outWidth, bounds.outHeight)
        } finally { temp.delete() }
    }
    override fun close() = camera.close()
}
