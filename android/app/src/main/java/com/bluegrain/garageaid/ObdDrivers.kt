package com.bluegrain.garageaid

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.InetAddress

/** Endpoint/access identity is separate from driver data and reported vehicle capabilities. */
internal data class ObdDriverTarget(
    val profileId: String, val address: String = "", val host: String = "", val port: Int = 35000,
    val usb: ObdUsbIdentity? = null, val baud: Int = 115200, val automaticCandidate: Boolean = false,
    val monitorSession: String? = null,
)

internal object ObdDrivers {
    fun catalog(context: Context) = context.assets.open("obd/drivers.json").use {
        ObdDriverCatalog.parse(it.readBytes())
    }
    fun connector(context: Context, target: ObdDriverTarget, catalog: ObdDriverCatalog = catalog(context),
        adapterDigest: String? = null, scriptOverride: ObdSelectedScript? = null, transportOnly: Boolean = false,
        observeBle: (List<Map<String, Any?>>) -> Unit = {}, authorize: () -> Unit = {}): ObdConnector {
        val profile = catalog.profile(target.profileId)
        fun engine(mapping: ObdBleMapping? = null): ObdConnector = when (profile.engine) {
            "tcp_elm" -> ObdTcpConnector(target.host, target.port) { socket, address -> wifiNetwork(context, address)?.bindSocket(socket) }
            "udp_elm" -> {
                check(BuildConfig.OBD_TRIALS_ENABLED) { "The WiCAN PRO UDP transport requires a qualification build" }
                ObdUdpConnector(target.host, target.port) { socket, address -> wifiNetwork(context, address)?.bindSocket(socket) }
            }
            "classic_spp_elm" -> ObdBluetoothConnector(context, target.address, false)
            "ble_uart_elm" -> ObdBluetoothConnector(context, target.address, true, profile, BuildConfig.OBD_SCRIPTS_ENABLED && !transportOnly, mapping)
            "ftdi_elm" -> ObdUsb.connector(context, requireNotNull(target.usb), target.baud)
            else -> throw ObdTransportException("Unsupported OBD engine")
        }
        val engine = engine()
        return object : ObdConnector {
            override val transport = when (profile.engine) { "tcp_elm" -> "wifi.tcp"; "udp_elm" -> "wifi.udp"; "classic_spp_elm" -> "classic.spp"; "ble_uart_elm" -> "ble.gatt"; else -> "usb.serial" }
            override val phoneBluetooth = if (context.usesPhoneActivities() && transport in setOf("classic.spp", "ble.gatt"))
                PhoneBluetoothTarget(context.applicationContext, GarageAidPreferences(context).accountKey,
                    target.address, target.monitorSession) else null
            override var description = "${profile.id} · pack ${catalog.version} · " + if (target.automaticCandidate)
                "Paired adapter matched a Classic profile; ELM and vehicle support unverified"
                else engine.description
            override val protocols = maxOf(profile.protocols.first, engine.protocols.first)..minOf(profile.protocols.last, engine.protocols.last)
            override suspend fun open(): ObdLink {
                if (transportOnly || !BuildConfig.OBD_SCRIPTS_ENABLED || transport == "wifi.udp") {
                    authorize()
                    return engine.open()
                }
                val prefs = GarageAidPreferences(context)
                val owner = prefs.accountKey
                val scope = prefs.obdScope
                val trials = if (BuildConfig.OBD_TRIALS_ENABLED && scriptOverride == null && adapterDigest != null)
                    ObdTrialStore(context, owner) else null
                val trial = adapterDigest?.let { trials?.active(prefs.deviceId, it) }
                val packages = ObdScriptPackages(context)
                var inventory: List<Map<String, Any?>>? = null
                val payload = scriptOverride ?: trial?.selection ?: run {
                    val preferred = packages.selectedPayload()
                    if (preferred.family == null) preferred
                    else {
                        if (transport == "ble.gatt" && preferred.family.transport == "ble") {
                            authorize()
                            // Identify the family from GATT descriptors before applying any settings.
                            inventory = try { engine.open().use { (it as ObdConfigurableLink).services() } }
                            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: java.io.IOException) { null }
                        }
                        packages.selectedPayload { candidate ->
                            candidate.family == null || inventory?.let { candidate.family.matches(transport, it) } == true
                        }
                    }
                }
                val native = if (payload.bleMapping == null) engine else engine(payload.bleMapping)
                val bridge = ObdScriptConnector(context, native, payload, transport, { services ->
                    observeBle(services)
                    if (payload.family?.transport == "ble") {
                        check(payload.family.matches(transport, services)) { "Bluetooth adapter family changed" }
                    }
                }) {
                    authorize()
                    if (trial != null) {
                        check(prefs.accountKey == owner && prefs.obdScope == scope &&
                            trials?.active(prefs.deviceId, checkNotNull(adapterDigest))?.envelopeDigest == trial.envelopeDigest) {
                            "The adapter trial is no longer authorized"
                        }
                    }
                }
                description = obdAdapterDescription(profile.id + " · " + bridge.description)
                return bridge.open()
            }
        }
    }

    @Suppress("DEPRECATION")
    internal fun wifiNetwork(context: Context, address: InetAddress): Network? {
        if (BuildConfig.DEBUG && address.isLoopbackAddress) return null // Local ELM fixture.
        require(!address.isMulticastAddress && !address.isAnyLocalAddress && (address.address[0].toInt() and 255) < 224)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
            ?: throw ObdTransportException("Phone network status is unavailable")
        val matches = connectivity.allNetworks.filter { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().any {
                    isUnicastOnLink(address, it.address, it.prefixLength)
                }
        }
        return matches.singleOrNull() ?: throw ObdTransportException("Connect the phone to the adapter’s Wi-Fi network and check its IPv4 address")
    }

    internal fun isUnicastOnLink(destination: InetAddress, local: InetAddress, prefix: Int): Boolean {
        if (destination == local || local.address.size != 4 || destination.address.size != 4 || prefix !in 0..32) return false
        fun number(address: InetAddress) = address.address.fold(0L) { n, byte -> n * 256 + (byte.toInt() and 255) }
        val peer = number(destination)
        val hostMask = (1L shl (32 - prefix)) - 1
        if (((peer xor number(local)) and hostMask.inv()) != 0L) return false
        val host = peer and hostMask
        return prefix >= 31 || host != 0L && host != hostMask
    }

    /** Only invoked by an explicit read. Paired inventory does not prove vehicle compatibility. */
    fun automaticClassic(devices: List<ObdBluetoothDevice>, catalog: ObdDriverCatalog): ObdBluetoothDevice? {
        // Android inventory is capped at 64 rows; a full page cannot establish uniqueness.
        if (devices.size >= 64) return null
        val classic = catalog.profiles.filter { it.engine == "classic_spp_elm" }
        val candidates = devices.distinctBy { it.address }.filter { row ->
            row.paired && row.type != 2 && classic.any { it.matchesName(row.name) }
        }
        return candidates.singleOrNull()
    }

    /** Resolve an explicit read without changing the selected device or saved settings. */
    fun classicReadCandidate(transport: String, address: String, host: String, pairingPending: Boolean,
        devices: List<ObdBluetoothDevice>, catalog: ObdDriverCatalog): ObdBluetoothDevice? {
        if (pairingPending) return null
        if (transport in setOf("classic", "ble") && address.isNotBlank()) {
            val selected = devices.singleOrNull { it.address == address && it.paired } ?: return null
            if (selected.type == 2) return null
            if (transport == "classic") return selected
            // The compiled BLE path is CX-specific. A known Classic/dual-mode
            // dongle selected under that profile can use SPP on the SAME address.
            if (selected.type !in setOf(1, 3) || catalog.profiles.any { it.engine == "ble_uart_elm" && it.matchesName(selected.name) }) return null
            return selected.takeIf { row -> catalog.profiles.any { it.engine == "classic_spp_elm" && it.matchesName(row.name) } }
        }
        if (address.isNotBlank() || host.isNotBlank() || transport == "usb") return null
        return automaticClassic(devices, catalog)
    }
}

/** Capture schema counts UTF-8 bytes; never split a code point in its display label. */
internal fun obdAdapterDescription(value: String): String = buildString {
    var bytes = 0
    val points = value.codePoints().iterator()
    while (points.hasNext()) {
        val text = String(Character.toChars(points.nextInt()))
        val count = text.toByteArray(Charsets.UTF_8).size
        if (bytes + count > 256) break
        append(text); bytes += count
    }
}
