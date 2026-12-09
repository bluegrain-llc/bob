package com.bluegrain.garageaid

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object WakePhrases {
    val GRAMMAR get() = grammar(AssistantName.DEFAULT)
    fun grammar(helperName: String): String {
        val name = CommandRouter.normalized(helperName)
        return grammarJson(listOf("$name wake up", "$name don't wake up", "wake up", "look", "$name look", "$name don't look", "$name sleep", "$name take a photo", "[unk]"))
    }
    fun matches(text: String, helperName: String = AssistantName.DEFAULT): Boolean = Regex(
        "(?:^|\\s)" + Regex.escape(CommandRouter.normalized(helperName)) + "\\s+wake\\s+up(?=\\s|$)"
    ).containsMatchIn(CommandRouter.normalized(text))
    /** The constrained pass can repair a name; ordinary speech must retain a positive wake request. */
    fun confirm(raw: String, constrained: String, helperName: String = AssistantName.DEFAULT): Boolean {
        if (!matches(constrained, helperName)) return false
        val full = CommandRouter.normalized(raw)
        val name = CommandRouter.normalized(helperName)
        // A custom name can itself contain “wake up”; its following phrase is the request.
        val wake = Regex("(?:^| )wake up(?= |$)").findAll(full).firstOrNull {
            full.substring(0, it.range.first).trim() == name
        } ?: Regex("(?:^| )wake up(?= |$)").find(full) ?: return false
        val before = full.substring(0, wake.range.first).trim()
        if (before.isEmpty()) return false
        val words = before.split(' ')
        if (words.size > CommandRouter.normalized(helperName).split(' ').size + 1) return false
        if (words.any { it in AssistantName.reservedWords }) return false
        // Repairs were checked for the original suggestions. Custom names need an exact positive name.
        if (AssistantName.choices.none { CommandRouter.normalized(it) == name }) return before == name
        return AssistantName.choices.none { CommandRouter.normalized(it) != CommandRouter.normalized(helperName) && CommandRouter.normalized(it) == before }
    }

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

/** A constrained pass can repair GarageAid's name, but cannot erase negation or extra words. */
object LocalCommandGrammar {
    val GRAMMAR get() = grammar(AssistantName.DEFAULT)
    fun grammar(helperName: String): String {
        val name = CommandRouter.normalized(helperName)
        return grammarJson(listOf(name, "[unk]") + CommandRouter.phrases.keys.flatMap { listOf(it, "$name $it", "don't $it", "$name don't $it") })
    }
    fun confirm(raw: String, constrained: String, helperName: String = AssistantName.DEFAULT): RoutedCommand? {
        val full = CommandRouter.normalized(raw)
        val candidate = CommandRouter.normalized(constrained)
        fun body(text: String) = text.removePrefix("${CommandRouter.normalized(helperName)} ")
        if (body(full) != body(candidate)) return null
        return CommandRouter.route(candidate, true, helperName)?.takeIf { it.command != LocalCommand.WAKE }
    }
}

/** Reject recognized playback without imposing another wake phrase on the user. */
internal class SpeechEchoGuard(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    data class Playback(@Volatile var words: List<String>, @Volatile var until: Long)
    @Volatile private var playback: Playback? = null
    @Synchronized fun begin(text: String) {
        val current = playback
        if (current != null && current.until == Long.MAX_VALUE) current.words = words(text)
        else playback = Playback(words(text), Long.MAX_VALUE)
    }
    @Synchronized fun end() { playback?.until = now() + 1500 }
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

private fun grammarJson(phrases: List<String>) = phrases.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
