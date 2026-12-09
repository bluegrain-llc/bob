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
import com.herohan.uvcapp.LeasedUsbCameraHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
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
    @Test fun sharedVinDictationWorksWhenSpeakerMissingWhileMicrophoneIsAlive() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        val previous = GarageAidRuntime.state.value
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val engine = VoiceEngine(context, scope, {}, {}, { errors.add(it) })
        try {
            engine.start()
            assertTrue(VinDictation.sharedMicrophoneAvailable)
            GarageAidRuntime.state.value = previous.copy(running = true, textOnly = false, voiceMissing = true, voiceFallback = true)
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            var receivedAudio = false
            val result = kotlinx.coroutines.withTimeout(15_000) {
                VinDictation.listen(context, stop) { receivedAudio = true; stop.set(true) }
            }
            assertEquals("", result)
            assertTrue("Dictation must consume PCM from the existing microphone", receivedAudio)
            assertTrue(VinDictation.sharedMicrophoneAvailable)
            assertTrue(errors.toString(), errors.isEmpty())
        } finally {
            engine.close()
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.withTimeout(5000) { while (VinDictation.sharedMicrophoneAvailable) kotlinx.coroutines.delay(50) }
                }
            } finally {
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                GarageAidRuntime.state.value = previous
            }
        }
    }

    @Test fun successfulStandaloneFinishDoesNotTreatStoppedReadAsFailure() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val entered = java.util.concurrent.CountDownLatch(1)
        val released = java.util.concurrent.CountDownLatch(1)
        val exited = java.util.concurrent.CountDownLatch(1)
        var closed = false
        val microphone = object : VoiceMicrophone {
            override fun start() = Unit
            override fun read(buffer: ShortArray): Int {
                entered.countDown()
                try { check(released.await(15, TimeUnit.SECONDS)); return -1 } finally { exited.countDown() }
            }
            override fun timestamp(): Pair<Long, Long>? = null
            override fun stop() { released.countDown(); check(exited.await(5, TimeUnit.SECONDS)) }
            override fun close() { closed = true; released.countDown() }
        }
        try {
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val listening = async(kotlinx.coroutines.Dispatchers.Default) {
                VinDictation.listen(context, stop, microphoneFactory = { microphone }) { }
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { assertTrue(entered.await(5, TimeUnit.SECONDS)) }
            stop.set(true)
            val result = kotlinx.coroutines.withTimeout(15_000) { listening.await() }
            assertEquals("", result)
            assertTrue(closed)
        } finally { released.countDown(); microphone.close() }
    }

    @Test fun recognitionUsesTheGuidedCropForPortraitAndLandscapeFrames() {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            for ((width, height) in listOf(720 to 1280, 1280 to 720)) {
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                var crop: Bitmap? = null
                try {
                    val region = VinCrop.region(width, height)
                    val canvas = Canvas(image); canvas.drawColor(Color.WHITE)
                    canvas.drawText("1M8GDM9AXKP042788", region.left + 8f, region.top + 85f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 48f; typeface = Typeface.MONOSPACE })
                    crop = Bitmap.createBitmap(image, region.left, region.top, region.width, region.height)
                    val result = Tasks.await(recognizer.process(InputImage.fromBitmap(crop, 0)), 15, TimeUnit.SECONDS)
                    assertTrue(VinText.candidates(result.textBlocks.flatMap { it.lines }.map { it.text }).contains("1M8GDM9AXKP042788"))
                } finally { crop?.recycle(); image.recycle() }
            }
        } finally { recognizer.close() }
    }

    @Test fun usbLeaseRemainsHeldUntilTheQueuedConnectionReleaseCompletes() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        com.serenegiant.utils.UVCUtils.init(context.applicationContext)
        val release = CameraAccess.acquire()
        var helper: LeasedUsbCameraHelper? = null
        val entered = java.util.concurrent.CountDownLatch(1)
        val unblock = java.util.concurrent.CountDownLatch(1)
        val released = kotlinx.coroutines.CompletableDeferred<Unit>()
        val nextReady = kotlinx.coroutines.CompletableDeferred<Unit>()
        var handoff: kotlinx.coroutines.Job? = null
        try {
            helper = LeasedUsbCameraHelper(release::beginClosing) { release(); released.complete(Unit) }
            // Pin the real helper queue before its asynchronous release operation.
            val field = com.herohan.uvcapp.CameraHelper::class.java.getDeclaredField("mAsyncHandler").apply { isAccessible = true }
            val handler = field.get(helper) as android.os.Handler
            handler.post { entered.countDown(); check(unblock.await(15, TimeUnit.SECONDS)) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            helper.release()
            handoff = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                val next = CameraAccess.acquireWhenReady()
                try { nextReady.complete(Unit); kotlinx.coroutines.awaitCancellation() } finally { next() }
            }
            assertFalse("A sequential opener must wait for native teardown", nextReady.isCompleted)
            try { CameraAccess.acquire().also { it() }; fail("Queued native release must retain ownership") }
            catch (error: IllegalStateException) { assertTrue(error.message!!.contains("camera is in use")) }
            unblock.countDown()
            kotlinx.coroutines.withTimeout(5000) { nextReady.await() }
        } finally {
            unblock.countDown()
            try {
                if (helper == null) release() else {
                    helper.release()
                    kotlinx.coroutines.withTimeout(5000) { released.await() }
                }
            } finally { handoff?.cancel(); handoff?.join() }
        }
    }

    @Test fun finishConsumesPcmAcceptedBeforeStop() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val unblock = java.util.concurrent.CountDownLatch(1)
        var consumed = 0
        val input = object : VoiceMicrophone {
            override fun start() {
                repeat(3) { assertTrue(VinDictation.offer(ShortArray(1600), 1600)) }
                stop.set(true)
            }
            override fun read(buffer: ShortArray): Int { check(unblock.await(15, TimeUnit.SECONDS)); return -1 }
            override fun timestamp(): Pair<Long, Long>? = null
            override fun stop() { unblock.countDown() }
            override fun close() { unblock.countDown() }
        }
        try {
            kotlinx.coroutines.withTimeout(15_000) { VinDictation.listen(context, stop, microphoneFactory = { input }) { consumed++ } }
            assertEquals("Finish must recognize all accepted PCM before finalizing", 3, consumed)
        } finally { input.close() }
    }

}
