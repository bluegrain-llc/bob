package com.bluegrain.garageaid

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Read only the selected image locally; decoding applies its orientation and bounds memory use. */
internal suspend fun recognizeVinPhoto(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(maxOf(1, (maxOf(info.size.width, info.size.height) + 2559) / 2560))
    }
    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    var submitted = false
    try {
        val task = recognizer.process(InputImage.fromBitmap(bitmap, 0))
        // ML Kit owns its input until completion, even if the user leaves or the timeout expires.
        task.addOnCompleteListener { bitmap.recycle(); recognizer.close() }
        submitted = true
        val result = withTimeout(15_000) {
            suspendCancellableCoroutine<Text> { continuation ->
                task.addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                    .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            }
        }
        val candidates = VinText.candidates(result.textBlocks.flatMap { it.lines }.map { it.text })
        check(candidates.size <= 1) { "More than one VIN found. Choose a photo showing only one VIN." }
        candidates.singleOrNull()?.takeIf(VinText::valid)
            ?: error("No clear VIN found. Choose a closer photo with all 17 characters, or enter it manually.")
    } finally {
        if (!submitted) { bitmap.recycle(); recognizer.close() }
    }
}
