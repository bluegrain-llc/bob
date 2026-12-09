package com.bluegrain.garageaid

import android.content.Context

/** Endpoint/access identity is separate from driver data and reported vehicle capabilities. */
internal data class ObdDriverTarget(
    val profileId: String, val address: String = "", val host: String = "", val port: Int = 35000,
    val usb: ObdUsbIdentity? = null, val baud: Int = 115200, val automaticCandidate: Boolean = false,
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
            override var description = "${profile.id} · pack ${catalog.version} · " + if (target.automaticCandidate)
                "Single candidate from Android paired inventory; ELM and vehicle support unverified"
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
