package com.bluegrain.garageaid

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.view.Surface
import com.herohan.uvcapp.CameraException
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.herohan.uvcapp.LeasedUsbCameraHelper
import com.serenegiant.usb.UVCCamera
import com.serenegiant.utils.UVCUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicReference

/** Direct UVC capture for phones that do not expose USB cameras through Camera2. */
class UsbCameraSource private constructor(override val id: String, private val helper: CameraHelper,
    private val onLost: () -> Unit) : VisualSource {
    private val ready = CompletableDeferred<Unit>()
    private val pending = AtomicReference<CompletableDeferred<VisualFrame>?>(null)
    @Volatile private var closed = false
    @Volatile private var failure: Throwable? = null
    var width: Int = 0; private set
    var height: Int = 0; private set

    private fun lost(message: String) {
        if (closed) return
        val error = IllegalStateException(message)
        failure = error
        ready.completeExceptionally(error)
        pending.getAndSet(null)?.completeExceptionally(error)
        onLost()
    }

    override suspend fun capture(): VisualFrame = withContext(Dispatchers.Default) {
        check(!closed) { "The USB camera is closed" }
        failure?.let { throw it }
        // Let the camera's automatic exposure settle after opening the USB stream.
        delay(500)
        val request = CompletableDeferred<VisualFrame>()
        check(pending.compareAndSet(null, request)) { "Capture already in progress" }
        try {
            failure?.let { throw it }
            check(!closed) { "The USB camera is closed" }
            withTimeout(8000) { request.await() }
        } finally { pending.compareAndSet(request, null) }
    }

    fun addSurface(surface: Surface) {
        check(!closed) { "The USB camera is closed" }
        failure?.let { throw it }
        helper.addSurface(surface, true)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        pending.getAndSet(null)?.cancel()
        ready.cancel()
        // Completion of the helper's queued release ends its camera lease.
        helper.release()
    }

    companion object {
        private fun devices(context: Context) = context.getSystemService(UsbManager::class.java).deviceList.values
            .filter { device -> (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO } }

        // Exclude the volatile bus address so the selection survives reconnects.
        private fun sourceId(device: UsbDevice): String = "usb:${device.vendorId}:${device.productId}"
        fun validId(id: String) = Regex("usb:[0-9]{1,5}:[0-9]{1,5}").matches(id) &&
            id.removePrefix("usb:").split(':').all { it.toInt() in 0..65535 }
        fun cameras(context: Context): List<Pair<String, String>> = devices(context).map {
            sourceId(it) to "USB: ${it.productName?.trim().orEmpty().ifBlank { "Camera" }} (${it.vendorId}:${it.productId})"
        }.distinctBy { it.first }
        private fun device(context: Context, id: String): UsbDevice {
            val matching = devices(context).filter { sourceId(it) == id }
            check(matching.size <= 1) { "Multiple identical USB cameras are connected. Keep only one connected" }
            return matching.singleOrNull() ?: error("The USB camera disconnected. Connect it and repeat the command")
        }
        fun accessAllowed(context: Context, id: String): Boolean? = runCatching {
            context.getSystemService(UsbManager::class.java).hasPermission(device(context, id))
        }.getOrNull()

        fun requestPermission(context: Context, id: String) {
            val manager = context.getSystemService(UsbManager::class.java)
            val device = device(context, id)
            if (!manager.hasPermission(device)) manager.requestPermission(device, PendingIntent.getBroadcast(context, 0,
                Intent("com.bluegrain.garageaid.USB_PERMISSION").setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }

        suspend fun open(context: Context, id: String, onFrame: ((Bitmap) -> Unit)? = null, onLost: () -> Unit): UsbCameraSource = withContext(Dispatchers.Main) {
            val release = CameraAccess.acquireWhenReady()
            var ownedHelper: LeasedUsbCameraHelper? = null
            try {
                val device = device(context, id)
                UVCUtils.init(context.applicationContext)
                val helper = LeasedUsbCameraHelper(release::beginClosing, release)
                ownedHelper = helper
                helper.videoCaptureConfig = helper.videoCaptureConfig.setAudioCaptureEnable(false)
                val source = UsbCameraSource(id, helper, onLost)
                helper.setStateCallback(object : ICameraHelper.StateCallback {
                    override fun onAttach(device: UsbDevice) = Unit
                    override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
                        if (!source.closed) helper.openCamera()
                    }
                    override fun onCameraOpen(device: UsbDevice) {
                        if (source.closed) return
                        try {
                            val size = helper.supportedSizeList.orEmpty()
                                .filter { it.width > 0 && it.height > 0 && it.width <= 1280 && it.height <= 720 }
                                .sortedWith(compareByDescending<com.serenegiant.usb.Size> { it.width * it.height }.thenByDescending { it.type == UVCCamera.UVC_VS_FRAME_MJPEG })
                                .firstOrNull() ?: error("The USB camera does not support resolutions up to 1280×720")
                            source.width = size.width; source.height = size.height
                            helper.setPreviewSize(size)
                            helper.setFrameCallback({ buffer ->
                                if (!source.closed) {
                                    source.ready.complete(Unit)
                                    if (onFrame != null) {
                                        val frame = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                                        try { frame.copyPixelsFromBuffer(buffer.duplicate().apply { rewind() }); onFrame(frame) }
                                        finally { frame.recycle() }
                                    }
                                    source.pending.getAndSet(null)?.let { request ->
                                        var bitmap: Bitmap? = null
                                        try {
                                            bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                                            bitmap.copyPixelsFromBuffer(buffer.duplicate().apply { rewind() })
                                            request.complete(PreviewFrame(bitmap).jpeg(id))
                                        } catch (e: Exception) { request.completeExceptionally(e) }
                                        finally { bitmap?.recycle() }
                                    }
                                }
                            }, UVCCamera.PIXEL_FORMAT_RGBX)
                            helper.startPreview()
                        } catch (e: Exception) { source.lost(e.message ?: "Could not open the USB camera") }
                    }
                    override fun onCameraClose(device: UsbDevice) { source.lost("The USB camera is closed. Repeat the command") }
                    override fun onDeviceClose(device: UsbDevice) { source.lost("The USB camera disconnected. Connect it and repeat the command") }
                    override fun onDetach(device: UsbDevice) { if (sourceId(device) == id) source.lost("The USB camera disconnected. Connect it and repeat the command") }
                    override fun onCancel(device: UsbDevice) { source.lost("Allow USB camera access in settings, then repeat the command") }
                    override fun onError(device: UsbDevice, e: CameraException) { source.lost("Could not open the USB camera. Reconnect it and repeat the command") }
                })
                try {
                    helper.selectDevice(device)
                    withTimeout(30_000) { source.ready.await() }
                    source
                } catch (e: Exception) { source.close(); throw e }
            } catch (e: Throwable) { if (ownedHelper == null) release() else ownedHelper.release(); throw e }
        }
    }
}

internal fun supportsVideo(source: String) = source.startsWith("camera:") && source.removePrefix("camera:").isNotBlank() || UsbCameraSource.validId(source)
