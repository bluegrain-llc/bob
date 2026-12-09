package com.bluegrain.garageaid

import okhttp3.MediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class BackendResponseTest {
    @Test fun acceptsExactLimitButRejectsKnownAndChunkedOversizeBeforeDecoding() {
        "{}".toResponseBody().use { assertEquals("{}", boundedResponse(it, 2)) }
        "123".toResponseBody().use { assertTrue(runCatching { boundedResponse(it, 2) }.isFailure) }
        val unknown = object : ResponseBody() {
            private val input = Buffer().writeUtf8("123456789")
            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source() = input
        }
        unknown.use { assertTrue(runCatching { boundedResponse(it, 8) }.isFailure) }
    }
    @Test fun chunkedResponseUnderLimitIsPreservedExactly() {
        val unknown = object : ResponseBody() {
            private val input = Buffer().writeUtf8("-0.5 V")
            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source() = input
        }
        unknown.use { assertEquals("-0.5 V", boundedResponse(it, 6)) }
    }
}
