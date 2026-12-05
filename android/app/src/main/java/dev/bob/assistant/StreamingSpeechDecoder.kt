package dev.bob.assistant

import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

/** Owned by the decoder coroutine; the AudioRecord reader never waits for Vosk. */
internal class StreamingSpeechDecoder(model: Model, awake: Boolean) : AutoCloseable {
    private val speech = Recognizer(model, 16000f)
    private val controls = try {
        Recognizer(model, 16000f, if (awake) LocalCommandGrammar.GRAMMAR else WakePhrases.GRAMMAR)
    } catch (e: Exception) { speech.close(); throw e }
    private val speechParts = mutableListOf<String>()
    private val controlParts = mutableListOf<String>()

    fun append(pcm: ByteArray) {
        if (speech.acceptWaveForm(pcm, pcm.size)) collect(speech.result, speechParts)
        if (controls.acceptWaveForm(pcm, pcm.size)) collect(controls.result, controlParts)
    }
    fun finish(): Pair<Result<String>, String> {
        collect(speech.finalResult, speechParts)
        collect(controls.finalResult, controlParts)
        val text = speechParts.joinToString(" ")
        return runCatching {
            check(text.isNotBlank()) { "Не расслышал вопрос на телефоне. Повторите его или выберите OpenAI в настройках" }
            text
        } to controlParts.joinToString(" ")
    }
    private fun collect(json: String, into: MutableList<String>) {
        JSONObject(json).optString("text").trim().takeIf { it.isNotEmpty() }?.let(into::add)
    }
    override fun close() { try { speech.close() } finally { controls.close() } }
}
