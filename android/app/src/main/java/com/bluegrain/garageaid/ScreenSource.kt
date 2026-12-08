package com.bluegrain.garageaid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

class ScreenSource(private val context: Context, private val projection: MediaProjection, private val onEnded: () -> Unit) : VisualSource {
    override val id = "screen"
    private val thread = HandlerThread("garageaid-screen").apply { start() }
    private val handler = Handler(thread.looper)
    private val latest = AtomicReference<PreviewFrame?>(null)
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    @Volatile private var closed = false
    private val dpi = context.resources.displayMetrics.densityDpi
    private var size = initialSize()
    private fun initialSize(): Pair<Int, Int> {
        val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        return bounds.width() to bounds.height()
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!closed) onEnded() }
        override fun onCapturedContentResize(width: Int, height: Int) { resize(width, height) }
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (Build.VERSION.SDK_INT < 34) { val (w, h) = initialSize(); resize(w, h) }
        }
    }
    init {
        synchronized(this) {
            try {
                projection.registerCallback(callback, handler)
                context.getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
                val (w, h) = scaled(size.first, size.second)
                reader = makeReader(w, h)
                // One virtual display for the lifetime of this consent token. Resize, never recreate.
                display = projection.createVirtualDisplay("GarageAid", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler)
            } catch (e: Exception) { close(); throw e }
        }
    }
    private fun scaled(w: Int, h: Int): Pair<Int, Int> {
        val scale = minOf(1f, 1280f / maxOf(w, h))
        return (w * scale).toInt().coerceAtLeast(1) to (h * scale).toInt().coerceAtLeast(1)
    }
    private fun makeReader(w: Int, h: Int): ImageReader {
        var last = 0L
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ source ->
                synchronized(this@ScreenSource) {
                    if (closed || source !== reader) return@synchronized
                    val image = try { source.acquireLatestImage() } catch (_: Exception) { null }
                    image?.use {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (!closed && now - last >= 150) {
                            last = now
                            val plane = it.planes[0]
                            val bitmap = rgbaBitmap(plane.buffer, plane.rowStride, plane.pixelStride, it.width, it.height)
                            latest.set(PreviewFrame(bitmap))
                        }
                    }
                }
            }, handler)
        }
    }
    @Synchronized private fun resize(width: Int, height: Int) {
        if (closed || width <= 0 || height <= 0 || size == (width to height)) return
        size = width to height
        val (w, h) = scaled(width, height)
        val old = reader
        val next = makeReader(w, h)
        display?.resize(w, h, dpi)
        display?.surface = next.surface
        reader = next
        latest.set(null)
        old?.close()
    }
    override suspend fun capture(): VisualFrame {
        check(!closed) { "Screen sharing ended. Tap Continue" }
        val frame = latest.get() ?: error("No screen image has arrived yet. Check screen sharing")
        return withContext(Dispatchers.Default) { frame.jpeg(id, requireFresh = false) }
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        projection.unregisterCallback(callback)
        display?.release(); display = null
        reader?.close(); reader = null
        projection.stop()
        latest.set(null)
        thread.quitSafely()
    }
}
