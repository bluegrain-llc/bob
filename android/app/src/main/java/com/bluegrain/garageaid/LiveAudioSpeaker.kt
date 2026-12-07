package com.bluegrain.garageaid

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicInteger

/** One turn owns its PCM player. Cancellation stops queued speech immediately. */
internal class LiveAudioSpeaker(context: Context, scope: CoroutineScope) : AutoCloseable {
    private val chunks = Channel<ByteArray>(Channel.UNLIMITED)
    private val queued = AtomicInteger()
    @Volatile private var track: AudioTrack? = null
    @Volatile private var closed = false
    @Volatile private var focusLost = false
    @Volatile private var playbackError: Throwable? = null
    var receivedAudio = false; private set
    private val playback = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) { runCatching {
        val manager = context.getSystemService(AudioManager::class.java)
        check(manager.getStreamVolume(GarageAidSpeechAudio.volumeStream) > 0 && !manager.isStreamMute(GarageAidSpeechAudio.volumeStream)) { "Speech volume is muted. Turn it up using the volume button and repeat your question" }
        val minimum = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "This phone does not support the AI voice service" }
        val output = AudioTrack.Builder()
            .setAudioAttributes(GarageAidSpeechAudio.attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minimum, 9600)).setTransferMode(AudioTrack.MODE_STREAM).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(GarageAidSpeechAudio.attributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    focusLost = true
                    chunks.close(IllegalStateException("Another app interrupted speech playback"))
                    synchronized(this@LiveAudioSpeaker) { track?.let { runCatching { it.pause(); it.flush(); it.stop() } } }
                }
            }, Handler(Looper.getMainLooper())).build()
        try {
            synchronized(this@LiveAudioSpeaker) {
                check(!closed) { "Playback canceled" }
                track = output
                check(output.state == AudioTrack.STATE_INITIALIZED) { "Could not start the AI voice service" }
                check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Another app is using audio" }
                if (Build.VERSION.SDK_INT >= 31) output.setStartThresholdInFrames(1)
                output.play()
            }
            var samples = 0L
            for (chunk in chunks) {
                ensureActive()
                var offset = 0
                while (offset < chunk.size) {
                    ensureActive()
                    val written = output.write(chunk, offset, chunk.size - offset, AudioTrack.WRITE_BLOCKING)
                    check(written > 0) { "Answer playback interrupted" }
                    offset += written
                }
                samples += chunk.size / 2
                queued.addAndGet(-chunk.size)
            }
            // Android 11 cannot lower the streaming start threshold. A short
            // answer must fill it with silence or its PCM may never start.
            if (Build.VERSION.SDK_INT < 31 && samples > 0) {
                val silence = ByteArray(output.bufferSizeInFrames * 2)
                var offset = 0
                while (offset < silence.size) {
                    ensureActive()
                    val written = output.write(silence, offset, silence.size - offset, AudioTrack.WRITE_BLOCKING)
                    check(written > 0) { "Answer playback interrupted" }
                    offset += written
                }
            }
            // write() means queued, not heard. Keep the turn alive until the tail plays.
            withTimeout(125_000) {
                while (output.playbackHeadPosition.toLong() and 0xffffffffL < samples) {
                    ensureActive(); check(!focusLost) { "Another app interrupted speech playback" }; delay(20)
                }
            }
        } finally {
            manager.abandonAudioFocusRequest(focus)
            synchronized(this@LiveAudioSpeaker) { track = null; runCatching { output.stop() }; output.release() }
        }
    }.onFailure { playbackError = it } }
    fun append(pcm: ByteArray) {
        playbackError?.let { throw it }
        check(!playback.isCompleted) { "Answer playback stopped" }
        check(!closed && pcm.isNotEmpty() && pcm.size % 2 == 0) { "Invalid AI service audio" }
        check(queued.addAndGet(pcm.size) <= 5_760_000) { "The AI service answer is too long" }
        playback.start()
        check(chunks.trySend(pcm).isSuccess) { "Answer playback stopped" }
        receivedAudio = true
    }
    suspend fun finish() {
        chunks.close()
        if (receivedAudio) playback.await().getOrThrow() else playback.cancel()
    }
    override fun close(): Unit = synchronized(this) {
        closed = true; chunks.cancel(); playback.cancel()
        track?.let { runCatching { it.pause(); it.flush(); it.stop() } }
        Unit
    }
}
