package com.bluegrain.garageaid

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun cacheCleanupLeavesActiveFilesAndSavedWorkAlone() {
        val directory = temporary.newFolder("cache")
        val saved = temporary.newFile("saved-video").apply { writeText("saved") }
        val parked = directory.resolve("old").apply { mkdir() }.resolve("temp.txt").apply { writeText("old") }
        val link = Files.createSymbolicLink(directory.resolve("link").toPath(), saved.toPath())
        val active = AppCache.createTemporaryFile(directory, "active-", ".tmp").apply { writeText("working") }
        try {
            assertEquals(10L, AppCache.bytes(directory))
            assertFalse(AppCache.clear(directory))
            assertFalse(parked.exists())
            assertFalse(Files.isSymbolicLink(link))
            assertEquals("saved", saved.readText())
            assertEquals("working", active.readText())
            assertEquals(7L, AppCache.bytes(directory))
        } finally {
            AppCache.release(active)
        }
        assertTrue(AppCache.clear(directory))
        assertTrue(directory.isDirectory)
        assertEquals(0L, AppCache.bytes(directory))
    }

    @Test fun unknownOrInconsistentCategoriesDoNotInventRemainingUsage() {
        assertEquals(40L, AppStorageUsage(100, 20, 30, 10).other)
        assertNull(AppStorageUsage(100, null, 30, 10).other)
        assertNull(AppStorageUsage(5, 20, 30, 10).other)
        assertNull(AppStorageUsage(null, 20, 30, 10).other)
    }

    @Test fun recordingDeficitRoundsUpAndUnknownSpaceRemainsUnknown() {
        val required = RecordingSpace.required(120, 200)
        assertTrue(RecordingSpace(null, required).storageProblem()!!.contains("Can’t verify"))
        assertTrue(RecordingSpace(required - 1, required).storageProblem()!!.contains("at least 1 MiB"))
        assertNull(RecordingSpace(required, required).storageProblem())
    }
}
