package com.bluegrain.garageaid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.*
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant

/** Used by explicit Send and model photo tools; processing files cannot be attached. */
object MediaAttachments {
    suspend fun prepare(context: Context, item: LibraryDatabase.Media, prefs: GarageAidPreferences, backend: BackendClient, frameLimit: Int = 12): JSONObject = withContext(Dispatchers.IO) {
        check(item.status == "ready") { "The file has not been cleaned yet and cannot be sent" }
        if (item.type == "document") return@withContext FileAttachments.prepare(item, frameLimit)
        val frames = JSONArray(); var width = item.width; var height = item.height
        if (item.type == "photo") {
            var jpeg = File(item.path).readBytes()
            // Keep the original in the library. Only the model-bound camera
            // copy is smaller; screen captures retain text/detail resolution.
            if (supportsVideo(item.source) || item.source.startsWith("headset:") || item.source == "file:picker") {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1920 || bounds.outHeight / sample > 1920) sample *= 2
                val decoded = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })) { "Could not read the photo" }
                val bitmap = if (item.source == "file:picker") orientImage(decoded, item.path) else decoded
                val scaled = bitmap.fit(960)
                try {
                    val compressed = ByteArrayOutputStream().use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 75, out); out.toByteArray() }
                    if (compressed.size < jpeg.size || item.source == "file:picker") {
                        jpeg = compressed; width = scaled.width; height = scaled.height
                    }
                } finally { if (scaled !== bitmap) scaled.recycle(); bitmap.recycle() }
            }
            frames.put(JSONObject().put("timestamp_ms", 0).put("jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP)))
        } else {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(item.path)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: item.durationMs
                val sampleTimes = videoSampleTimes(item.path)
                check(sampleTimes.isNotEmpty()) { "The video has no frames" }
                val selectedTimes = (0 until frameLimit).map { index ->
                    val target = if (duration <= 1) 0 else index * (duration - 1) * 1000 / maxOf(1, frameLimit - 1)
                    sampleTimes.minBy { kotlin.math.abs(it - target) }
                }.distinct()
                for (timeUs in selectedTimes) {
                    val bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)?.fit() ?: error("Could not extract a video frame")
                    width = bitmap.width; height = bitmap.height
                    val out = ByteArrayOutputStream(); bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                    frames.put(JSONObject().put("timestamp_ms", timeUs / 1000).put("jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)))
                    bitmap.recycle()
                }
            } finally { retriever.release() }
        }
        val transcript = if (item.type == "video" && item.source == "file:picker") "Imported video: audio has not been transcribed." else if (item.type == "video") {
            val pcm = decodeAudio(item.path)
            val chunks = (pcm.indices step (20 * 32000)).map { offset -> pcm.copyOfRange(offset, minOf(offset + 20 * 32000, pcm.size)).let { if (it.size < 3200) it.copyOf(3200) else it } }
            when (prefs.transcriptionEngine) {
                TranscriptionEngine.VOSK -> Model(VoiceEngine.unpackModel(context)).use { model -> chunks.map { runCatching { transcribePcm(model, it) }.getOrElse { error -> if (error.message?.startsWith("Could not hear") == true) "" else throw error } }.joinToString(" ") }
                TranscriptionEngine.ANDROID -> chunks.map { AndroidSpeechTranscriber.transcribe(context, wav(it), allowEmpty = true) }.joinToString(" ")
                TranscriptionEngine.OPENAI -> chunks.map { backend.transcribe(wav(it)) }.joinToString(" ")
            }
        } else ""
        JSONObject().put("id", item.id).put("kind", item.type).put("source", JSONObject().put("source_id", item.source).put("captured_at", Instant.ofEpochMilli(item.created).toString()).put("width", width).put("height", height)).put("frames", frames).put("transcript", transcript)
    }
    private fun orientImage(bitmap: Bitmap, path: String): Bitmap {
        val orientation = runCatching { android.media.ExifInterface(path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        val matrix = android.graphics.Matrix().apply {
            when (orientation) {
                2 -> setScale(-1f, 1f)
                3 -> setRotate(180f)
                4 -> setScale(1f, -1f)
                5 -> { setRotate(90f); postScale(-1f, 1f) }
                6 -> setRotate(90f)
                7 -> { setRotate(270f); postScale(-1f, 1f) }
                8 -> setRotate(270f)
            }
        }
        if (matrix.isIdentity) return bitmap
        return try { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true) }
        finally { bitmap.recycle() }
    }
    private fun videoSampleTimes(path: String): List<Long> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: error("The file has no video")
            extractor.selectTrack(track)
            val result = mutableListOf<Long>()
            while (extractor.sampleTime >= 0) {
                result.add(extractor.sampleTime)
                check(result.size <= 40_000) { "Too many frames" }
                extractor.advance()
            }
            return result
        } finally { extractor.release() }
    }
    internal fun decodeAudio(path: String): ByteArray {
        val extractor = MediaExtractor(); var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: error("The video has no audio")
            extractor.selectTrack(track); val format = extractor.getTrackFormat(track)
            check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 16000 && format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!); codec = decoder
            decoder.configure(format, null, null, 0); decoder.start()
            val out = ByteArrayOutputStream(); val info = MediaCodec.BufferInfo(); var inputEnded = false; var ended = false
            while (!ended) {
                if (!inputEnded) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index)!!; buffer.clear(); val read = extractor.readSampleData(buffer, 0)
                        if (read < 0) { decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnded = true }
                        else { decoder.queueInputBuffer(index, 0, read, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index >= 0) {
                    val buffer = decoder.getOutputBuffer(index)!!; buffer.position(info.offset); buffer.limit(info.offset + info.size)
                    val bytes = ByteArray(info.size); buffer.get(bytes); out.write(bytes)
                    check(out.size() <= 122 * 32000) { "The video exceeds two minutes" }
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0; decoder.releaseOutputBuffer(index, false)
                }
            }
            return out.toByteArray()
        } finally { runCatching { codec?.stop() }; codec?.release(); extractor.release() }
    }
}
