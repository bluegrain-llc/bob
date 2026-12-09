package com.bluegrain.garageaid

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VinOcrDeviceTest {
    @Test fun bundledOcrRecognizesSyntheticVinAndQualityHintsStayHonest() {
        val image = Bitmap.createBitmap(1100, 180, Bitmap.Config.ARGB_8888)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            canvas.drawText("1M8GDM9AXKP042788", 30f, 125f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 82f; typeface = Typeface.MONOSPACE })
            assertNull(imageQuality(image))
            val result = Tasks.await(recognizer.process(InputImage.fromBitmap(image, 0)), 15, TimeUnit.SECONDS)
            assertTrue(VinText.candidates(result.textBlocks.flatMap { it.lines }.map { it.text }).contains("1M8GDM9AXKP042788"))
            val tiny = Bitmap.createScaledBitmap(image, 20, 3, true)
            val blurred = Bitmap.createScaledBitmap(tiny, image.width, image.height, true)
            try { assertNotNull(imageQuality(blurred)) } finally { tiny.recycle(); blurred.recycle() }
            canvas.drawColor(Color.WHITE)
            canvas.drawText("1M8GDM9AXKP04", 30f, 125f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 82f; typeface = Typeface.MONOSPACE })
            val partial = Tasks.await(recognizer.process(InputImage.fromBitmap(image, 0)), 15, TimeUnit.SECONDS)
            assertTrue(VinText.candidates(partial.textBlocks.flatMap { it.lines }.map { it.text }).isEmpty())
            canvas.drawColor(Color.BLACK); assertTrue(imageQuality(image)!!.contains("dark"))
            canvas.drawColor(Color.WHITE); assertTrue(imageQuality(image)!!.contains("glare"))
            canvas.drawColor(Color.GRAY); assertTrue(imageQuality(image)!!.contains("detail"))
        } finally { recognizer.close(); image.recycle() }
    }
}
