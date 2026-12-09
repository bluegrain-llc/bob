package com.bluegrain.garageaid

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.Surface
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class MediaLifecycleDeviceTest {
    private fun isolated(block: (Context, GarageAidPreferences) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "media-regression-${UUID.randomUUID()}"
        val storage = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = storage
        }
        val prefs = GarageAidPreferences(wrapped).apply { saveServer("http://127.0.0.1:9", name) }
        val owners = mutableSetOf(prefs.accountKey.take(24))
        try { block(wrapped, prefs) }
        finally {
            owners += prefs.accountKey.take(24)
            owners.forEach { owner ->
                File(context.filesDir, "library/$owner").deleteRecursively()
                context.deleteDatabase("library-$owner.db")
            }
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun recoveryCannotRemoveAnInFlightPhotoSave() = isolated { context, prefs ->
        LocalLibrary(context, prefs).use { library ->
            val entered = CountDownLatch(1); val released = CountDownLatch(1)
            val bytes = byteArrayOf(1, 2, 3)
            val frame = VisualFrame(bytes, "2026-12-09T00:00:00Z", "camera:0", 1, 1)
            val task = FutureTask {
                library.savePhoto(frame, null) { file, content ->
                    entered.countDown()
                    check(released.await(5, TimeUnit.SECONDS)) { "Test did not release photo writer" }
                    file.writeBytes(content)
                }
            }
            val writer = Thread(task).apply { start() }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val pending = library.index.unfinished().single()
                LocalLibrary(context, prefs).use { it.recover() }
                assertTrue(File(pending.path).parentFile!!.exists())
                assertEquals("processing", library.index.unfinished().single().status)
                released.countDown()
                val ready = task.get(5, TimeUnit.SECONDS)
                assertArrayEquals(bytes, File(ready.path).readBytes())
                assertNotNull(library.index.media(ready.id))
                // A failure must relinquish the same guard, allowing later recovery.
                assertTrue(runCatching { library.savePhoto(frame, null) { _, _ -> throw IOException("disk full") } }.isFailure)
                val failed = library.index.unfinished().single()
                library.recover()
                assertFalse(File(library.root, failed.id).exists())
            } finally { released.countDown(); writer.join(5000); assertFalse(writer.isAlive) }
        }
    }

    @Test fun readyPublicationFailureRollsBackCopiedFileAndProcessingRow() = isolated { context, prefs ->
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "garageaid-rollback-${UUID.randomUUID()}.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            resolver.openOutputStream(uri)!!.use { it.write("diagnostic notes".toByteArray()) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            LocalLibrary(context, prefs).use { library ->
                val session = library.newSession()
                context.openOrCreateDatabase("library-${library.owner}.db", Context.MODE_PRIVATE, null).use { database ->
                    database.execSQL("CREATE TRIGGER fail_ready_insert BEFORE INSERT ON media WHEN NEW.status='ready' BEGIN SELECT RAISE(ABORT, 'ready publication failed'); END")
                    database.execSQL("CREATE TRIGGER fail_ready_update BEFORE UPDATE ON media WHEN NEW.status='ready' BEGIN SELECT RAISE(ABORT, 'ready publication failed'); END")
                    try {
                        val failed = runBlocking { runCatching { withTimeout(5000) { FileAttachments.import(context, library, listOf(uri), session.id) } } }
                        assertTrue(failed.isFailure)
                        assertTrue(library.index.media().isEmpty())
                        assertTrue(library.index.unfinished().isEmpty())
                        assertTrue(library.root.listFiles().orEmpty().isEmpty())
                    } finally {
                        database.execSQL("DROP TRIGGER fail_ready_insert")
                        database.execSQL("DROP TRIGGER fail_ready_update")
                    }
                }
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun importLibraryAndOwnDocumentLookupKeepTheCapturedAccount() = isolated { context, prefs ->
        val captured = prefs.accountKey
        val owner = captured.take(24)
        // Simulate a server-settings save after the picker callback's initial check.
        prefs.saveServer("http://127.0.0.1:10", "changed-${UUID.randomUUID()}")
        LocalLibrary(context, prefs, captured).use { library ->
            assertEquals(captured, library.accountKey)
            assertEquals(owner, library.root.name)
            val session = library.newSession()
            val item = LibraryDatabase.Media().apply {
                id = UUID.randomUUID().toString(); status = "ready"; path = File(library.root, "$id/photo.jpg").absolutePath
            }
            File(item.path).apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
            library.index.save(item)
            val uri = DocumentsContract.buildDocumentUri(LibraryDocumentsProvider.AUTHORITY, "$owner:${item.id}")
            val result = runBlocking { withTimeout(5000) { FileAttachments.import(context, library, listOf(uri), session.id) } }
            assertEquals(item.id, result.single().id)
            assertEquals(item.id, library.staged().single().id)
            LocalLibrary(context, prefs).use { changed ->
                assertNotEquals(library.root, changed.root)
                assertTrue(changed.index.sessions().isEmpty())
                assertTrue(changed.index.media().isEmpty())
            }
        }
    }

    @Test fun failedEncoderStartupReleasesItsInputSurfaceOnAbort() = isolated { context, prefs -> runBlocking {
        LocalLibrary(context, prefs).use { library ->
            val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val recorder = VideoRecorder(context, owner, library, "camera:0", null, scope, 15, 32) {}
            val directory = VideoRecorder::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(recorder) as File
            library.beginWrite(directory.name)
            File(directory, "microphone.pcm").mkdir()
            try {
                assertTrue(runCatching { recorder.prepareEncoder(320, 240) }.exceptionOrNull() is IOException)
                val surface = VideoRecorder::class.java.getDeclaredField("inputSurface").apply { isAccessible = true }.get(recorder) as Surface
                assertTrue(surface.isValid)
                recorder.abort()
                assertFalse(surface.isValid)
            } finally { recorder.abort(); scope.cancel() }
        }
    } }

    @Test fun handedOffPhoneSurfaceWaitsForItsResultAfterFinishOrAbort() = isolated { context, prefs -> runBlocking {
        for (finish in listOf(false, true)) {
            LocalLibrary(context, prefs).use { library ->
                val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
                val recorder = VideoRecorder(context, owner, library, "camera:0", null, scope, 15, 32) {}
                val texture = SurfaceTexture(false)
                var releases = 0
                val surface = object : Surface(texture) {
                    override fun release() { releases++; super.release() }
                }
                val directory = VideoRecorder::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(recorder) as File
                library.beginWrite(directory.name)
                VideoRecorder::class.java.getDeclaredField("inputSurface").apply { isAccessible = true }.set(recorder, surface)
                var result: (() -> Unit)? = null
                try {
                    recorder.provideInputSurface(surface) { result = it }
                    assertNotNull(result)
                    if (finish) assertTrue(runCatching { recorder.finish() }.isFailure) else recorder.abort()
                    assertEquals(0, releases)
                    assertTrue(surface.isValid)
                    result!!()
                    assertEquals(1, releases)
                    assertFalse(surface.isValid)
                    result!!()
                    recorder.abort()
                    assertEquals(1, releases)
                } finally {
                    try { recorder.abort() }
                    finally { result?.invoke(); surface.release(); texture.release(); scope.cancel() }
                }
            }
        }
    } }

    @Test fun rejectedPhoneSurfaceRemainsOwnedUntilFinishOrAbort() = isolated { context, prefs -> runBlocking {
        for (finish in listOf(false, true)) {
            LocalLibrary(context, prefs).use { library ->
                val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
                val recorder = VideoRecorder(context, owner, library, "camera:0", null, scope, 15, 32) {}
                val texture = SurfaceTexture(false)
                val surface = Surface(texture)
                val directory = VideoRecorder::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(recorder) as File
                library.beginWrite(directory.name)
                VideoRecorder::class.java.getDeclaredField("inputSurface").apply { isAccessible = true }.set(recorder, surface)
                try {
                    assertTrue(runCatching { recorder.provideInputSurface(surface) { throw IOException("handoff rejected") } }.exceptionOrNull() is IOException)
                    assertTrue(surface.isValid)
                    if (finish) assertTrue(runCatching { recorder.finish() }.isFailure) else recorder.abort()
                    assertFalse(surface.isValid)
                } finally {
                    try { recorder.abort() }
                    finally { surface.release(); texture.release(); scope.cancel() }
                }
            }
        }
    } }

    @Test fun failedMuxerCreationReleasesTheAacEncoder() = isolated { context, prefs ->
        LocalLibrary(context, prefs).use { library ->
            val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val recorder = VideoRecorder(context, owner, library, "camera:0", null, scope, 15, 32) {}
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                assertTrue(runCatching { recorder.encodeAudio(library.root, encoder) }.isFailure)
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, 64000)
                    setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }
                assertTrue(runCatching { encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }.exceptionOrNull() is IllegalStateException)
            } finally { runCatching { encoder.release() }; scope.cancel() }
        }
    }

    @Test fun coldLaunchHonorsPersistedStopWithoutAProcessRuntimeFlag() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidMediaE2E") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        var scenario: ActivityScenario<MainActivity>? = null
        var fixtureAccount: String? = null
        try {
            assertFalse("Stop the helper before running the fixture", runtime.running)
            val prefs = GarageAidPreferences(context)
            prefs.saveServer("http://127.0.0.1:9", "stopped-launch-${UUID.randomUUID()}")
            fixtureAccount = prefs.accountKey.take(24)
            prefs.source = "camera:0"; prefs.helperName = AssistantName.DEFAULT; prefs.finishSetup(); prefs.wanted = false
            GarageAidRuntime.state.value = GarageAidState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertFalse(GarageAidPreferences(context).wanted)
            assertFalse(GarageAidRuntime.state.value.running)
        } finally {
            try { scenario?.close() }
            finally {
                try {
                    if (fixtureAccount != null) {
                        context.stopService(android.content.Intent(context, GarageAidService::class.java))
                        try { runBlocking { withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(50) } } }
                        finally {
                            File(context.filesDir, "library/$fixtureAccount").deleteRecursively()
                            context.deleteDatabase("library-$fixtureAccount.db")
                        }
                    }
                } finally {
                    val editor = storage.edit().clear()
                    original.forEach { (key, value) -> when (value) {
                        is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
                        is Float -> editor.putFloat(key, value); is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    } }
                    val restored = editor.commit(); GarageAidRuntime.state.value = runtime
                    assertTrue(restored)
                }
            }
        }
    }
}
