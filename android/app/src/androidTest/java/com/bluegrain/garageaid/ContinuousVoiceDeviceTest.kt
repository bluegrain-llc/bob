package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Real streaming Vosk and production endpointing, with recorded input instead of room acoustics. */
class ContinuousVoiceDeviceTest {
    private class RecordedMicrophone : VoiceMicrophone {
        val frames = LinkedBlockingQueue<ShortArray>(256)
        val readSamples = AtomicLong()
        val closed = AtomicBoolean()
        private val stopped = AtomicBoolean()
        override fun start() {}
        override fun read(buffer: ShortArray): Int {
            if (stopped.get()) return -1
            val samples = frames.poll(100, TimeUnit.MILLISECONDS) ?: ShortArray(1600)
            if (stopped.get()) return -1
            Thread.sleep(25)
            samples.copyInto(buffer)
            readSamples.addAndGet(samples.size.toLong())
            return samples.size
        }
        override fun timestamp() = readSamples.get() to (readSamples.get() * 1_000_000_000L / 16000)
        override fun stop() { stopped.set(true); frames.offer(ShortArray(0)) }
        override fun close() { stop(); closed.set(true) }
        fun feed(samples: ShortArray) {
            samples.asList().chunked(1600).forEach { chunk -> check(frames.offer(chunk.toShortArray(), 5, TimeUnit.SECONDS)) }
        }
    }
    @Test fun repliesCaptureAndVideoDoNotDropCompleteUtterances() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = resampleTestWav(instrumentation.context.assets.open("question-en.wav").use { it.readBytes() })
        val input = RecordedMicrophone()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val clips = Channel<VoiceClip>(8)
        val failures = Channel<String>(1)
        val phases = Channel<VoiceInputPhase>(Channel.UNLIMITED)
        val opens = AtomicInteger()
        val videoSamples = AtomicLong()
        val engine = VoiceEngine(context, scope, {}, { check(clips.trySend(it).isSuccess) },
            { failures.trySend(it) }, dialogMode = true,
            onPcm = { _, length, _ -> videoSamples.addAndGet(length.toLong()) },
            microphone = { opens.incrementAndGet(); input })
        scope.launch(Dispatchers.Unconfined) {
            engine.inputPhase.collect { phases.send(it) }
        }
        suspend fun question(): VoiceClip {
            input.feed(ShortArray(16000) + fixture + ShortArray(32000))
            return withTimeout(30_000) { clips.receive() }.also {
                assertTrue(failures.tryReceive().isFailure)
                assertFalse(it.localTranscript?.getOrThrow().isNullOrBlank())
            }
        }
        try {
            engine.start(); engine.setAwake(true)
            val ordinary = question()
            withTimeout(10_000) {
                assertEquals(VoiceInputPhase.STARTING, phases.receive())
                assertEquals(VoiceInputPhase.LISTENING, phases.receive())
                assertEquals(VoiceInputPhase.HEARING_AUDIO, phases.receive())
                assertEquals(VoiceInputPhase.TRANSCRIBING, phases.receive())
                assertEquals(VoiceInputPhase.LISTENING, phases.receive())
            }
            val expected = CommandRouter.normalized(ordinary.localTranscript!!.getOrThrow())
            // Reply and photo/model work no longer pause or restrict the decoder.
            engine.playback("The test answer is on the screen")
            val duringReply = question()
            assertEquals(expected, CommandRouter.normalized(duringReply.localTranscript!!.getOrThrow()))
            engine.filming(true)
            val samplesBefore = videoSamples.get()
            val duringVideo = question()
            assertEquals(expected, CommandRouter.normalized(duringVideo.localTranscript!!.getOrThrow()))
            assertTrue(videoSamples.get() > samplesBefore)
            // Replay the known reply through the same real Vosk pipeline.
            engine.playback(ordinary.localTranscript!!.getOrThrow())
            input.feed(ShortArray(16000) + fixture + ShortArray(32000))
            assertNull(withTimeoutOrNull(5000) { clips.receive() })
            // Ending a reply / repeated awake/resume calls must not reset a
            // user utterance that is already being decoded.
            engine.playback("This is another test answer")
            val middle = fixture.size / 2
            val before = input.readSamples.get()
            input.feed(ShortArray(16000) + fixture.copyOfRange(0, middle))
            withTimeout(10_000) { while (input.readSamples.get() < before + 16000 + middle) delay(10) }
            engine.playback(null); engine.setAwake(true); engine.resume()
            input.feed(fixture.copyOfRange(middle, fixture.size) + ShortArray(32000))
            val acrossBoundary = withTimeout(30_000) { clips.receive() }
            assertEquals(expected, CommandRouter.normalized(acrossBoundary.localTranscript!!.getOrThrow()))
            assertEquals(1, opens.get())
            assertTrue(failures.tryReceive().isFailure)
        } finally {
            engine.close(); scope.coroutineContext[Job]!!.cancelAndJoin()
            assertTrue(input.closed.get())
            clips.close(); failures.close()
        }
    }
}
