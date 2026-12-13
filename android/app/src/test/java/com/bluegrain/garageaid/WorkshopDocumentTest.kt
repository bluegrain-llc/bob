package com.bluegrain.garageaid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class WorkshopDocumentTest {
    private fun id() = UUID.randomUUID().toString()
    @Test fun clientsCarsJobsAndEntriesRoundTripWithIndependentDrafts() {
        val client = WorkshopClient(id(), "Avery", "+1 555 123", "avery@example.test", "Call first")
        val entry = WorkEntry(id(), "Parts", "Oil filter fitted", "0.5", 12345)
        val job = WorkshopJob(id(), "Service", client.id, id(), "In progress", entries = listOf(entry))
        val document = WorkshopDocument(listOf(client), listOf(job), mapOf(job.carId to client.id))
            .withDraft("client:new", JSONObject().put("name", "Next client"))
            .withDraft("entry:${job.id}", JSONObject().put("text", "Unsaved inspection"))
        val restored = WorkshopDocument.from(JSONObject(document.json().toString()))
        assertEquals(document, restored)
        assertEquals("Next client", restored.draft("client:new").getString("name"))
        assertEquals("Unsaved inspection", restored.draft("entry:${job.id}").getString("text"))
        assertEquals(listOf(entry), restored.jobs.single().entries)
        assertEquals(1, restored.withDraft("client:new", null).drafts.size)
        assertEquals(2, document.drafts.size)
    }
    @Test fun invalidReferencesAndDuplicateRecordsCannotBeSaved() {
        val client = WorkshopClient(id(), "Avery")
        assertThrows(IllegalArgumentException::class.java) { WorkshopDocument(clients = listOf(client, client)) }
        assertThrows(IllegalArgumentException::class.java) { WorkshopDocument(jobs = listOf(WorkshopJob(id(), "Service", id()))) }
        assertThrows(IllegalArgumentException::class.java) { WorkshopDocument(carClients = mapOf(id() to id())) }
        val entry = WorkEntry(id(), "Note", "Check later")
        assertThrows(IllegalArgumentException::class.java) { WorkshopJob(id(), "Service", entries = listOf(entry, entry)) }
    }
    @Test fun unknownStatusNonfiniteHoursAndEmptyTextAreRejected() {
        for(hours in listOf("NaN", "Infinity", "-1", "1000", "tomorrow")) {
            assertThrows(IllegalArgumentException::class.java) { WorkEntry(id(), "Inspection", "Checked", hours) }
        }
        assertThrows(IllegalArgumentException::class.java) { WorkEntry(id(), "Inspection", "  ") }
        assertThrows(IllegalArgumentException::class.java) { WorkshopJob(id(), "Service", status = "Done") }
        assertThrows(IllegalArgumentException::class.java) { WorkshopClient(id(), " ") }
        assertEquals("", WorkEntry(id(), "Inspection", "Checked").hours)
    }
    @Test fun explicitRequestsAuthorizeActionsButNegationDoesNot() {
        assertTrue(WorkbenchIntent.authorizesCar("Add a Honda Civic car"))
        assertTrue(WorkbenchIntent.authorizesCar("Add a Honda Civic car without a VIN"))
        assertTrue(WorkbenchIntent.authorizesCar("Please update the vehicle VIN"))
        for(text in listOf("List my cars", "Do not add a car", "Don't update my vehicle", "Open Cars without adding a car")) assertFalse(text, WorkbenchIntent.authorizesCar(text))
        assertTrue(WorkbenchIntent.requestsNavigation("Show my cars", listOf("Cars")))
        assertFalse(WorkbenchIntent.requestsNavigation("Read the list of cars in the background", listOf("Cars")))
        assertFalse(WorkbenchIntent.requestsNavigation("Don't open Cars", listOf("Cars")))
        assertFalse(WorkbenchIntent.requestsNavigation("Show cars without leaving this screen", listOf("Cars")))
        assertFalse(WorkbenchIntent.requestsNavigation("Show me a summary", listOf("Home")))
        assertFalse(WorkbenchIntent.requestsNavigation("Open Settings", listOf("Cars")))
        assertTrue(WorkbenchIntent.requestsNavigation("Could you open the Metrics page?", listOf("Metrics")))
        assertTrue(WorkbenchIntent.requestsNavigation("Go back", listOf("Back")))
        assertTrue(WorkbenchIntent.requestsNavigation("Please navigate to the car list", listOf("Car list")))
        assertTrue(WorkbenchIntent.requestsNavigation("Add a car", listOf("Add car")))
        assertFalse(WorkbenchIntent.requestsNavigation("Don't bring up the car list", listOf("Car list")))
        assertTrue(WorkbenchIntent.requestsAdapterSetup("Help me connect my Bluetooth adapter"))
        assertFalse(WorkbenchIntent.requestsAdapterSetup("Show my last adapter readings"))
        assertFalse(WorkbenchIntent.requestsAdapterSetup("Don't open OBD setup"))
    }
    @Test fun vinScanRequiresAnExplicitUnnegatedRequest() {
        for (text in listOf("Scan the VIN for this car", "Please read my vehicle identification number", "Rescan the VIN", "Scan the VIN without saving the car")) assertTrue(text, WorkbenchIntent.authorizesVinScan(text))
        for (text in listOf("Don't scan the VIN", "Do not read the VIN", "Open Cars without scanning the VIN", "How do I scan a VIN?", "Explain VIN scanning", "Show my cars")) assertFalse(text, WorkbenchIntent.authorizesVinScan(text))
    }

}
