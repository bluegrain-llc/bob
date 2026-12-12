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

internal object ObdUsb {
    private fun manager(context: Context) = context.getSystemService(UsbManager::class.java)
        ?: throw ObdTransportException("USB host access is unavailable on this phone")
    fun identity(device: UsbDevice) = ObdUsbIdentity(device.deviceName, device.deviceId, device.vendorId, device.productId)
    private fun endpoints(usbInterface: UsbInterface, limit: Int = usbInterface.endpointCount) =
        (0 until minOf(usbInterface.endpointCount, limit)).map { usbInterface.getEndpoint(it).let { endpoint ->
            ObdUsbEndpoint(endpoint.type, endpoint.direction, endpoint.maxPacketSize)
        } }
    private fun profile(device: UsbDevice): ObdUsbProfile? {
        val classes = (0 until device.interfaceCount).map { device.getInterface(it).interfaceClass }
        return when (device.interfaceCount) {
            1 -> ObdUsbProfiles.find(device.vendorId, device.productId, classes, endpoints(device.getInterface(0)))
            2 -> {
                if (!BuildConfig.OBD_TRIALS_ENABLED) return null
                val control = device.getInterface(0)
                val data = device.getInterface(1)
                if (control.alternateSetting != 0 || data.alternateSetting != 0 || control.id + 1 != data.id ||
                    control.endpointCount != 1 || control.getEndpoint(0).type != UsbConstants.USB_ENDPOINT_XFER_INT ||
                    control.getEndpoint(0).direction != UsbConstants.USB_DIR_IN) null
                else ObdUsbProfiles.cdc(device.productId, classes, control.interfaceSubclass, endpoints(data))
            }
            else -> null
        }
    }
    fun inventory(context: Context): List<ObdUsbRow> {
        val manager = manager(context)
        return manager.deviceList.values.sortedBy { it.deviceName }.take(64).map { device ->
            val profile = profile(device)
            val interfaces = (0 until minOf(device.interfaceCount, 8)).map { device.getInterface(it).let { usbInterface ->
                ObdUsbInterfaceDescriptor(usbInterface.interfaceClass, usbInterface.interfaceSubclass, usbInterface.interfaceProtocol,
                    endpoints(usbInterface, 8))
            } }
            ObdUsbRow(identity(device), "${profile?.label ?: "Unsupported USB device"} · %04X:%04X · ${device.deviceName}".format(device.vendorId, device.productId), profile, manager.hasPermission(device), interfaces)
        }
    }
    internal fun device(context: Context, selected: ObdUsbIdentity): UsbDevice =
        findObdUsbAttachment(manager(context).deviceList, selected, ::identity)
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
                val route = ObdUsbPermissionRoute(action, selected, ::granted)
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        @Suppress("DEPRECATION") val detached = if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED)
                            intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)?.let(ObdUsb::identity) else null
                        route.event(intent.action, detached)?.let(receive)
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
        override val description = "User-selected USB serial %04X:%04X UART $baud 8N1, ELM/protocol support unverified".format(selected.vendor, selected.product)
        override suspend fun open(): ObdLink = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val device = device(context, selected)
            val profile = profile(device) ?: throw ObdTransportException("Unsupported USB serial interface")
            val manager = manager(context)
            if (!manager.hasPermission(device)) throw ObdTransportException("Grant access to the selected USB adapter first")
            val driver = AndroidObdUsbDriver(context, device, manager, profile.id == ObdUsbProfiles.CDC_ACM)
            try {
                driver.configure(baud)
                currentCoroutineContext().ensureActive()
                ObdUsbSerialLink(driver)
            } catch (error: Throwable) { driver.close(); throw error }
        }
    }
}

/** One explicitly selected serial function with attachment-bound access. */
private class AndroidObdUsbDriver(context: Context, private val device: UsbDevice, private val manager: UsbManager,
    private val cdc: Boolean) : ObdUsbSerialDriver {
    override val ftdiStatusBytes = !cdc
    private val selected = ObdUsb.identity(device)
    private val controlInterface = device.getInterface(0)
    private val usbInterface = device.getInterface(if (cdc) 1 else 0)
    private val endpoints = (0 until usbInterface.endpointCount).map { usbInterface.getEndpoint(it) }
    private val input = endpoints.singleOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
        ?: throw ObdTransportException("Unsupported USB bulk input geometry")
    private val output = endpoints.singleOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
        ?: throw ObdTransportException("Unsupported USB bulk output geometry")
    private val connection = manager.openDevice(device) ?: throw ObdTransportException("Could not open the selected USB adapter. Grant access and retry")
    private val lease = ObdUsbLease(connection::close)
    init {
        try {
            lease.publish(ObdUsb.watch(context) { detached -> if (detached == selected) close() })
            checkAttached()
            if (cdc) lease.claim({ connection.claimInterface(controlInterface, false) }, { connection.releaseInterface(controlInterface) })
            lease.claim({ connection.claimInterface(usbInterface, false) }, { connection.releaseInterface(usbInterface) })
        } catch (error: Throwable) { close(); throw error }
    }
    private fun checkAttached() {
        lease.check()
        if (manager.deviceList[selected.name]?.let(ObdUsb::identity) != selected)
            throw ObdTransportException("USB adapter detached. Reconnect, select it and grant access again")
        if (!manager.hasPermission(device)) throw ObdTransportException("USB access was removed. Grant access again")
    }
    override suspend fun configure(baud: Int) {
        if (cdc) {
            val settings = ObdUsbProfiles.lineCoding(baud)
            checkAttached()
            if (connection.controlTransfer(0x21, 0x20, 0, controlInterface.id, settings, settings.size, 1000) != settings.size)
                throw ObdTransportException("USB CDC/ACM line settings were rejected")
            currentCoroutineContext().ensureActive()
            checkAttached()
            if (connection.controlTransfer(0x21, 0x22, 0x03, controlInterface.id, null, 0, 1000) != 0)
                throw ObdTransportException("USB CDC/ACM control lines were rejected")
            return
        }
        for ((request, value, index) in ObdUsbProfiles.controls(baud)) {
            currentCoroutineContext().ensureActive()
            checkAttached()
            if (connection.controlTransfer(0x40, request, value, index, null, 0, 1000) != 0)
                throw ObdTransportException("USB UART configuration failed. Reconnect and check the selected profile")
        }
    }
    override fun readPacket(timeoutMillis: Int): ByteArray? {
        checkAttached()
        val packet = ByteArray(input.maxPacketSize)
        val count = connection.bulkTransfer(input, packet, packet.size, timeoutMillis)
        if (count < 0) { checkAttached(); return null }
        return if (count == 0) null else packet.copyOf(count)
    }
    override fun write(bytes: ByteArray): Int { checkAttached(); return connection.bulkTransfer(output, bytes, bytes.size, 3000) }
    override fun close() = lease.close()
}
