package com.bluegrain.garageaid

import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import androidx.core.content.ContextCompat

/** One input supplies recognition and video; tests can supply recorded PCM. */
internal interface VoiceMicrophone : AutoCloseable {
    fun start()
    fun read(buffer: ShortArray): Int
    fun timestamp(): Pair<Long, Long>?
    fun stop()
}

internal class AndroidVoiceMicrophone(context: Context, onSilenced: () -> Unit) : VoiceMicrophone {
    private val echoAvailable = AcousticEchoCanceler.isAvailable()
    private lateinit var input: AudioRecord
    companion object { private val occupied = java.util.concurrent.atomic.AtomicBoolean(false) }
    private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var closed = false
    private val timestamp = AudioTimestamp()
    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            if (!closed && configs.orEmpty().any { it.clientAudioSessionId == input.audioSessionId && it.isClientSilenced }) onSilenced()
        }
    }
    init {
        check(occupied.compareAndSet(false, true)) { "The microphone is already in use by GarageAid" }
        try {
            check(ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Allow microphone access" }
            val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0) { "The microphone does not support 16 kHz recording" }
            input = AudioRecord.Builder()
                .setAudioSource(if (echoAvailable) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum * 2, 64000)).build()
            check(input.state == AudioRecord.STATE_INITIALIZED) { "Could not open the microphone" }
            echoCanceler = if (echoAvailable) runCatching { AcousticEchoCanceler.create(input.audioSessionId) }.getOrNull() else null
            runCatching { echoCanceler?.enabled = true }
            input.registerAudioRecordingCallback(ContextCompat.getMainExecutor(context), callback)
            GarageAidRuntime.voiceDiagnostics?.invoke("echo_cancellation: available=$echoAvailable; enabled=${echoCanceler?.enabled == true}")
        } catch (e: Exception) { close(); throw e }
    }
    override fun start() {
        input.startRecording()
        check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "The microphone is in use by another app" }
    }
    override fun read(buffer: ShortArray) = input.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
    override fun timestamp() = if (input.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS)
        timestamp.framePosition to timestamp.nanoTime else null
    override fun stop() { runCatching { input.stop() } }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        try {
            if (::input.isInitialized) { runCatching { input.unregisterAudioRecordingCallback(callback) }; stop(); input.release() }
        } finally { runCatching { echoCanceler?.release() }; echoCanceler = null; occupied.set(false) }
    }
}
