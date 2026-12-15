package com.bluegrain.garageaid

/** The native command plan is authoritative for every physical write. */
internal object ObdScriptReadPolicy {
    private val setup = setOf("ATD", "ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATDPN", "0100")
    private val read = ObdPlan.metrics.map(ObdMetric::request).toSet() + ObdReader.requests +
        ObdBasicFaults.requests + setOf("0100", "0120", "0140")

    fun checkWrite(bytes: ByteArray, initializing: Boolean, requested: String?) {
        val command = bytes.toString(Charsets.US_ASCII).removeSuffix("\r")
        val allowed = if (initializing) command in setup || command.matches(Regex("ATSP[0-9]"))
            else command == requested && command in read
        check(allowed && bytes.contentEquals("$command\r".toByteArray(Charsets.US_ASCII))) {
            "Adapter operation is outside the native read-only plan"
        }
    }

    fun reply(raw: CharSequence): String {
        check(raw.length in 1..8193 && raw.last() == '>') { "Adapter reply is incomplete" }
        val text = raw.dropLast(1).toString()
        check(text.all { it.code in 9..13 || it.code in 32..126 && it != '>' }) {
            "Invalid adapter response format"
        }
        return text
    }

    fun verifyReply(raw: CharSequence, reported: String): String = reply(raw).also {
        check(it == reported) { "Script result differs from the adapter reply" }
    }

    private val bleSearchStatus = Regex("OK[\\r\\n]+>SEARCHING\\.\\.\\.[\\r\\n]+")

    fun hasBleSetupSearchStatus(transport: String?, command: String, reply: CharSequence): Boolean =
        transport == "ble.gatt" && command == "ATCAF1" && reply.length <= 20 && bleSearchStatus.matches(reply)
}
