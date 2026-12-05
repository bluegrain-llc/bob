package dev.bob.assistant

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.time.Instant

/** capture() snapshots the current frame at activation, before question recording finishes. */
data class VisualFrame(val jpeg: ByteArray, val capturedAt: String, val sourceId: String, val width: Int, val height: Int)
interface VisualSource : AutoCloseable {
    val id: String
    suspend fun capture(): VisualFrame
}
internal data class PreviewFrame(val bitmap: Bitmap, val instant: Instant = Instant.now(), val elapsed: Long = android.os.SystemClock.elapsedRealtime()) {
    fun jpeg(source: String, requireFresh: Boolean = true): VisualFrame {
        check(!requireFresh || android.os.SystemClock.elapsedRealtime() - elapsed < 1500) { "Изображение устарело. Проверьте источник" }
        val bytes = ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() }
        return VisualFrame(bytes, instant.toString(), source, bitmap.width, bitmap.height)
    }
}
internal fun Bitmap.fit(maxEdge: Int = 1280): Bitmap {
    val factor = minOf(1f, maxEdge.toFloat() / maxOf(width, height))
    return if (factor == 1f) this else Bitmap.createScaledBitmap(this, (width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1), true)
}

/** Image plane buffers may omit padding after the last row. Copy only visible pixels. */
internal fun rgbaBitmap(source: java.nio.ByteBuffer, rowStride: Int, pixelStride: Int, width: Int, height: Int): Bitmap {
    check(pixelStride == 4) { "Неподдерживаемый формат изображения" }
    val pixels = java.nio.ByteBuffer.allocate(width * height * 4)
    val row = ByteArray(width * 4)
    for (y in 0 until height) { source.position(y * rowStride); source.get(row); pixels.put(row) }
    pixels.rewind()
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
}
