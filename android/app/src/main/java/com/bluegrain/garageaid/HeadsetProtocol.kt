package com.bluegrain.garageaid

import java.util.BitSet

/** E12/GlassX control wire format. No vendor binary, cloud service or firmware commands. */
internal object HeadsetProtocol {
    data class Packet(val command: Int, val payload: ByteArray)
    fun command(id: Int, vararg payload: Int): ByteArray {
        require(id in 0..255 && payload.all { it in 0..255 } && payload.size <= 512)
        val length = payload.size + 2
        return byteArrayOf(0xab.toByte(), 0x55, (length shr 8).toByte(), length.toByte(), id.toByte()) +
            payload.map { it.toByte() }.toByteArray() + ((id + payload.sum()) and 255).toByte()
    }
    /** GATT may split or combine frames. Bound both advertised and accumulated sizes. */
    class Decoder(private val fileChannel: Boolean = false) {
        private var pending = byteArrayOf()
        fun feed(bytes: ByteArray): List<Packet> {
            check(pending.size + bytes.size <= 8192) { "The headset packet is too large" }
            pending += bytes
            val packets = mutableListOf<Packet>()
            while (pending.size >= 4) {
                val magic = if (fileChannel) 0x52 else 0xac
                val second = if (fileChannel) 0x58 else 0x55
                check(pending[0].u() == magic && pending[1].u() == second) { "Invalid headset packet" }
                val length = (pending[2].u() shl 8) or pending[3].u()
                check(length in 2..4096) { "Invalid headset packet length" }
                val total = length + if (fileChannel) 6 else 4
                if (pending.size < total) break
                val payloadEnd = length + 3
                if (fileChannel) {
                    check(pending[total - 2].u() == 0x58 && pending[total - 1].u() == 0x52) { "Corrupt headset photo packet" }
                } else {
                    val checksum = (4 until payloadEnd).sumOf { pending[it].u() } and 255
                    check(checksum == pending[payloadEnd].u()) { "Corrupt headset response" }
                }
                packets += Packet(pending[4].u(), pending.copyOfRange(5, payloadEnd))
                pending = pending.copyOfRange(total, pending.size)
            }
            return packets
        }
    }
    class Photo {
        private val data = ByteArray(6 * 1024 * 1024)
        private val present = BitSet(data.size)
        private var size = 0
        private var started = false
        private var expected = 0
        fun accept(packet: Packet): ByteArray? {
            when (packet.command) {
                0x97 -> {
                    check(!started && packet.payload.size >= 4) { "Invalid photo header" }
                    val length = packet.payload.take(4).fold(0L) { n, b -> (n shl 8) or b.u().toLong() }
                    check(length in 4..data.size.toLong()) { "Invalid photo size" }
                    expected = length.toInt(); started = true
                }
                0x98 -> {
                    check(started && packet.payload.size > 4) { "Invalid photo fragment" }
                    val offset = packet.payload.take(4).fold(0L) { n, b -> (n shl 8) or b.u().toLong() }
                    val count = packet.payload.size - 4
                    check(offset <= expected - count) { "The headset photo is too large" }
                    val start = offset.toInt()
                    for (i in 0 until count) {
                        check(!present[start+i] || data[start+i] == packet.payload[i+4]) { "Conflicting photo fragments" }
                        data[start+i] = packet.payload[i+4]
                    }
                    present.set(start, start + count); size = maxOf(size, start + count)
                }
                0x99 -> {
                    check(started && size == expected && present.nextClearBit(0) >= size) { "Photo transfer is incomplete" }
                    // E12 aligns its declared transfer length to four bytes with up to three zero bytes.
                    var end = size
                    while (end > size - 3 && data[end - 1].u() == 0) end--
                    check(data[0].u() == 255 && data[1].u() == 216 && data[end-2].u() == 255 && data[end-1].u() == 217) { "The headset photo is corrupt" }
                    return data.copyOf(end)
                }
            }
            return null
        }
    }
    fun Byte.u() = toInt() and 255
}
