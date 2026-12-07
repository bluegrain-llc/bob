package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class HeadsetProtocolTest {
    private fun packet(cmd: Int, vararg payload: Int) = HeadsetProtocol.Packet(cmd, payload.map(Int::toByte).toByteArray())
    @Test fun commandsAndFragmentedRepliesUseLengthAndChecksum() {
        assertArrayEquals(byteArrayOf(0xab.toByte(), 0x55, 0, 3, 0x22, 0x31, 0x53), HeadsetProtocol.command(0x22, 0x31))
        val reply = HeadsetProtocol.command(0x17, 0x38, 0x30, 0).also { it[0] = 0xac.toByte() }
        val decoder = HeadsetProtocol.Decoder()
        assertTrue(decoder.feed(reply.copyOfRange(0, 3)).isEmpty())
        val packets = decoder.feed(reply.copyOfRange(3, reply.size) + reply)
        assertEquals(listOf(0x17, 0x17), packets.map { it.command })
        assertThrows(IllegalStateException::class.java) { decoder.feed(reply.also { it[it.lastIndex] = 0 }) }
    }
    @Test fun rejectsInvalidLengthsAndOversizedBuffers() {
        assertThrows(IllegalStateException::class.java) { HeadsetProtocol.Decoder().feed(byteArrayOf(0xac.toByte(), 0x55, 0x7f, 0xff.toByte())) }
        assertThrows(IllegalStateException::class.java) { HeadsetProtocol.Decoder().feed(ByteArray(8193)) }
    }
    @Test fun fileFramingMatchesRealE12BeginPacket() {
        val frame = byteArrayOf(0x52, 0x58, 0, 7, 0x97.toByte(), 0, 0, 0x17, 0x28, 2, 0x80.toByte(), 0x58, 0x52)
        val decoder = HeadsetProtocol.Decoder(true)
        assertTrue(decoder.feed(frame.copyOfRange(0, 8)).isEmpty())
        val decoded = decoder.feed(frame.copyOfRange(8, frame.size)).single()
        assertEquals(0x97, decoded.command); assertArrayEquals(byteArrayOf(0, 0, 0x17, 0x28, 2), decoded.payload)
    }
    @Test fun photoReassemblesOffsetsAndIdenticalDuplicatesAndRemovesAlignment() {
        val photo = HeadsetProtocol.Photo()
        photo.accept(packet(0x97, 0, 0, 0, 8, 2))
        photo.accept(packet(0x98, 0, 0, 0, 4, 0xff, 0xd9, 0, 0))
        val first = packet(0x98, 0, 0, 0, 0, 0xff, 0xd8, 0x12, 0x34)
        photo.accept(first); photo.accept(first)
        assertArrayEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0x12, 0x34, 0xff.toByte(), 0xd9.toByte()), photo.accept(packet(0x99, 0)))
    }
    @Test fun incompleteOrContradictoryPhotoIsNeverReturned() {
        val photo = HeadsetProtocol.Photo(); photo.accept(packet(0x97, 0, 0, 0, 8, 2))
        photo.accept(packet(0x98, 0, 0, 0, 0, 0xff, 0xd8))
        assertThrows(IllegalStateException::class.java) { photo.accept(packet(0x98, 0, 0, 0, 1, 0x11)) }
        assertThrows(IllegalStateException::class.java) { photo.accept(packet(0x99, 0)) }
    }
}
