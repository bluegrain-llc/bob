package com.bluegrain.garageaid

import org.json.JSONArray
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class CameraInventoryTest {
    private val rows = JSONArray("""[{"id":"camera:0","name":"Rear camera (0)","connected":true},{"id":"camera:1","name":"Front camera (1)","connected":true},{"id":"usb:12:34","name":"USB: Workshop camera (12:34)","connected":true},{"id":"usb:56:78","name":"Missing camera","connected":false}]""")
    @Test fun explicitRequestsResolvePhoneAndExactNamedExternalWithoutChangingOtherIntent() {
        for ((request, expected) in listOf("switch to the front camera" to "camera:1", "Sam, use the rear camera!" to "camera:0", "use USB: Workshop camera (12:34)" to "usb:12:34")) {
            assertEquals(expected, CameraInventory.resolveRequest(rows, checkNotNull(CameraInventory.requestedCamera(request, "Sam"))))
        }
        assertNull(CameraInventory.requestedCamera("don't use the front camera", "Sam"))
        assertNull(CameraInventory.resolveRequest(rows, "Missing camera"))
        assertNull(CameraInventory.resolveRequest(rows, "the torque wrench"))
    }
    @Test fun ambiguousPhoneLensRequiresAnExplicitIdentity() {
        rows.put(org.json.JSONObject("""{"id":"camera:2","name":"Rear camera (2)","connected":true}"""))
        assertNull(CameraInventory.resolveRequest(rows, "rear camera"))
        assertEquals("camera:2", CameraInventory.resolveRequest(rows, "camera:2"))
    }
    @Test fun failedInventoryLeavesAnOrdinaryUseQuestionAvailableAndPreservesCancellation() = runBlocking {
        val request = checkNotNull(CameraInventory.requestedCamera("Use the torque wrench", "Sam"))
        assertNull(CameraInventory.resolveRequest(request) { error("Camera provider initialization failed") })
        val job = Job()
        var cancellation: Throwable? = null
        try { withContext(job) { CameraInventory.resolveRequest(request) { job.cancel(); throw CancellationException("stop") } } }
        catch (e: CancellationException) { cancellation = e }
        assertNotNull(cancellation)
    }
    @Test fun wholeSetupContextEnvelopeHonorsExactUtf8Budget() {
        for (answer in listOf("x".repeat(47_960), "🔧\"".repeat(7990), "x".repeat(48_000))) {
            val history = JSONArray().put(org.json.JSONObject().put("answer", answer))
            val context = setupHistoryContext(history.toString())
            assertTrue(context.toString().toByteArray(Charsets.UTF_8).size <= 48_000)
            assertEquals(1, context.getInt("older_messages_omitted") + context.getJSONArray("recent_messages").length())
        }
    }
    @Test fun setupPromptIsBoundedInUtf8WithoutDiscardingLocalHistory() {
        val history = JSONArray()
        repeat(20) { history.put(org.json.JSONObject().put("question", "Why?").put("answer", "🔧\"".repeat(4000))) }
        val original = history.toString()
        val context = setupHistoryContext(original)
        assertTrue(context.toString().toByteArray(Charsets.UTF_8).size <= 48_000)
        assertTrue(context.getInt("older_messages_omitted") > 0)
        assertEquals(20, JSONArray(original).length())
        assertEquals("Why?", context.getJSONArray("recent_messages").getJSONObject(0).getString("question"))
    }
}
