package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class AttachmentBudgetTest {
    @Test fun mixedDocumentsReserveTheirPagesBeforeSamplingVideo() {
        assertEquals(4, videoAttachmentFrameLimit(0, 8, 1))
        assertEquals(2, videoAttachmentFrameLimit(0, 10, 1))
        assertEquals(1, videoAttachmentFrameLimit(1, 10, 1))
        assertEquals(3, videoAttachmentFrameLimit(0, 5, 2))
        assertEquals(12, videoAttachmentFrameLimit(0, 12, 0))
    }
    @Test fun excessivePagesAreALocalAttachmentError() {
        for ((photos, pages, videos) in listOf(Triple(0, 14, 0), Triple(1, 12, 0), Triple(0, 12, 1))) {
            val error = runCatching { videoAttachmentFrameLimit(photos, pages, videos) }.exceptionOrNull()
            assertTrue(error is AttachmentPreparationException)
            assertEquals("Send fewer files (12 images/pages total)", error?.message)
        }
    }
}
