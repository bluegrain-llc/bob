package dev.bob.assistant

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object WakePhrases {
    const val GRAMMAR = """["боб проснись", "боб не проснись", "проснись", "смотри", "посмотри", "боб смотри", "боб посмотри", "боб не смотри", "боб не посмотри", "боб спи", "боб сделай фото", "[unk]"]"""
    private val phrase = Regex("(?:^|\\s)боб\\s+проснись(?=\\s|$)")
    fun matches(text: String) = phrase.containsMatchIn(CommandRouter.normalized(text))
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
    var samplesAfterTrigger = 0; private set
    private var silence = 0
    fun append(chunk: ShortArray, length: Int): Boolean {
        val used = minOf(length, 320_000 - samplesAfterTrigger)
        output.write(pcmBytes(chunk, used))
        samplesAfterTrigger += used
        silence = if (rms(chunk, used) < threshold) silence + used else 0
        return silence >= 19_200 || samplesAfterTrigger >= 320_000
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

/** A constrained pass can repair Bob's name, but cannot erase negation or extra words. */
object LocalCommandGrammar {
    const val GRAMMAR = """["боб", "боб фото", "фото", "боб видео", "видео", "боб стоп видео", "стоп видео", "боб текст", "текст", "боб устройства", "устройства", "боб диалоги", "диалоги", "боб медиа", "медиа", "боб конфигурация", "конфигурация", "боб не фото", "боб не видео", "боб спи", "спи", "боб засни", "засни", "боб отмена", "отмена", "боб отмени", "отмени", "боб сделай фото", "сделай фото", "боб сфотографируй", "сфотографируй", "боб начни запись видео", "начни запись видео", "боб запиши видео", "запиши видео", "боб останови запись", "останови запись", "боб останови запись видео", "останови запись видео", "боб закончи запись", "закончи запись", "боб настройка", "настройка", "боб не сделай фото", "боб не начинай запись видео", "боб не спи", "не делай фото", "не начинай запись видео", "[unk]"]"""
    fun confirm(raw: String, constrained: String): RoutedCommand? {
        val full = CommandRouter.normalized(raw)
        val candidate = CommandRouter.normalized(constrained)
        fun body(text: String) = text.split(' ').let { words -> if (words.firstOrNull() in setOf("боб", "бог", "вот")) words.drop(1).joinToString(" ") else text }
        if (body(full) != body(candidate)) return null
        return CommandRouter.route(candidate, true)?.takeIf { it.command != LocalCommand.WAKE }
    }
}

/** Reject recognized playback without imposing another wake phrase on the user. */
internal class SpeechEchoGuard(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    data class Playback(val words: List<String>, val until: Long)
    @Volatile private var playback: Playback? = null
    fun begin(text: String) { playback = Playback(words(text), Long.MAX_VALUE) }
    fun end() { playback = playback?.copy(until = now() + 1500) }
    fun snapshot(): Playback? = playback?.takeIf { it.until >= now() }
    fun isEcho(text: String, heardDuring: Playback?): Boolean {
        val candidate = words(text)
        val spoken = heardDuring?.words ?: return false
        if (candidate.isEmpty()) return true
        if (candidate.size > spoken.size) return false
        // Preserve corrections and negation; new words are not treated as echo.
        return (0..spoken.size - candidate.size).any { offset ->
            candidate.indices.all { index -> candidate[index] == spoken[offset + index] }
        }
    }
    private fun words(text: String) = CommandRouter.normalized(text).split(' ').filter { it.isNotEmpty() }
}
