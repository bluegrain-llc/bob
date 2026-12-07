package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ObdVehicleTest {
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
}
