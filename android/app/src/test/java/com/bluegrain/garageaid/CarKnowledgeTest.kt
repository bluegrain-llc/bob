package com.bluegrain.garageaid

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class CarKnowledgeTest {
    private class Published {
        val objects = mutableMapOf<String, ByteArray>()
        fun put(doc: JSONObject): JSONObject {
            val bytes = doc.toString().toByteArray(); val digest = CarKnowledgeStore.sha(bytes)
            objects[digest] = bytes
            return JSONObject().put("sha256", digest).put("bytes", bytes.size)
        }
        fun component(kind: String, id: String, data: JSONObject): JSONObject = put(JSONObject().put("schema_version",1).put("kind",kind).put("id",id).put("data",data)).put("kind",kind).put("id",id)
        private val core = component("standard_core", "SAEJ1979", JSONObject()
            .put("review_json", File("src/main/assets/obd/review.json").readText())
            .put("source_json", File("src/main/assets/obd/default.json").readText())
            .put("license", File("../../diagnostics/public-standard-v1/sources/SAEJ1979/LICENSE").readText()))
        private val engine = component("engine", "engine-shared", JSONObject().put("records", JSONArray().put(JSONObject().put("id","shared-engine"))).put("provenance",JSONObject().put("source","Synthetic reviewed manual")))
            .put("requires",JSONObject().put("engine","EXACT_ENGINE").put("ecu","EXACT_CONTROLLER"))
        fun catalog(car: ObdVehicle, revision: String = "first", sequence: Int = 1, alternatives: Boolean = false, coolantMultiplier: Double? = null): ByteArray {
            val vehicle = component("vehicle", "${car.dataset}:${car.year}", JSONObject().put("revision",revision))
            val selectedCore = if (coolantMultiplier == null) core else {
                val data = JSONObject(objects.getValue(core.getString("sha256")).toString(Charsets.UTF_8)).getJSONObject("data")
                val review = JSONObject(data.getString("review_json")); val source = JSONObject(data.getString("source_json"))
                val rows = review.getJSONArray("metrics")
                val pointer = (0 until rows.length()).map { rows.getJSONObject(it) }.single { it.getString("id") == "0105" }.getString("pointer").split('/')
                source.getJSONArray("commands").getJSONObject(pointer[2].toInt()).getJSONArray("signals").getJSONObject(pointer[4].toInt()).getJSONObject("fmt").put("mul",coolantMultiplier)
                val sourceText = source.toString()
                review.getJSONObject("sources").getJSONObject("obdb").getJSONObject("hashes").put("default.json",CarKnowledgeStore.sha(sourceText.toByteArray()))
                component("standard_core","SAEJ1979",data.put("review_json",review.toString()).put("source_json",sourceText))
            }
            val components = JSONArray().put(selectedCore).put(engine).put(vehicle)
            if (alternatives) components.put(JSONObject(engine.toString()).put("requires",JSONObject().put("engine","EXACT_ENGINE").put("ecu","ALTERNATE_CONTROLLER")))
            val descriptor = put(JSONObject().put("schema_version",1).put("kind","car_manifest").put("reader_version",1)
                .put("dataset",car.dataset).put("year",car.year).put("components",components))
                .put("dataset",car.dataset).put("year",car.year)
            return JSONObject().put("schema_version",1).put("sequence",sequence).put("packages",JSONArray().put(descriptor)).toString().toByteArray()
        }
    }
    private fun car() = ObdVehicle(UUID.randomUUID().toString(), "Customer car", "Brand-Model", 2026)

    @Test fun cancelledUpdateCannotReplaceInstalledKnowledge() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-cancelled-update").toFile()
        try {
            val car = car(); val published = Published(); val store = CarKnowledgeStore(directory)
            val initial = store.install(car, store.catalog(published.catalog(car)), 0) { hash, _ -> published.objects.getValue(hash) }
            val update = store.catalog(published.catalog(car, revision = "cancelled", sequence = 2))
            val download = launch {
                store.install(car, update, 0) { hash, _ ->
                    // A completed fetch can race Cancel before the atomic install.
                    coroutineContext.cancel()
                    published.objects.getValue(hash)
                }
            }
            download.join()
            assertTrue(download.isCancelled)
            assertEquals(initial.digest, store.installed(car)!!.digest)
        } finally { directory.deleteRecursively() }
    }

    @Test fun cancellingWhileWaitingToCommitRetainsInstalledKnowledge() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-cancelled-commit").toFile()
        val fetched = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var download: kotlinx.coroutines.Job? = null
        try {
            val car = car(); val published = Published(); val store = CarKnowledgeStore(directory)
            val initial = store.install(car, store.catalog(published.catalog(car)), 0) { hash, _ -> published.objects.getValue(hash) }
            val update = store.catalog(published.catalog(car, revision = "cancelled at commit", sequence = 2))
            val worker = java.util.concurrent.atomic.AtomicReference<Thread>()
            download = launch(kotlinx.coroutines.Dispatchers.IO) {
                store.install(car, update, 0) { hash, _ ->
                    val bytes = published.objects.getValue(hash)
                    if (JSONObject(bytes.toString(Charsets.UTF_8)).getString("kind") == "vehicle") {
                        worker.set(Thread.currentThread()); fetched.countDown()
                        check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    bytes
                }
            }
            assertTrue(fetched.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val lock = requireNotNull(CarKnowledgeStore::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(null))
            synchronized(lock) {
                release.countDown()
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while (worker.get().state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1)
                assertEquals("Install has reached the final store lock", Thread.State.BLOCKED, worker.get().state)
                download.cancel()
            }
            download.join()
            assertTrue(download.isCancelled)
            assertEquals(initial.digest, store.installed(car)!!.digest)
        } finally { release.countDown(); download?.cancel(); download?.join(); directory.deleteRecursively() }
    }

    @Test fun editedProfilesDoNotClaimOldKnowledgeAndSummariesExcludePrivateFields() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-edited-profile").toFile()
        try {
            val car = car().copy(vin = "1HGCM82633A004352", notes = "Private customer notes")
            val published = Published(); val store = CarKnowledgeStore(directory)
            val installed = store.install(car, store.catalog(published.catalog(car)), 0) { hash, _ -> published.objects.getValue(hash) }
            val summary = store.summary(car)!!
            assertEquals(installed.digest, summary.getString("sha256"))
            assertFalse(summary.has("vin")); assertFalse(summary.has("notes"))
            for (edited in listOf(car.copy(dataset = "Brand-Other", model = "Other"), car.copy(year = 2027))) {
                assertNull(store.summary(edited))
                assertNull(store.installed(edited))
            }
            assertEquals(installed.digest, store.installed(car)!!.digest)
            assertEquals(installed.digest, store.summary(car)!!.getString("sha256"))
            val journal = File(directory, "journal.json")
            val legacy = JSONObject(journal.readText())
            legacy.getJSONObject("installed").getJSONObject(car.id).put("vin", car.vin).put("notes", car.notes)
            journal.writeText(legacy.toString())
            assertFalse(store.summary(car)!!.has("vin")); assertFalse(store.summary(car)!!.has("notes"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun conversionUpdatesWorkButOverflowingUpdatesRetainThePreviousDecoder() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-arithmetic").toFile()
        try {
            val car = car(); val published = Published(); val store = CarKnowledgeStore(directory)
            val initial = store.install(car,store.catalog(published.catalog(car)),0) { hash,_ -> published.objects.getValue(hash) }
            val updated = store.install(car,store.catalog(published.catalog(car,sequence=2,coolantMultiplier=2.0)),0) { hash,_ -> published.objects.getValue(hash) }
            assertNotEquals(initial.digest,updated.digest)
            assertEquals(220.0,ObdDecoder.fromKnowledge(updated).decode("0105",listOf(0x41,5,130)).getDouble("value"),0.0)
            val broken = store.catalog(published.catalog(car,sequence=3,coolantMultiplier=1e308))
            try { store.install(car,broken,0) { hash,_ -> published.objects.getValue(hash) }; fail("Accepted overflowing arithmetic") } catch (_: IllegalArgumentException) { }
            assertEquals(updated.digest,store.installed(car)!!.digest)
            assertEquals(220.0,ObdDecoder.fromKnowledge(store.installed(car)!!).decode("0105",listOf(0x41,5,130)).getDouble("value"),0.0)
        } finally { directory.deleteRecursively() }
    }

    @Test fun alternativeBindingsReuseOneObjectAndQueriesRetainEnvelopeAttribution() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-bindings").toFile()
        try {
            val car = car(); val published = Published(); val store = CarKnowledgeStore(directory)
            val fetched = mutableListOf<String>()
            val snapshot = store.install(car,store.catalog(published.catalog(car,alternatives=true)),0) { hash,_ -> fetched += hash; published.objects.getValue(hash) }
            assertEquals(4,fetched.size); assertEquals(fetched.size,fetched.distinct().size)
            val reopened = store.installed(car)!!
            val engines = reopened.components.filter { it.getString("kind") == "engine" }
            assertSame(engines[0],engines[1])
            val facts = snapshot.query("engine","shared-engine").getJSONArray("results")
            assertEquals(2,facts.length())
            assertEquals(setOf("EXACT_CONTROLLER","ALTERNATE_CONTROLLER"),(0 until facts.length()).map { facts.getJSONObject(it).getJSONObject("requires").getString("ecu") }.toSet())
            val attribution = snapshot.query("engine","Synthetic reviewed manual").getJSONArray("results")
            assertEquals(2,attribution.length())
            assertEquals("Synthetic reviewed manual",attribution.getJSONObject(0).getJSONObject("data").getJSONObject("value").getJSONObject("component_metadata").getJSONObject("provenance").getString("source"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun issuePagesExposeEverySavedDraftWithBoundedFullReviewPayloads() {
        val directory = Files.createTempDirectory("knowledge-issue-pages").toFile()
        try {
            val car = car(); val reports = CarKnowledgeReports(directory)
            val expected = (0 until 25).map { reports.draft(car,null,"Issue $it","Synthetic details "+"x".repeat(7000),"manual").getString("id") }.toSet()
            val actual = mutableSetOf<String>(); var cursor = ""
            repeat(25) {
                val page = reports.page(car,cursor)
                assertTrue(page.toString().toByteArray().size < 66 * 1024)
                val rows = page.getJSONArray("reports")
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i); assertTrue(actual.add(row.getString("id")))
                    assertTrue(row.getString("details").startsWith("Synthetic details"))
                }
                if (page.isNull("next_report_id")) { assertEquals(expected,actual); return }
                cursor = page.getString("next_report_id")
            }
            fail("Issue pagination did not terminate")
        } finally { directory.deleteRecursively() }
    }

    @Test fun knowledgeQueriesPageRecordsAndExposeConditionalApplicability() {
        val descriptor = JSONObject().put("sha256","a".repeat(64)).put("requires",JSONObject().put("engine","EXACT_ENGINE"))
        val records = JSONArray((0 until 25).map { JSONObject().put("id","signal-$it") })
        val snapshot = CarKnowledgeSnapshot("b".repeat(64),JSONObject().put("components",JSONArray().put(descriptor)),
            listOf(JSONObject().put("kind","definitions").put("data",JSONObject().put("definitions",records))))
        val first = snapshot.query("definitions","",0)
        assertEquals(10, first.getJSONArray("results").length()); assertEquals(10,first.getInt("next_offset"))
        assertEquals("EXACT_ENGINE",first.getJSONArray("results").getJSONObject(0).getJSONObject("requires").getString("engine"))
        val last = snapshot.query("definitions","",20)
        assertEquals(5,last.getJSONArray("results").length()); assertTrue(last.isNull("next_offset"))
    }

    @Test fun downloadsPersistAndSharedComponentsSurviveRemovingOneCar() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-test").toFile()
        try {
            val a = car(); val b = a.copy(id = UUID.randomUUID().toString())
            val published = Published(); val store = CarKnowledgeStore(directory)
            val catalog = store.catalog(published.catalog(a))
            var fetches = 0
            val download: suspend (String, Int) -> ByteArray = { sha, _ -> fetches++; published.objects.getValue(sha) }
            val snapshot = store.install(a, catalog, store.epoch(a), download)
            val firstFetches = fetches
            store.install(b, catalog, store.epoch(b), download)
            assertEquals(firstFetches, fetches)
            val reopened = CarKnowledgeStore(directory)
            assertEquals(snapshot.digest, reopened.installed(a)!!.digest)
            assertEquals(90.0, ObdDecoder.fromKnowledge(reopened.installed(a)!!).decode("0105",listOf(0x41,5,130)).getDouble("value"), 0.0)
            reopened.remove(a)
            assertNull(reopened.installed(a)); assertNotNull(reopened.installed(b))
            assertNull(reopened.updateTicket(a)); assertNotNull(reopened.updateTicket(b))
            reopened.remove(b)
            assertTrue(File(directory,"objects").listFiles().orEmpty().isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun interruptedAndCorruptUpdatesKeepWorkingSnapshotAndDownloadOnlyChangedObjects() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-update").toFile()
        try {
            val car = car(); val published = Published(); val store = CarKnowledgeStore(directory)
            val first = store.install(car, store.catalog(published.catalog(car)), 0) { hash,_ -> published.objects.getValue(hash) }
            val next = store.catalog(published.catalog(car,"second",2))
            try { store.install(car,next,0) { _,_ -> "corrupt".toByteArray() }; fail("Accepted corrupt object") } catch (_: IllegalArgumentException) { }
            assertEquals(first.digest,store.installed(car)!!.digest)
            var fetched = 0
            val second = store.install(car,next,0) { hash,_ -> fetched++; published.objects.getValue(hash) }
            assertEquals(2,fetched) // Manifest and vehicle-specific component; shared components are cached.
            assertNotEquals(first.digest,second.digest)
            assertEquals(first.manifest.getJSONArray("components").getJSONObject(0).getString("sha256"),second.manifest.getJSONArray("components").getJSONObject(0).getString("sha256"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun removalDuringDownloadAndCatalogRollbackCannotRestoreDeletedPackage() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-remove").toFile()
        try {
            val car = car(); val published = Published(); val store = CarKnowledgeStore(directory)
            store.install(car,store.catalog(published.catalog(car,sequence=1)),0) { hash,_ -> published.objects.getValue(hash) }
            val catalog = store.catalog(published.catalog(car,"updated",sequence=2))
            val epoch = store.updateTicket(car)!!
            try { store.install(car,catalog,epoch) { hash,_ -> store.remove(car); published.objects.getValue(hash) }; fail("Reinstalled removed package") }
            catch (_: IllegalStateException) { }
            assertNull(store.installed(car))
            assertThrows(IllegalArgumentException::class.java) { store.catalog(published.catalog(car,sequence=1)) }
            assertThrows(IllegalArgumentException::class.java) { store.catalog(published.catalog(car,"different",sequence=2)) }
        } finally { directory.deleteRecursively() }
    }

    @Test fun issueRetryUsesOriginalDraftAndRetainsItAfterLostResponse() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("knowledge-report").toFile()
        try {
            val car = car(); val reports = CarKnowledgeReports(directory)
            val draft = reports.draft(car,null,"Missing transmission data","Expected definition is absent","ai_assisted")
            val id = draft.getString("id")
            try { reports.submit(id) { throw java.io.IOException("response lost") }; fail("Unexpected receipt") } catch (_: java.io.IOException) { }
            assertFalse(reports.submitted(id))
            reports.submit(id) { exact -> assertEquals(draft.toString(),exact.toString()); JSONObject().put("id",id).put("status","received") }
            assertTrue(reports.submitted(id)); assertEquals(draft.toString(),reports.read(id).toString())
            assertThrows(IllegalArgumentException::class.java) { reports.draft(car,null,"Issue","","manual","a".repeat(64)) }
        } finally { directory.deleteRecursively() }
    }
}
