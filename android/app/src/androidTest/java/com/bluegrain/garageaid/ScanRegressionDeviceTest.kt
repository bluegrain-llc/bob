package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

class ScanRegressionDeviceTest {
    private fun isolated(block: (Context, GarageAidPreferences) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "scan-regression-${UUID.randomUUID()}"
        val storage = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = storage
        }
        val prefs = GarageAidPreferences(wrapped).apply { saveServer("http://127.0.0.1:9", name) }
        val owner = prefs.accountKey.take(24)
        try { block(wrapped, prefs) } finally {
            File(context.filesDir, "library/$owner").deleteRecursively()
            context.deleteDatabase("library-$owner.db")
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun recoveryPreservesLiveFinalizationAndCleansReadyIntermediates() = isolated { context, prefs ->
        LocalLibrary(context, prefs).use { library ->
            val id = UUID.randomUUID().toString()
            val dir = library.beginRecording(id)
            val item = LibraryDatabase.Media().apply { this.id = id; type = "video"; path = File(dir, "clean.mp4").absolutePath }
            library.index.save(item)
            File(dir, "microphone.pcm").writeText("unmuted intermediate")
            File(item.path).writeText("clean video")
            try {
                LocalLibrary(context, prefs).use { restarted -> restarted.recover() }
                assertTrue(File(item.path).isFile)
                assertTrue(File(dir, "microphone.pcm").isFile)
                item.status = "ready"; library.index.save(item)
            } finally { library.endRecording(id) }
            library.recover()
            assertFalse(File(dir, "microphone.pcm").exists())
            assertTrue(File(item.path).isFile)
            assertEquals("ready", library.index.media(id)?.status)
        }
    }

    @Test fun connectionSnapshotsNeverMixCredentialsAcrossAccounts() = isolated { _, prefs ->
        prefs.saveServer("https://a.example", "token-a")
        val original = prefs.connection
        val done = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val reader = Thread {
            while (!done.get()) {
                val connection = prefs.connection
                if (connection !in setOf(ServerConnection("https://a.example", "token-a"), ServerConnection("https://b.example", "token-b"))) failed.set(true)
            }
        }
        reader.start()
        try { repeat(100) { prefs.saveServer("https://b.example", "token-b"); prefs.saveServer("https://a.example", "token-a") } }
        finally { done.set(true); reader.join(5000) }
        assertFalse(reader.isAlive)
        assertFalse(failed.get())
        assertEquals(ServerConnection("https://a.example", "token-a"), original)
    }

    @Test fun repeatedStagingEnforcesCombinedLimitAndHistoryRetainsPhotoLinks() = isolated { context, prefs ->
        LocalLibrary(context, prefs).use { library ->
            val session = library.newSession().id
            val photos = (0..4).map {
                LibraryDatabase.Media().apply { id = UUID.randomUUID().toString(); status = "ready"; library.index.save(this) }
            }
            photos.take(4).forEach { library.stage(listOf(it.id), session, true) }
            assertTrue(runCatching { library.stage(listOf(photos.last().id), session, true) }.isFailure)
            assertEquals(4, library.staged().size)
            library.stage(listOf(photos.first().id), session, false)
            library.stage(listOf(photos.last().id), session, true)
            val message = LibraryDatabase.Message().apply {
                id = UUID.randomUUID().toString(); this.session = session
                attachments = JSONArray(listOf(photos.first().id)).toString()
            }
            library.index.save(message)
            library.mergeMessage(session, JSONObject().put("id", message.id).put("role", "user").put("text", "synced").put("created", 1))
            assertEquals(message.attachments, library.index.message(message.id)?.attachments)
            assertEquals("synced", library.index.message(message.id)?.text)
            assertTrue(library.questionPhotos(session).any { it.id == photos.first().id })
        }
    }

    @Test fun migrationRetainsAccountIdentityWithoutAnExplicitOldServerPreference() = isolated { context, _ ->
        val data = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        data.edit().remove("server").putBoolean("server_migrated:https://new.example", true).commit()
        val before = ServerAddress.accountKey(data, "https://old.example", "token")
        ServerAddress.migrate(data, "https://new.example", setOf("https://old.example"))
        assertEquals("https://new.example", data.getString("server", null))
        assertEquals(before, ServerAddress.accountKey(data, "https://new.example", "token"))
    }

    @Test fun migrationUsesOnlyAnUnambiguousExistingAccountAmongAliases() = isolated { context, _ ->
        val data = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        data.edit().remove("server").commit()
        val aliases = setOf("https://one.example", "https://two.example")
        ServerAddress.migrate(data, "https://new.example", aliases)
        assertFalse(data.contains("server"))
        val before = ServerAddress.accountKey(data, "https://two.example", "token")
        ServerAddress.migrate(data, "https://new.example", aliases) { it == "https://two.example" }
        assertEquals(before, ServerAddress.accountKey(data, "https://new.example", "token"))
    }
}
