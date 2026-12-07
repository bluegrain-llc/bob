package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PhotoReuseDeviceTest {
    @Test fun onlyReadyPhotosInThisDialogOrExplicitlyAttachedAreReadable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "photo-reuse-${UUID.randomUUID()}"
        val storage = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = storage
        }
        val prefs = GarageAidPreferences(wrapped).apply { token = name; serverUrl = "http://127.0.0.1:9" }
        val database = "library-${prefs.accountKey.take(24)}.db"
        val library = LocalLibrary(wrapped, prefs)
        try {
            val current = library.newSession().id
            val other = library.newSession().id
            fun photo(session: String?, status: String = "ready", kind: String = "photo") = LibraryDatabase.Media().apply {
                id = UUID.randomUUID().toString(); this.session = session; this.status = status; type = kind
                library.index.save(this)
            }
            val own = photo(current)
            val attached = photo(other)
            val staged = photo(other).apply { this.staged = true; stagedSession = current; library.index.save(this) }
            photo(other).apply { this.staged = true; stagedSession = other; library.index.save(this) }
            photo(current, "failed")
            photo(current, kind = "video")
            photo(null)
            library.index.save(LibraryDatabase.Message().apply {
                id = UUID.randomUUID().toString(); session = current
                attachments = JSONArray(listOf(attached.id)).toString()
            })
            assertEquals(setOf(own.id, attached.id, staged.id), library.questionPhotos(current).map { it.id }.toSet())
            assertTrue(library.questionPhotos(null).isEmpty())
            assertTrue(library.questionPhotos(library.newSession().id).isEmpty())
        } finally {
            library.close(); library.root.deleteRecursively(); context.deleteDatabase(database)
            context.deleteSharedPreferences(name)
        }
    }
}
