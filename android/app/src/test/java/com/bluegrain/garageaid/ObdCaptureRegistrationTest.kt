package com.bluegrain.garageaid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdCaptureRegistrationTest {
    private val original = ObdVehicle.profile("00000000-0000-0000-0000-000000000001", "Toyota", "Camry", 2020, "4T1G11AK0LU000001", "Private profile notes")
    private fun capture() = JSONObject().put("vehicle", JSONObject().put("reference", original.reference)
        .put("dataset", original.dataset).put("year", original.year))

    @Test fun registrationUsesOnlyReviewedHistoricalIdentityAndExcludesCurrentPrivateDetails() {
        val saved = capture()
        val unchanged = saved.toString()
        val edited = original.copy(name = "Toyota Corolla", dataset = "Toyota-Corolla", year = 2021, notes = "New private notes")
        val registration = obdCaptureVehicleRegistration(saved)!!
        assertEquals(setOf("id", "name", "dataset", "year"), registration.keySet())
        assertEquals(edited.id, registration.getString("id"))
        assertEquals(original.dataset, registration.getString("name"))
        assertEquals(original.dataset, registration.getString("dataset"))
        assertEquals(original.year, registration.getInt("year"))
        assertFalse(registration.toString().contains(original.vin))
        assertFalse(registration.toString().contains(edited.notes))
        assertEquals(unchanged, saved.toString())
    }

    @Test fun historicalLabelUsesTheSavedClaimAfterProfileEdits() {
        val saved = capture()
        val edited = original.copy(name = "Toyota Corolla", dataset = "Toyota-Corolla", year = 2021)
        assertEquals(original.id, edited.id)
        val label = obdCaptureVehicleLabel(saved.getJSONObject("vehicle"))
        assertEquals("Toyota-Camry · 2020", label)
        assertFalse(label.contains(edited.name))
    }

    @Test fun unassignedCapturesHaveNoRegistrationAndAnExplicitLabel() {
        val saved = JSONObject().put("vehicle", JSONObject().put("reference", "unassigned").put("dataset", "unassigned").put("year", 0))
        assertNull(obdCaptureVehicleRegistration(saved))
        assertEquals("No car selected", obdCaptureVehicleLabel(saved.getJSONObject("vehicle")))
    }
}
