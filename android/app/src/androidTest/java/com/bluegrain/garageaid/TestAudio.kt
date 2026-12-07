package com.bluegrain.garageaid

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun resampleTestWav(wav: ByteArray): ShortArray {
        val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        check(String(wav.copyOfRange(0, 4)) == "RIFF")
        var rate = 0; var channels = 0; var bits = 0; var start = 0; var length = 0
        var offset = 12
        while (offset + 8 <= wav.size) {
            val name = String(wav.copyOfRange(offset, offset + 4))
            val size = buffer.getInt(offset + 4)
            if (name == "fmt ") { channels = buffer.getShort(offset + 10).toInt(); rate = buffer.getInt(offset + 12); bits = buffer.getShort(offset + 22).toInt() }
            if (name == "data") { start = offset + 8; length = minOf(size, wav.size - start); break }
            offset += 8 + size + size % 2
        }
        check(rate > 0 && channels > 0 && bits == 16 && length > 0)
        val frames = length / (2 * channels)
        return ShortArray((frames.toLong() * 16000 / rate).toInt()) { index -> buffer.getShort(start + ((index.toLong() * rate / 16000).toInt().coerceAtMost(frames - 1)) * channels * 2) }
    }
