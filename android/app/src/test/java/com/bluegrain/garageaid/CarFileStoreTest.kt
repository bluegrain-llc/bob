package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CarFileStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun store(name: String = "car") = CarFileStore(java.io.File(temporary.root, name))

    @Test fun arbitraryFilesAndNotesSurviveRenameAndReopening() {
        val store = store()
        val bytes = byteArrayOf(0, 127, -128, -1)
        val item = bytes.inputStream().use { store.import("ECU dump.bin", "application/octet-stream", it) }
        store.note(item.id, "Original ECU backup\nKeep this version")
        store.rename(item.id, "before repair.bin")
        val reopened = store()
        assertEquals("before repair.bin", reopened.get(item.id).name)
        assertEquals("Original ECU backup\nKeep this version", reopened.get(item.id).note)
        assertArrayEquals(bytes, reopened.file(item.id).readBytes())
        reopened.note(item.id, "")
        assertEquals("", store.get(item.id).note)
    }

    @Test fun sameNamesAreKeptSeparatelyAndCarsStayIsolated() {
        val store = store()
        val one = "one".byteInputStream().use { store.import("photo.jpg", "image/jpeg", it) }
        val two = "two".byteInputStream().use { store.import("photo.jpg", "image/jpeg", it) }
        assertEquals("photo.jpg", one.name)
        assertEquals("photo (2).jpg", two.name)
        store.note(one.id, "First photo")
        assertEquals("", store.get(two.id).note)
        assertTrue(store("another-car").all().isEmpty())
        store.delete(one.id)
        assertEquals(listOf(two), store.all())
        assertEquals("two", store.file(two.id).readText())
    }

    @Test fun nativeFoldersCanContainFilesAndAreDeletedRecursively() {
        val store = store()
        val folder = store.create("Invoices", "vnd.android.document/directory")
        val file = store.create("invoice.pdf", "application/pdf", folder.id)
        store.file(file.id).writeText("fixture")
        store.note(file.id, "Paid")
        assertEquals(listOf(folder), store.children(null))
        assertEquals(listOf(file.copy(note = "Paid")), store.children(folder.id))
        store.delete(folder.id)
        assertTrue(store.all().isEmpty())
    }

    @Test fun interruptedImportsDoNotExposePartialFilesOrDamageExistingOnes() {
        val store = store()
        val saved = store.create("existing.txt", "text/plain")
        val input = object : java.io.InputStream() { override fun read(): Int = throw java.io.IOException("Interrupted") }
        try { store.import("broken.dat", "application/octet-stream", input); fail("Should fail") } catch (_: java.io.IOException) { }
        assertEquals(listOf(saved), store.all())
        assertEquals(1, java.io.File(temporary.root, "car/content").listFiles()!!.size)
    }

    @Test fun unsafeNamesAndInvalidIdsCannotEscapeTheCarFolder() {
        val store = store()
        for (name in listOf("../outside", "..", "/absolute", "folder\\file", "bad\nname")) {
            try { store.create(name, "text/plain"); fail("Accepted $name") } catch (_: IllegalArgumentException) { }
        }
        try { store.get("../outside"); fail("Accepted unsafe ID") } catch (_: IllegalArgumentException) { }
        assertTrue(store.all().isEmpty())
    }
}
