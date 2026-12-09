package com.bluegrain.garageaid

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class VehicleSynchronizationTest {
    private val original = ObdVehicle.profile("00000000-0000-0000-0000-000000000001", "Toyota", "Camry", 2020, "", "Original")

    @Test fun unchangedSecondPhoneDownloadsNewerAccountEditsWithoutPostingItsCache() = runBlocking {
        val newer = original.copy(vin = "4T1G11AK0LU000001", notes = "Updated on phone A")
        val requests = mutableListOf<JSONObject?>()
        val result = synchronizeCarProfiles(listOf(original), emptySet()) { _, body ->
            requests += body
            JSONObject().put("vehicles", JSONArray().put(newer.json())).toString()
        }
        assertEquals(listOf(newer), result)
        assertEquals(1, requests.size)
        assertNull(requests.single())
    }

    @Test fun explicitOfflineEditsArePublishedAndOtherRowsFollowTheAccount() = runBlocking {
        val other = original.copy(id = "00000000-0000-0000-0000-000000000002", notes = "Stale cache")
        val remoteOther = other.copy(notes = "Newer remote notes")
        val edited = original.copy(notes = "Explicit local edit")
        val published = mutableListOf<ObdVehicle>()
        val result = synchronizeCarProfiles(listOf(edited, other), setOf(edited.id)) { _, body ->
            if (body != null) { published += ObdVehicle.from(body); body.toString() }
            else JSONObject().put("vehicles", JSONArray().put(original.json()).put(remoteOther.json())).toString()
        }
        assertEquals(listOf(edited), published)
        assertEquals(listOf(edited, remoteOther), result)
    }

    @Test fun localChangesRemainPendingAfterRoundTripAndFailedSynchronization() = runBlocking {
        val edited = original.copy(notes = "Offline edit")
        val pending = VehicleSyncState(listOf(original)).afterLocalSave(listOf(edited))
        val reloaded = VehicleSyncState.from(pending.json().toString())
        assertEquals(setOf(edited.id), reloaded.pendingSyncIds)
        assertEquals(pending, reloaded.afterLocalSave(listOf(edited)))
        try {
            synchronizeCarProfiles(reloaded.vehicles, reloaded.pendingSyncIds) { _, body ->
                if (body != null) throw IOException("Disconnected before upload")
                JSONObject().put("vehicles", JSONArray().put(original.json())).toString()
            }
            fail("Expected the failed upload")
        } catch (_: IOException) { }
        assertEquals(pending, reloaded)
    }

    @Test fun legacyCacheIsCleanButNewLocalCarsArePending() {
        val migrated = VehicleSyncState.from(JSONArray().put(original.json()).toString())
        assertEquals(listOf(original), migrated.vehicles)
        assertTrue(migrated.pendingSyncIds.isEmpty())
        val added = VehicleSyncState().afterLocalSave(listOf(original))
        assertEquals(setOf(original.id), added.pendingSyncIds)
        assertTrue(added.afterLocalSave(emptyList()).pendingSyncIds.isEmpty())
    }

    @Test fun missingAccountCarIsRegisteredEvenForALegacyCache() = runBlocking {
        val published = mutableListOf<ObdVehicle>()
        val result = synchronizeCarProfiles(listOf(original), emptySet()) { _, body ->
            if (body != null) { published += ObdVehicle.from(body); body.toString() }
            else JSONObject().put("vehicles", JSONArray()).toString()
        }
        assertEquals(listOf(original), published)
        assertEquals(listOf(original), result)
    }
}
