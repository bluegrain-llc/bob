package com.bluegrain.garageaid

import android.content.Context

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
    fun connector(context: Context, target: ObdDriverTarget, catalog: ObdDriverCatalog = catalog(context)): ObdConnector {
        val profile = catalog.profile(target.profileId)
        val engine = when (profile.engine) {
            "tcp_elm" -> ObdTcpConnector(target.host, target.port)
            "classic_spp_elm" -> ObdBluetoothConnector(context, target.address, false)
            "ble_uart_elm" -> ObdBluetoothConnector(context, target.address, true, profile, BuildConfig.OBD_SCRIPTS_ENABLED)
            "ftdi_elm" -> ObdUsb.connector(context, requireNotNull(target.usb), target.baud)
            else -> throw ObdTransportException("Unsupported OBD engine")
        }
        return object : ObdConnector {
            override val transport = when (profile.engine) { "tcp_elm" -> "wifi.tcp"; "classic_spp_elm" -> "classic.spp"; "ble_uart_elm" -> "ble.gatt"; else -> "usb.serial" }
            override val phoneBluetooth = if (context.usesPhoneActivities() && transport in setOf("classic.spp", "ble.gatt"))
                PhoneBluetoothTarget(context.applicationContext, GarageAidPreferences(context).accountKey,
                    target.address, target.monitorSession) else null
            override var description = "${profile.id} · pack ${catalog.version} · " + if (target.automaticCandidate)
                "Paired adapter matched a Classic profile; ELM and vehicle support unverified"
                else engine.description
            override val protocols = maxOf(profile.protocols.first, engine.protocols.first)..minOf(profile.protocols.last, engine.protocols.last)
            override suspend fun open(): ObdLink {
                if (!BuildConfig.OBD_SCRIPTS_ENABLED) return engine.open()
                val payload = ObdScriptPackages(context).selectedPayload()
                val bridge = ObdScriptConnector(context, engine, payload, transport)
                description = obdAdapterDescription(profile.id + " · " + bridge.description)
                return bridge.open()
            }
        }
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
