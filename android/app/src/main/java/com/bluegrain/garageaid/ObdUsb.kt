package com.bluegrain.garageaid

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.*
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal object ObdUsb {
    private fun manager(context: Context) = context.getSystemService(UsbManager::class.java)
        ?: throw ObdTransportException("USB host access is unavailable on this phone")
    fun identity(device: UsbDevice) = ObdUsbIdentity(device.deviceName, device.deviceId, device.vendorId, device.productId)
    private fun profile(device: UsbDevice) = ObdUsbProfiles.find(device.vendorId, device.productId,
        (0 until device.interfaceCount).map { device.getInterface(it).interfaceClass })
    fun inventory(context: Context): List<ObdUsbRow> {
        val manager = manager(context)
        return manager.deviceList.values.sortedBy { it.deviceName }.take(64).map { device ->
            val profile = profile(device)
            ObdUsbRow(identity(device), "${profile?.label ?: "Unsupported USB device"} · %04X:%04X · ${device.deviceName}".format(device.vendorId, device.productId), profile, manager.hasPermission(device))
        }
    }
    internal fun device(context: Context, selected: ObdUsbIdentity): UsbDevice = manager(context).deviceList[selected.name]
        ?.takeIf { identity(it) == selected } ?: throw ObdTransportException("The selected USB adapter disconnected. Reconnect and select it again")
    fun watch(context: Context, changed: (ObdUsbIdentity?) -> Unit): Closeable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action in listOf(UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED)) {
                    @Suppress("DEPRECATION") val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    changed(if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) device?.let(::identity) else null)
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        return Closeable { context.unregisterReceiver(receiver) }
    }
    suspend fun grant(context: Context, selected: ObdUsbIdentity) {
        val device = device(context, selected)
        if (profile(device) == null) throw ObdTransportException("Unsupported USB serial profile. Cameras and composite devices are excluded")
        val manager = manager(context)
        val action = "${context.packageName}.OBD_USB_PERMISSION.${UUID.randomUUID()}"
        val pending = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)
        grantObdUsb(object : ObdUsbPermissionHost {
            override val identity = selected
            override fun attached() = runCatching { ObdUsb.device(context, selected) }.isSuccess
            override fun granted() = attached() && manager.hasPermission(device)
            override fun listen(receive: (ObdUsbPermissionEvent) -> Unit): Closeable {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        @Suppress("DEPRECATION") val returned = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                        if (intent.action == action || intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED)
                            receive(ObdUsbPermissionEvent(ObdUsb.identity(returned), intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false), intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED))
                    }
                }
                ContextCompat.registerReceiver(context, receiver, IntentFilter(action).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }, ContextCompat.RECEIVER_NOT_EXPORTED)
                return Closeable { context.unregisterReceiver(receiver) }
            }
            override fun request() = manager.requestPermission(device, pending)
            override fun cancel() = pending.cancel()
        })
    }
    fun connector(context: Context, selected: ObdUsbIdentity, baud: Int): ObdConnector = object : ObdConnector {
        override val description = "User-selected FTDI USB %04X:%04X UART $baud 8N1, ELM/protocol support unverified".format(selected.vendor, selected.product)
        override suspend fun open(): ObdLink = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val device = device(context, selected)
            if (profile(device) == null) throw ObdTransportException("Unsupported USB serial profile. Cameras and composite devices are excluded")
            val manager = manager(context)
            if (!manager.hasPermission(device)) throw ObdTransportException("Grant access to the selected USB adapter first")
            val driver = AndroidObdUsbDriver(context, device, manager)
            try {
                driver.configure(baud)
                currentCoroutineContext().ensureActive()
                ObdUsbSerialLink(driver)
            } catch (error: Throwable) { driver.close(); throw error }
        }
    }
}

/** Full-speed, single-channel FTDI profiles only; never force a kernel/interface claim. */
private class AndroidObdUsbDriver(context: Context, private val device: UsbDevice, private val manager: UsbManager) : ObdUsbSerialDriver {
    private val selected = ObdUsb.identity(device)
    private val usbInterface = device.getInterface(0)
    private val endpoints = (0 until usbInterface.endpointCount).map { usbInterface.getEndpoint(it) }
    private val input = endpoints.singleOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN && it.maxPacketSize == 64 }
        ?: throw ObdTransportException("Unsupported USB bulk input geometry")
    private val output = endpoints.singleOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT && it.maxPacketSize == 64 }
        ?: throw ObdTransportException("Unsupported USB bulk output geometry")
    private val closed = AtomicBoolean(false)
    private val connection = manager.openDevice(device) ?: throw ObdTransportException("Could not open the selected USB adapter. Grant access and retry")
    private var claimed = false
    private var watcher: Closeable? = null
    init {
        try {
            watcher = ObdUsb.watch(context) { detached -> if (detached == selected) close() }
            checkAttached()
            claimed = connection.claimInterface(usbInterface, false)
            if (!claimed) throw ObdTransportException("USB serial interface is busy. Close its other app and retry")
        } catch (error: Throwable) { close(); throw error }
    }
    private fun checkAttached() {
        if (closed.get() || manager.deviceList[selected.name]?.let(ObdUsb::identity) != selected)
            throw ObdTransportException("USB adapter detached. Reconnect, select it and grant access again")
        if (!manager.hasPermission(device)) throw ObdTransportException("USB access was removed. Grant access again")
    }
    override suspend fun configure(baud: Int) {
        for ((request, value, index) in ObdUsbProfiles.controls(baud)) {
            currentCoroutineContext().ensureActive()
            checkAttached()
            if (connection.controlTransfer(0x40, request, value, index, null, 0, 1000) != 0)
                throw ObdTransportException("USB UART configuration failed. Reconnect and check the selected profile")
        }
    }
    override fun readPacket(): ByteArray? {
        checkAttached()
        val packet = ByteArray(64)
        val count = connection.bulkTransfer(input, packet, packet.size, 100)
        if (count < 0) { checkAttached(); return null }
        return if (count == 0) null else packet.copyOf(count)
    }
    override fun write(bytes: ByteArray): Int { checkAttached(); return connection.bulkTransfer(output, bytes, bytes.size, 3000) }
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try { watcher?.close() } finally {
                watcher = null
                try { if (claimed) connection.releaseInterface(usbInterface) } finally { connection.close() }
            }
        }
    }
}
