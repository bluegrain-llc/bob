package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PublicBackendDeviceTest {
    @Test fun authenticatedHttpsPoolCanCloseOnMainThread() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidPublicBackend") == "true")
        val prefs = GarageAidPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(prefs.serverUrl.startsWith("https://"))
        val client = BackendClient(prefs)
        try {
            // Leave a real HTTPS socket idle in the pool; its TLS shutdown must
            // not cause NetworkOnMainThreadException from service onDestroy.
            JSONArray(client.json("/v1/sessions"))
            withContext(Dispatchers.Main) { client.close() }
        } finally { client.close() }
    }
}
