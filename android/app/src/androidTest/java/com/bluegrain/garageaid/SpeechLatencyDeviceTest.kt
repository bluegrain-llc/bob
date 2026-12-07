package com.bluegrain.garageaid

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.vosk.Model

/** Same native model/PCM and command rejection pass; only their scheduling changes. */
class SpeechLatencyDeviceTest {
    @Test fun streamingPreservesTextAndMovesDecodingBeforeTheEndpoint() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidSpeechLatency") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pcm = pcmBytes(resampleTestWav(instrumentation.context.assets.open("question-en.wav").use { it.readBytes() }))
        val batch = mutableListOf<Long>(); val tails = mutableListOf<Long>()
        Model(VoiceEngine.unpackModel(instrumentation.targetContext)).use { model ->
            repeat(3) { iteration ->
                val batchStart = SystemClock.elapsedRealtimeNanos()
                val expected = transcribePcm(model, pcm)
                val expectedControl = recognizeGrammar(model, pcm, LocalCommandGrammar.GRAMMAR)
                batch += (SystemClock.elapsedRealtimeNanos() - batchStart) / 1_000_000
                StreamingSpeechDecoder(model, true).use { decoder ->
                    val start = SystemClock.elapsedRealtimeNanos()
                    for (offset in pcm.indices step 3200) {
                        decoder.append(pcm.copyOfRange(offset, minOf(offset + 3200, pcm.size)))
                        // Reproduce microphone delivery instead of decoding an entire clip at its end.
                        val due = start + minOf(offset + 3200, pcm.size) * 1_000_000_000L / 32000
                        val wait = (due - SystemClock.elapsedRealtimeNanos()) / 1_000_000
                        if (wait > 0) delay(wait)
                    }
                    val tailStart = SystemClock.elapsedRealtimeNanos()
                    val (actual, control) = decoder.finish()
                    tails += (SystemClock.elapsedRealtimeNanos() - tailStart) / 1_000_000
                    assertEquals(expected, actual.getOrThrow()); assertEquals(expectedControl, control)
                    assertTrue("Decoder fell more than the silence endpoint behind real time", (tailStart - start) / 1_000_000 < pcm.size / 32 + 1200)
                    Log.i("GarageAidSpeechLatency", "sample=$iteration batch_ms=${batch.last()} streaming_tail_ms=${tails.last()}")
                }
            }
            StreamingSpeechDecoder(model, true).use { decoder ->
                decoder.append(ByteArray(32000))
                assertTrue(decoder.finish().first.isFailure)
            }
            StreamingSpeechDecoder(model, true).use { decoder ->
                decoder.append(pcm)
                assertTrue("A new utterance lost its question", decoder.finish().first.getOrThrow().contains("part"))
            }
        }
        assertTrue("No reduction in decoding after the endpoint: batch=$batch, streaming=$tails", tails.sorted()[1] < batch.sorted()[1])
    }
}
