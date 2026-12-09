package com.herohan.uvcapp

/**
 * UVCAndroid 1.0.13 queues native camera destruction before connection release.
 * This bridge shares its package to access the package-private connection API.
 */
internal class LeasedUsbCameraHelper(private val closing: () -> Unit, released: () -> Unit) : CameraHelper() {
    private val releasing = java.util.concurrent.atomic.AtomicBoolean(false)
    init {
        val connection = mService
        mService = object : ICameraConnection by connection {
            override fun release() { connection.release(); released() }
        }
    }
    override fun release() { if (releasing.compareAndSet(false, true)) { closing(); super.release() } }
}
