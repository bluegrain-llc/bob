package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ObdVehicleTest {
    @Test fun diagnosticTransportExcludesPrivateProfileFieldsWithoutChangingTheSavedSnapshot() {
        val car = ObdVehicle.profile(UUID.randomUUID().toString(), "Land-Rover", "Discovery", 2020, "1HGCM82633A004352", "Private customer notes")
        val session = org.json.JSONObject().put("id", "session").put("vehicle", car.json())
        val original = session.toString()
        val outgoing = obdSessionTransport(session)
        assertEquals(setOf("id", "name", "dataset", "year"), outgoing.getJSONObject("vehicle").keySet())
        assertFalse(outgoing.toString().contains(car.vin))
        assertFalse(outgoing.toString().contains(car.notes))
        assertEquals(original, session.toString())
        assertEquals(car, ObdVehicle.from(session.getJSONObject("vehicle")))
        assertTrue(obdVehicleSnapshotsMatch(car.json(), outgoing.getJSONObject("vehicle")))
        assertTrue(obdVehicleSnapshotsMatch(outgoing.getJSONObject("vehicle"), car.json()))
        assertFalse(obdVehicleSnapshotsMatch(car.json(), car.copy(notes = "Changed").json()))
        assertFalse(obdVehicleSnapshotsMatch(car.json(), car.copy(year = 2021).identityJson()))
    }

    @Test fun noCarTransportKeepsExplicitUnassignedState() {
        val session = org.json.JSONObject().put("id", "session").put("vehicle", org.json.JSONObject.NULL)
        assertTrue(obdSessionTransport(session).isNull("vehicle"))
    }

    @Test fun newModelsAndFutureYearsNeedNoBundledModelEntry() {
        val car = ObdVehicle(UUID.randomUUID().toString(), "Order 42", "NewBrand-NewModel", 2027)
        assertEquals("vehicle:${car.id}", car.reference)
        val other = car.copy(id = UUID.randomUUID().toString())
        assertNotEquals(car.reference, other.reference)
    }

    @Test fun invalidIdentityAndLabelsCannotReachCaptureStorage() {
        val id = UUID.randomUUID().toString()
        listOf<() -> ObdVehicle>(
            { ObdVehicle("not-an-id", "Car", "Brand-Model", 2027) },
            { ObdVehicle(id, " ", "Brand-Model", 2027) },
            { ObdVehicle(id, "Car\nOther", "Brand-Model", 2027) },
            { ObdVehicle(id, "Car", "../private", 2027) },
            { ObdVehicle(id, "Car", "Brand-Model", 2100) }
        ).forEach { create -> assertThrows(IllegalArgumentException::class.java) { create() } }
    }

    @Test fun profileContainsOnlyUserDetailsAndRetainsHistoricalSnapshot() {
        val id = UUID.randomUUID().toString()
        val car = ObdVehicle.profile(id, "Toyota", "Camry", 1999, "1hgcm82633a004352", "Customer report\nCheck cold start")
        val historical = car.json().toString()
        assertEquals("Toyota", car.make)
        assertEquals("Camry", car.model)
        assertEquals("1HGCM82633A004352", car.vin)
        assertEquals("Customer report\nCheck cold start", car.notes)
        val changed = ObdVehicle.profile(id, "Toyota", "Corolla", 2000, "", "Updated")
        assertEquals(car.reference, changed.reference)
        assertNotEquals(car.dataset, changed.dataset)
        assertEquals(car, ObdVehicle.from(org.json.JSONObject(historical)))
    }

    @Test fun legacyProfileMigrationKeepsIdentityAndLabel() {
        val id = UUID.randomUUID().toString()
        val old = org.json.JSONObject().put("id", id).put("name", "Order 42").put("dataset", "Land-Rover-Discovery").put("year", 2005)
        val migrated = ObdVehicle.from(old)
        assertEquals(id, migrated.id)
        assertEquals("Order 42", migrated.name)
        assertEquals("Land", migrated.make)
        assertEquals("Rover-Discovery", migrated.model)
        assertEquals("", migrated.vin)
        assertEquals("", migrated.notes)
        assertEquals(migrated, ObdVehicle.from(migrated.json()))
    }

    @Test fun legacyCatalogIdentifiersNeedNotContainSeparateLabels() {
        val id = UUID.randomUUID().toString()
        val old = org.json.JSONObject().put("id", id).put("name", "Order 42").put("dataset", "-Model").put("year", 2005)
        val migrated = ObdVehicle.from(old)
        assertEquals("", migrated.make)
        assertEquals("Model", migrated.model)
        assertEquals(migrated, ObdVehicle.from(migrated.json()))
    }

    @Test fun profileRejectsMalformedVinAndControlCharacters() {
        val id = UUID.randomUUID().toString()
        listOf<() -> ObdVehicle>(
            { ObdVehicle.profile(id, "Toyota", "Camry", 2020, "123", "") },
            { ObdVehicle.profile(id, "Toyota", "Camry", 2020, "1IGCM82633A004352", "") },
            { ObdVehicle.profile(id, "Toyota", "Camry", 2020, "", "bad\u0000notes") },
            { ObdVehicle.profile(id, "", "Camry", 2020, "", "") }
        ).forEach { create -> assertThrows(IllegalArgumentException::class.java) { create() } }
    }
}
