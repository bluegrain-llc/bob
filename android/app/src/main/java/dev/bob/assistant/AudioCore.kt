package dev.bob.assistant

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object WakePhrases {
    // Keep ordinary look-phrases and unknown speech as explicit rejection alternatives.
    const val GRAMMAR = """["боб смотри", "боб посмотри", "смотри", "посмотри", "вот смотри", "вот посмотри", "боб не смотри", "боб не посмотри", "[unk]"]"""
    private val phrase = Regex("(?:^|\\s)боб\\s+(?:смотри|посмотри)(?=\\s|$)")
    fun matches(text: String) = phrase.containsMatchIn(text.lowercase().replace(Regex("[^а-яёa-z\\s]"), " ").replace('ё', 'е'))
}
/** PCM ring and endpointing use sample counts, independent of recognition/CPU timing. */
class PcmRing(private val capacity: Int = 32_000) {
    private val samples = ShortArray(capacity)
    private var index = 0
    private var count = 0
    fun add(chunk: ShortArray, length: Int = chunk.size) { for (i in 0 until length) { samples[index] = chunk[i]; index = (index + 1) % capacity; count = minOf(capacity, count + 1) } }
    fun snapshot() = ShortArray(count) { samples[(index - count + it + capacity) % capacity] }
    fun clear() { index = 0; count = 0 }
}
class ClipRecorder(preRoll: ShortArray, private val threshold: Double) {
    private val output = ByteArrayOutputStream().apply { write(pcmBytes(preRoll)) }
    private var recorded = 0
    private var silence = 0
    fun append(chunk: ShortArray, length: Int): Boolean {
        val used = minOf(length, 320_000 - recorded)
        output.write(pcmBytes(chunk, used))
        recorded += used
        silence = if (rms(chunk, used) < threshold) silence + used else 0
        return silence >= 19_200 || recorded >= 320_000
    }
    fun wav(): ByteArray = wav(output.toByteArray())
}
fun rms(samples: ShortArray, length: Int): Double {
    if (length == 0) return 0.0
    var sum = 0.0
    for (i in 0 until length) sum += samples[i].toDouble() * samples[i]
    return sqrt(sum / length)
}
fun pcmBytes(samples: ShortArray, length: Int = samples.size): ByteArray = ByteBuffer.allocate(length * 2).order(ByteOrder.LITTLE_ENDIAN).apply { for (i in 0 until length) putShort(samples[i]) }.array()
fun wav(pcm: ByteArray): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray()); putInt(16)
    putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
    put("data".toByteArray()); putInt(pcm.size); put(pcm)
}.array()
