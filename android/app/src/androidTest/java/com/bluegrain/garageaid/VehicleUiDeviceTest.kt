package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Real native controls; all profile and evidence values are isolated test fixtures. */
@RunWith(AndroidJUnit4::class)
class VehicleUiDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)

    private fun scroll(direction: Direction) {
        repeat(3) {
            try {
                device.findObjects(By.scrollable(true)).firstOrNull { it.visibleBounds.height() > device.displayHeight / 3 }
                    ?.scroll(direction, 0.65f)
                return
            } catch (error: StaleObjectException) {
                if (it == 2) throw error
                device.waitForIdle()
            }
        }
    }
    private fun top() { repeat(7) { scroll(Direction.UP) } }
    private fun find(selector: BySelector, scrolling: Boolean = true): UiObject2 {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        do {
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            device.wait(Until.findObject(selector), 250)?.let { return it }
            if (scrolling) scroll(Direction.DOWN)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing native vehicle control: $selector")
    }
    private fun tap(text: String) {
        repeat(3) {
            try { find(action(text)).click(); device.waitForIdle(); return }
            catch (error: StaleObjectException) { if (it == 2) throw error }
        }
    }
    private fun action(text: String): BySelector = when (text) {
        "Add car", "Save car", "Cancel", "Scan VIN with camera", "Download car knowledge",
        "Start scanning", "Choose photo", "Enter VIN manually", "Replace VIN in draft", "Use VIN in draft" -> By.desc(text)
        else -> By.text(text)
    }
    private fun assertActionDisabled(text: String) {
        // Compose exposes the descriptive label beneath the actual button node.
        val label = find(action(text))
        val button = if (label.isClickable) label else find(By.clickable(true).hasDescendant(action(text)))
        assertFalse(button.isEnabled)
    }
    private fun field(label: String, value: String) {
        val control = find(By.clazz("android.widget.EditText").hasDescendant(By.desc(label)))
        control.click(); control.text = value
        instrumentation.runOnMainSync {
            val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        device.waitForIdle()
    }
    private fun shot(name: String) {
        val variant = InstrumentationRegistry.getArguments().getString("vehicleVariant") ?: "phone"
        val out = File(context.getExternalFilesDir(null), "independent-cars").apply { mkdirs() }
        instrumentation.waitForIdleSync()
        device.waitForIdle()
        SystemClock.sleep(250)
        assertTrue(device.takeScreenshot(File(out, "$variant-$name.png")))
        device.dumpWindowHierarchy(File(out, "$variant-$name.xml"))
    }
    private fun navigate(destination: String) {
        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest(destination))
        device.waitForIdle()
    }

    private fun fixture(serverUrl: String = "http://127.0.0.1:19891", block: (GarageAidPreferences) -> Unit) {
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val previous = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val config = Configurator.getInstance()
        val oldIdle = config.waitForIdleTimeout
        val oldScroll = config.scrollAcknowledgmentTimeout
        var activity: android.app.Activity? = null
        var account = ""
        try {
            check(ObdMonitoringService.active.value == null) { "Stop existing test monitoring before running vehicle UI tests" }
            config.waitForIdleTimeout = 300
            config.scrollAcknowledgmentTimeout = 100
            storage.edit().clear().commit()
            val prefs = GarageAidPreferences(context)
            prefs.saveServer(serverUrl, "independent-cars-${UUID.randomUUID()}")
            account = prefs.accountKey
            prefs.appView = AppView.PERSONAL
            prefs.finishSetup(); prefs.helperName = "Sam"; prefs.setConfiguredCamera("camera:0")
            val receipt = DongleReceipt("tcp", "Saved test adapter", "", "127.0.0.1", "35000", 115200)
            prefs.saveObdConnection(DongleDraft(transport = "tcp", adapter = receipt.adapter, host = receipt.host,
                port = receipt.port, wifiAcknowledged = true, receipt = receipt))
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            block(prefs)
        } catch (error: Throwable) {
            shot("failure")
            throw error
        } finally {
            activity?.let { instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).toList().forEach { current -> if (current is MainActivity) current.finish() }
                it.finish()
            } }
            if (account.isNotBlank()) {
                runCatching { androidx.work.WorkManager.getInstance(context)
                    .cancelUniqueWork("car-knowledge-${CarKnowledgeStore.sha(account.toByteArray())}").result.get(5, TimeUnit.SECONDS) }
                val digest = CarKnowledgeStore.sha(account.toByteArray())
                listOf("vehicles/$digest", "obd/$digest", "car-knowledge/$digest", "car-files/$digest", "library/${account.take(24)}")
                    .forEach { File(context.filesDir, it).deleteRecursively() }
                context.deleteDatabase("obd-stream-${account.take(24)}.db")
                context.deleteDatabase("library-${account.take(24)}.db")
            }
            config.waitForIdleTimeout = oldIdle
            config.scrollAcknowledgmentTimeout = oldScroll
            val edit = storage.edit().clear()
            previous.forEach { (key, value) -> when (value) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            } }
            edit.commit()
            GarageAidRuntime.state.value = runtime
        }
    }

    @Test fun compactCarsKeepActiveFirstAndManagementSeparate() = fixture { prefs ->
        val first = ObdVehicle.profile(UUID.randomUUID().toString(), "Mitsubishi", "Montero", 2002, "", "")
        val second = ObdVehicle.profile(UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "4T1G11AK0LU000001", "Check the service history before starting work.")
        val third = ObdVehicle.profile(UUID.randomUUID().toString(), "Mercedes-Benz", "Sprinter passenger van with long wheelbase", 2024, "", "")
        VehicleStore(context, prefs.accountKey).saveVehicles(listOf(first, second, third))
        prefs.workingVehicleId = first.id
        navigate("vehicles")
        find(By.desc("Select Mitsubishi Montero")); find(By.desc("Select Toyota Camry"))
        assertFalse(device.hasObject(By.text("No car")))
        assertFalse(device.hasObject(By.text("For new readings")))
        assertFalse(device.hasObject(By.text("Car knowledge")))
        find(By.text("2020 · ${second.vin}"))
        shot("compact-cars")
        find(By.desc("Edit Toyota Camry")).click()
        find(By.text("Edit car"))
        assertEquals("Edit must not select a car", first.id, prefs.workingVehicleId)
        device.pressBack()
        find(By.desc("Car knowledge for ${second.name}")).click()
        find(By.text("Car knowledge")); find(By.desc("Download car knowledge"))
        assertEquals("Opening knowledge must not select a car", first.id, prefs.workingVehicleId)
        shot("knowledge-screen")
        device.pressBack()
        find(By.desc("Select Toyota Camry")).click()
        assertEquals(second.id, prefs.workingVehicleId)
        device.waitForIdle()
        assertTrue("The active car moves above the other cars", find(By.desc("Select Toyota Camry")).visibleBounds.top < find(By.desc("Select Mitsubishi Montero")).visibleBounds.top)
        shot("active-first")
        instrumentation.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().single().recreate()
        }
        find(By.desc("Select Toyota Camry"))
        assertEquals("Recreation retains selection", second.id, prefs.workingVehicleId)
        top()
        assertFalse(device.hasObject(By.desc("Car actions")))
        assertFalse(device.hasObject(By.text("Sync cars")))
        shot("cars-without-sync")
        find(By.desc("Select Toyota Camry")).click()
        assertEquals("Tapping the active car clears selection", "", prefs.workingVehicleId)
        assertFalse(device.hasObject(By.text("No car")))
        shot("unselected-cars")
    }

    @Test fun editorKeepsSaveAboveKeyboardAndRetainsInvalidDraft() = fixture { prefs ->
        navigate("vehicles"); tap("Add car")
        shot("editor-empty")
        tap("Save car")
        find(By.text("Check Make, Model, Year and VIN, then save again."))
        assertTrue(VehicleStore(context, prefs.accountKey).vehicles().isEmpty())
        shot("editor-validation")
        field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        top()
        find(By.clazz("android.widget.EditText").hasDescendant(By.desc("Make"))).click()
        var imeTop = 0
        var imeVisible = false
        val deadline = SystemClock.elapsedRealtime() + 5_000
        do {
            instrumentation.runOnMainSync {
                val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
                val view = activity.window.decorView
                val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)!!
                imeVisible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
                imeTop = view.height - insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            }
            if (!imeVisible) SystemClock.sleep(100)
        } while (!imeVisible && SystemClock.elapsedRealtime() < deadline)
        assertTrue("The native keyboard must be visible", imeVisible)
        val save = find(By.clickable(true).hasDescendant(action("Save car")), scrolling = false)
        assertTrue("Save remains fully above the keyboard", save.visibleBounds.bottom <= imeTop)
        assertTrue("Save keeps a 48dp touch target", save.visibleBounds.height() >= (48 * context.resources.displayMetrics.density).toInt())
        shot("editor-keyboard")
        device.pressBack()
        instrumentation.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single().recreate()
        }
        find(action("Save car"), scrolling = false)
        assertEquals("Toyota", VinEntryStore(context, prefs.accountKey).load().getString("make"))
        assertTrue(VehicleStore(context, prefs.accountKey).vehicles().isEmpty())
        tap("Save car")
        find(By.desc("Edit Toyota Camry"))
        assertEquals("Camry", VehicleStore(context, prefs.accountKey).vehicles().single().model)
    }

    @Test fun legacyCarsMigrateWithoutRewritingSavedEvidence() = fixture { prefs ->
        val original = ObdVehicle(UUID.randomUUID().toString(), "Customer order", "Toyota-Camry", 2020)
        val digest = CarKnowledgeStore.sha(prefs.accountKey.toByteArray())
        val legacy = File(context.filesDir, "obd/$digest/vehicles.json")
        legacy.parentFile!!.mkdirs()
        legacy.writeText(org.json.JSONArray().put(org.json.JSONObject().put("id", original.id)
            .put("name", original.name).put("dataset", original.dataset).put("year", original.year)).toString())
        ObdTelemetry(context, prefs.accountKey).use { telemetry ->
            val session = telemetry.create(UUID.randomUUID().toString(), original)
            val snapshot = telemetry.session(session)!!.getJSONObject("vehicle").toString()
            val store = VehicleStore(context, prefs.accountKey)
            val migrated = store.vehicles().single()
            assertEquals(original.id, migrated.id); assertEquals(original.name, migrated.name)
            assertTrue(store.pendingSyncIds().isEmpty())
            assertTrue(File(context.filesDir, "vehicles/$digest/vehicles.json").exists())
            val edited = ObdVehicle.profile(original.id, "Toyota", "Corolla", 2018,
                "4T1G11AK0LU000001", "Manual VIN retained after migration")
            store.saveVehicles(listOf(edited))
            assertEquals(edited, store.vehicles().single())
            assertEquals(setOf(edited.id), VehicleStore(context, prefs.accountKey).pendingSyncIds())
            store.saveSynchronizedVehicles(listOf(edited))
            assertTrue(VehicleStore(context, prefs.accountKey).pendingSyncIds().isEmpty())
            assertEquals(snapshot, telemetry.session(session)!!.getJSONObject("vehicle").toString())
        }
    }

    @Test fun obdSetupOpensWithoutCarAndOffersSeparateOptionalPicker() = fixture { prefs ->
        navigate("obd")
        find(By.text("Your adapter is configured"))
        assertEquals("", prefs.workingVehicleId)
        assertFalse(device.hasObject(By.text("Make")))
        shot("obd-without-car")
        tap("OBD readings")
        find(By.text("Check the vehicle before reading"))
        find(By.text("Choose a car (recommended)"))
        find(By.text("Test vehicle connection"))
        top(); shot("optional-car-recommendation")
        tap("Choose a car (recommended)")
        find(By.text("Add car"))
        assertEquals("", prefs.workingVehicleId)
        device.pressBack()
        find(By.text("Check the vehicle before reading"))
        assertEquals("", prefs.workingVehicleId)
        assertNull(ObdMonitoringService.active.value)
    }

    @Test fun carsNavigationAddsEditsAndSelectsProfilesWithoutRelabelingEvidence() = fixture { prefs ->
        find(By.desc("Cars"), scrolling = false).click()
        device.waitForIdle()
        find(By.text("Add car")); shot("empty-cars")
        tap("Add car")
        field("Make", "Toyota")
        field("Model", "Camry")
        field("Year", "2020")
        top(); shot("add-car-details")
        field("VIN", "4T1G11AK0LU000001")
        field("Notes", "Synthetic workshop fixture")
        shot("car-notes")
        top()
        find(By.desc("Scan VIN with camera"))
        tap("Scan VIN with camera")
        find(By.desc("Live camera preview")); find(action("Choose photo"))
        assertFalse(device.hasObject(action("Start scanning")))
        shot("vin-scanner-direct")
        device.pressBack()
        assertNotNull(find(By.desc("VIN")))
        tap("Save car")
        find(By.desc("Edit Toyota Camry"))
        val original = VehicleStore(context, prefs.accountKey).vehicles().single()
        assertEquals("Toyota", original.make); assertEquals("Camry", original.model)
        assertEquals(2020, original.year); assertEquals("4T1G11AK0LU000001", original.vin)
        assertEquals("Synthetic workshop fixture", original.notes)
        ObdTelemetry(context, prefs.accountKey).use { telemetry ->
            val id = telemetry.create(UUID.randomUUID().toString(), original)
            val snapshot = telemetry.session(id)!!.getJSONObject("vehicle").toString()
            find(By.desc("Edit Toyota Camry")).click(); device.waitForIdle()
            field("Model", "Corolla")
            field("Year", "2018")
            field("Notes", "Edited fixture; old evidence must stay unchanged")
            tap("Save car")
            find(By.desc("Edit Toyota Corolla"))
            val edited = VehicleStore(context, prefs.accountKey).vehicles().single()
            assertEquals(original.id, edited.id); assertEquals("Corolla", edited.model)
            assertEquals(2018, edited.year)
            assertEquals(snapshot, telemetry.session(id)!!.getJSONObject("vehicle").toString())
            top(); shot("edited-car")
            find(By.desc("Select Toyota Corolla")).click()
            assertEquals(edited.id, prefs.workingVehicleId)
            navigate("vehicles")
            find(By.desc("Select Toyota Corolla")).click()
            assertEquals("", prefs.workingVehicleId)
            assertEquals(snapshot, telemetry.session(id)!!.getJSONObject("vehicle").toString())
        }
        assertNull(ObdMonitoringService.active.value)
    }

    @Test fun savedFiniteCaptureLabelRetainsOriginalDetailsAfterEditingCar() = fixture { prefs ->
        val car = ObdVehicle.profile(UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "", "Original fixture")
        val store = VehicleStore(context, prefs.accountKey)
        store.saveVehicles(listOf(car)); prefs.workingVehicleId = car.id
        val captureStore = ObdCaptureStore(context, prefs.accountKey)
        val saved = captureStore.save(car, ObdRead(emptyList(), false, adapter = "Synthetic fixture"))
        store.saveVehicles(listOf(car.copy(name = "Toyota Corolla", dataset = "Toyota-Corolla", year = 2021)))
        navigate("obd")
        tap("OBD readings")
        tap("Latest saved capture")
        val historical = find(By.textContains("Latest capture:"))
        assertTrue(historical.text.contains("Toyota-Camry · 2020"))
        assertFalse(historical.text.contains("Corolla"))
        assertFalse(device.hasObject(By.textContains("Toyota Corolla")))
        assertEquals(saved.toString(), captureStore.load().toString())
        shot("historical-capture-label")
    }
    private fun selectDownload(name: String) {
        fun click(selector: BySelector) {
            repeat(3) {
                try { find(selector, scrolling = false).click(); device.waitForIdle(); return }
                catch (error: StaleObjectException) { if (it == 2) throw error }
            }
        }
        device.waitForIdle()
        val downloads = By.res("android:id/title").text("Downloads")
        if (!device.hasObject(downloads)) click(By.desc("Show roots"))
        click(downloads)
        if (device.wait(Until.hasObject(By.text(name)), 500)) click(By.text(name))
        else click(By.descStartsWith("$name,"))
        device.waitForIdle()
    }

    private fun selectSyntheticVinPhoto(launch: Boolean = true) {
        val image = android.graphics.Bitmap.createBitmap(1100, 180, android.graphics.Bitmap.Config.ARGB_8888)
        val name = "vin-${UUID.randomUUID().toString().take(8)}.png"
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val canvas = android.graphics.Canvas(image)
            canvas.drawColor(android.graphics.Color.WHITE)
            canvas.drawText("1M8GDM9AXKP042788", 30f, 125f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK; textSize = 82f; typeface = android.graphics.Typeface.MONOSPACE
            })
            resolver.openOutputStream(uri)!!.use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if(launch) tap("Choose photo")
            selectDownload(name)
            find(By.text("Check every character"))
        } finally { image.recycle(); resolver.delete(uri, null, null) }
    }

    @Test fun directImageVinUsesLocalOcrAndReturnsToTheSameCarForm() = fixture { prefs ->
        navigate("vehicles"); tap("Add car")
        field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        val store = VinEntryStore(context,prefs.accountKey)
        val original = store.load().toString()
        tap("Read VIN from image"); find(By.desc("Show roots"), scrolling = false)
        device.pressBack(); find(action("Save car"))
        assertEquals(original,store.load().toString())
        tap("Read VIN from image"); find(By.desc("Show roots"), scrolling = false)
        selectSyntheticVinPhoto(launch = false)
        shot("direct-image-vin-review")
        assertEquals("",store.load().optString("vin"))
        tap("Use VIN in draft")
        find(action("Save car"))
        assertEquals("1M8GDM9AXKP042788",store.load().getString("vin"))
        assertTrue(VehicleStore(context,prefs.accountKey).vehicles().isEmpty())
    }

    @Test fun vinInvitationPhotoReviewAndCancellationKeepTheCarDraft() = fixture { prefs ->
        navigate("vehicles"); tap("Add car")
        field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        field("VIN", "4T1G11AK0LU000001")
        assertFalse(device.hasObject(By.desc("Paste VIN")))
        assertFalse(device.hasObject(By.desc("Dictate VIN")))
        fun invite() {
            VinEntryStore(context, prefs.accountKey).invite(UUID.randomUUID().toString())
            find(By.text("Camera is off")); find(action("Start scanning"))
            val lease = CameraAccess.acquire(); lease()
        }
        invite(); shot("vin-invited-consent"); device.pressBack()
        val retained = VinEntryStore(context, prefs.accountKey).load()
        assertEquals("Toyota", retained.getString("make")); assertEquals("2020", retained.getString("year"))
        assertEquals("4T1G11AK0LU000001", retained.getString("vin"))
        invite(); selectSyntheticVinPhoto(); shot("vin-photo-review")
        assertTrue(VehicleStore(context, prefs.accountKey).vehicles().isEmpty())
        tap("Cancel")
        assertEquals("4T1G11AK0LU000001", VinEntryStore(context, prefs.accountKey).load().getString("vin"))
        invite(); selectSyntheticVinPhoto(); tap("Replace VIN in draft")
        assertTrue(VehicleStore(context, prefs.accountKey).vehicles().isEmpty())
        tap("Save car")
        assertEquals("1M8GDM9AXKP042788", VehicleStore(context, prefs.accountKey).vehicles().single().vin)
    }

    @Test fun vinCameraDenialKeepsTheDraftAndOffersPhoto() = fixture { prefs ->
        org.junit.Assume.assumeFalse("Run with camera denied", context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        navigate("vehicles"); tap("Add car"); field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        top(); tap("Scan VIN with camera")
        device.wait(Until.findObject(By.res("com.android.permissioncontroller", "permission_deny_button")), 5000)?.click()
        find(By.textContains("Camera access denied")); find(action("Choose photo")); shot("vin-camera-denied")
        selectSyntheticVinPhoto(); tap("Cancel")
        assertEquals("Toyota", VinEntryStore(context, prefs.accountKey).load().getString("make"))
    }

    @Test fun vinInvitationDoesNotRestartAfterActivityRecreation() = fixture { prefs ->
        navigate("vehicles"); tap("Add car")
        field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        VinEntryStore(context, prefs.accountKey).invite("recreation-fixture")
        find(By.text("Camera is off")); shot("vin-before-recreation")
        instrumentation.runOnMainSync {
            val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
            activity.recreate()
        }
        find(action("Save car"))
        assertFalse(device.hasObject(action("Start scanning")))
        assertEquals("Toyota", VinEntryStore(context, prefs.accountKey).load().getString("make"))
        assertNull(VinEntryStore(context, prefs.accountKey).takeInvitation())
        shot("vin-recovered-draft")
    }

    @Test fun vinInvitationSurfacesAboveExistingRecoveryDialogs() = fixture { prefs ->
        navigate("vehicles"); tap("Add car")
        field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        for ((destination, title) in listOf("connections" to "Connections", "camera-recovery" to "Shared camera", "obd" to "OBD dongle")) {
            navigate(destination); find(By.text(title))
            VinEntryStore(context, prefs.accountKey).invite("recovery-$destination")
            navigate("vin-scanner")
            find(By.text("Camera is off"), scrolling = false)
            assertFalse(device.hasObject(By.text(title)))
            shot("vin-over-recovery")
            device.pressBack()
            assertEquals("Toyota", VinEntryStore(context, prefs.accountKey).load().getString("make"))
        }
    }

    @Test fun savingDisablesVinAcquisitionAndDefersScannerInvitations() = fixture { prefs ->
        navigate("vehicles"); tap("Add car")
        field("Make", "Toyota"); field("Model", "Camry"); field("Year", "2020")
        val entered = java.util.concurrent.CountDownLatch(1)
        val unblock = java.util.concurrent.CountDownLatch(1)
        val lock = requireNotNull(VehicleStore::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(null))
        val blocker = Thread {
            synchronized(lock) { entered.countDown(); check(unblock.await(45, TimeUnit.SECONDS)) }
        }
        blocker.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            tap("Save car")
            top()
            shot("vin-save-busy")
            assertActionDisabled("Scan VIN with camera")
            VinEntryStore(context, prefs.accountKey).invite("save-in-flight")
            device.waitForIdle()
            assertFalse(device.hasObject(By.text("Camera is off")))
            unblock.countDown()
            find(By.text("Camera is off"))
            assertEquals(1, VehicleStore(context, prefs.accountKey).vehicles().size)
            device.pressBack()
        } finally { unblock.countDown(); blocker.join(5000); assertFalse(blocker.isAlive) }
    }

    @Test fun onlyTheVisibleCarsPickerConsumesScannerInvitations() = fixture { prefs ->
        navigate("vehicles"); tap("Add car"); field("Make", "Toyota")
        navigate("obd"); find(By.text("OBD dongle"))
        val drafts = VinEntryStore(context, prefs.accountKey)
        drafts.invite("covered-cars")
        device.waitForIdle(); instrumentation.waitForIdleSync()
        assertEquals("covered-cars", context.getSharedPreferences("vehicle-editor", Context.MODE_PRIVATE)
            .getString("invitation:${prefs.accountKey}", null))
        tap("OBD readings"); tap("Choose a car (recommended)")
        find(By.text("Camera is off"), scrolling = false)
        device.pressBack()
        // Both Cars instances remain composed; the new invitation must belong to the visible picker.
        drafts.invite("visible-picker")
        navigate("vin-scanner")
        find(By.text("Camera is off"), scrolling = false)
        assertFalse(device.hasObject(By.text("OBD dongle")))
        tap("Enter VIN manually")
        assertEquals("Toyota", drafts.load().getString("make"))
        assertNull(drafts.takeInvitation())
        shot("vin-visible-picker")
    }

    @Test fun coveringTheScannerWithObdReleasesCameraAndRequiresExplicitRestart() = fixture { prefs ->
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        prefs.setConfiguredCamera(kotlinx.coroutines.runBlocking { CameraSource.cameras(context).first().first })
        navigate("vehicles"); tap("Add car"); field("Make", "Toyota")
        tap("Scan VIN with camera")
        find(By.desc("Live camera preview"), scrolling = false)
        navigate("obd"); find(By.text("OBD dongle"))
        val release = CameraAccess.acquire(); release()
        assertFalse(device.hasObject(By.desc("Live camera preview")))
        device.pressBack()
        find(action("Start scanning"), scrolling = false)
        assertFalse(device.hasObject(By.desc("Live camera preview")))
        tap("Enter VIN manually")
        assertEquals("Toyota", VinEntryStore(context, prefs.accountKey).load().getString("make"))
        shot("vin-paused-after-obd")
    }

    @Test fun vinLivePreviewHonorsExplicitSelectionAndReleasesCamera() = fixture { prefs ->
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        val cameraId = kotlinx.coroutines.runBlocking { CameraSource.cameras(context).first().first }
        prefs.setConfiguredCamera(cameraId)
        navigate("vehicles"); tap("Add car")
        tap("Scan VIN with camera")
        find(By.desc("Live camera preview"))
        assertFalse(device.hasObject(action("Start scanning")))
        val deadline = SystemClock.elapsedRealtime() + 15_000
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        while (storage.getLong("camera_last_use", 0) == 0L && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue("Actual preview frames must refresh shared camera use", storage.getLong("camera_last_use", 0) > 0)
        assertTrue("A rendered live image must replace the placeholder", device.wait(Until.gone(By.text("Opening camera…")), 5000))
        val imageBounds = find(By.desc("Live camera preview"), scrolling = false).visibleBounds
        val pauseBounds = find(action("Choose photo"), scrolling = false).visibleBounds
        assertTrue("Preview and Choose photo must remain visible together", imageBounds.height() > 0 && imageBounds.bottom < pauseBounds.top)
        shot("vin-live-preview")
        prefs.selectCamera(cameraId)
        val lastUse = storage.getLong("camera_last_use", 0)
        find(By.textContains("Camera or account changed"))
        assertEquals(cameraId, prefs.source)
        assertTrue(storage.getBoolean("camera_pending", false))
        assertEquals(lastUse, storage.getLong("camera_last_use", 0))
        device.pressBack()
        val release = CameraAccess.acquire(); release()
        assertEquals(cameraId, prefs.source)
    }

    @Test fun aiVinInvitationStartsLiveCameraOnlyAfterLocalConsent() = fixture { prefs ->
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        prefs.setConfiguredCamera(kotlinx.coroutines.runBlocking { CameraSource.cameras(context).first().first })
        // Match the service tool: persist the invitation before requesting navigation.
        VinEntryStore(context, prefs.accountKey).invite("ai-camera-start")
        navigate("vin-scanner")
        find(action("Start scanning"), scrolling = false)
        find(By.text("Camera is off"), scrolling = false)
        find(By.text("Start scanning"), scrolling = false)
        find(By.textContains("Start scanning turns on the shared camera"), scrolling = false)
        assertFalse(device.hasObject(By.desc("Live camera preview")))
        val idle = CameraAccess.acquire(); idle()
        device.wait(Until.gone(By.textContains("UI assistance could not verify")), 6000)
        shot("vin-ai-before-start")
        tap("Start scanning")
        find(By.desc("Live camera preview"), scrolling = false)
        assertFalse(device.hasObject(action("Start scanning")))
        shot("vin-ai-live-preview")
        device.pressBack()
        find(action("Save car"))
        val released = CameraAccess.acquire(); released()
        assertTrue(VehicleStore(context, prefs.accountKey).vehicles().isEmpty())
        assertEquals("", VinEntryStore(context, prefs.accountKey).load().optString("vin"))
    }

    @Test fun aiVinToolStartsPreviewWhileAssistantTurnIsStillActive() {
        val incoming = kotlinx.coroutines.channels.Channel<Pair<okhttp3.WebSocket, org.json.JSONObject>>(32)
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = when (request.path) {
                "/v1/socket" -> okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
                    override fun onMessage(webSocket: okhttp3.WebSocket, text: String) { incoming.trySend(webSocket to org.json.JSONObject(text)) }
                    override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                })
                "/v1/voice" -> okhttp3.mockwebserver.MockResponse().setBody("{\"gemini_live\":{\"available\":true}}")
                else -> okhttp3.mockwebserver.MockResponse().setBody("{}")
            }
        }
        server.start()
        try { fixture(server.url("/").toString().trimEnd('/')) { prefs -> kotlinx.coroutines.runBlocking {
            org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            prefs.aiAccess = true
            prefs.setConfiguredCamera(CameraSource.cameras(context).first().first)
            val voice = InstrumentationRegistry.getArguments().getString("vinAssistantVoice") == "true"
            if (voice) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
            fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
            suspend fun waitState(predicate: () -> Boolean) { kotlinx.coroutines.withTimeout(30_000) { while (!predicate()) kotlinx.coroutines.delay(50) } }
            suspend fun next(type: String): Pair<okhttp3.WebSocket, org.json.JSONObject> = kotlinx.coroutines.withTimeout(30_000) {
                var event: Pair<okhttp3.WebSocket, org.json.JSONObject>
                do { event = incoming.receive() } while (event.second.optString("type") != type)
                event
            }
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, GarageAidService::class.java).putExtra(GarageAidService.TYPED_ONLY, !voice))
                waitState { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && (!voice || GarageAidRuntime.state.value.status.startsWith("Asleep")) }
                command("Sam, wake up")
                waitState { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
                command("Scan the VIN for this car")
                val (ws, event) = next("turn")
                val request = event.getJSONObject("request")
                assertEquals("GEMINI_LIVE", request.getString("voice_provider"))
                val action = org.json.JSONObject().put("id", "active-vin-${UUID.randomUUID()}").put("name", "vehicles.scan_vin")
                    .put("arguments", org.json.JSONObject()).put("revision", request.getLong("revision"))
                    .put("expires_at", System.currentTimeMillis() / 1000 + 60)
                assertTrue(ws.send(org.json.JSONObject().put("type", "action").put("request_id", request.getString("id")).put("action", action).toString()))
                assertTrue(next("tool_result").second.getJSONObject("request").getJSONObject("result").getBoolean("opened"))
                find(action("Start scanning"), scrolling = false)
                assertTrue(ws.send(org.json.JSONObject().put("type", "voice_text").put("request_id", request.getString("id"))
                    .put("text", "Start scanning when ready.").toString()))
                assertTrue(ws.send(org.json.JSONObject().put("type", "audio").put("request_id", request.getString("id"))
                    .put("sample_rate", 24000).put("data", android.util.Base64.encodeToString(ByteArray(96_000), android.util.Base64.NO_WRAP)).toString()))
                tap("Start scanning")
                find(By.desc("Live camera preview"), scrolling = false)
                assertTrue(GarageAidRuntime.state.value.running)
                shot("vin-active-assistant-preview")
                assertTrue(ws.send(org.json.JSONObject().put("type", "result").put("request_id", request.getString("id"))
                    .put("response", org.json.JSONObject().put("answer", "").put("transcript", request.optString("text"))
                        .put("revision", request.getLong("revision")).put("session_id", request.getString("session_id"))
                        .put("request_id", request.getString("id"))).toString()))
                waitState { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
                find(By.desc("Live camera preview"), scrolling = false)
                val cameraUsed = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE).getLong("camera_last_use", 0)
                waitState { context.getSharedPreferences("garageaid", Context.MODE_PRIVATE).getLong("camera_last_use", 0) > cameraUsed }
                device.pressBack()
                val released = CameraAccess.acquire(); released()
            } finally {
                context.stopService(Intent(context, GarageAidService::class.java))
                waitState { !GarageAidRuntime.state.value.running }
            }
        } } } finally { incoming.close(); server.close() }
    }

    @Test fun cancellingThePhotoPickerResumesOnlyThePreviouslyRunningCamera() = fixture { prefs ->
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        prefs.setConfiguredCamera(kotlinx.coroutines.runBlocking { CameraSource.cameras(context).first().first })
        navigate("vehicles"); tap("Add car"); tap("Scan VIN with camera")
        find(By.desc("Live camera preview"), scrolling = false)
        tap("Choose photo")
        find(By.desc("Show roots"), scrolling = false)
        val released = CameraAccess.acquire(); released()
        device.pressBack()
        find(By.desc("Live camera preview"), scrolling = false)
        assertFalse(device.hasObject(action("Start scanning")))
        device.pressBack()
        VinEntryStore(context, prefs.accountKey).invite("inactive-photo-picker")
        find(action("Start scanning"))
        tap("Choose photo"); find(By.desc("Show roots"), scrolling = false); device.pressBack()
        find(action("Start scanning"), scrolling = false)
        assertFalse(device.hasObject(By.desc("Live camera preview")))
        val inactive = CameraAccess.acquire(); inactive()
    }

    @Test fun carFilesAcceptArbitraryAttachmentsKeepNotesAndOpenTheirNativeFolder() = fixture { prefs ->
        val car = ObdVehicle.profile(UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "", "")
        val other = ObdVehicle.profile(UUID.randomUUID().toString(), "Honda", "Civic", 2019, "", "")
        VehicleStore(context, prefs.accountKey).saveVehicles(listOf(car, other))
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "garageaid-car-fixture.bin")
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        val bytes = byteArrayOf(0, 127, -128, -1)
        try {
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            navigate("vehicles"); find(By.desc("Files for Toyota Camry")).click()
            find(By.text("Car files")); find(By.text("No files attached"))
            tap("Add files"); selectDownload("garageaid-car-fixture.bin")
            find(By.text("File added on this phone."))
            find(By.text("garageaid-car-fixture.bin"))
            val store = CarFileStore(context, prefs.accountKey, car.id)
            val item = store.all().single()
            assertArrayEquals(bytes, store.file(item.id).readBytes())
            find(By.desc("Add note for garageaid-car-fixture.bin")).click()
            find(By.clazz("android.widget.EditText")).text = "Original ECU backup"
            tap("Save note"); find(By.text("Original ECU backup"))
            assertEquals("Original ECU backup", store.get(item.id).note)
            val document = CarFilesDocumentsProvider.document(prefs, car.id, item.id)
            assertEquals(document, android.provider.DocumentsContract.renameDocument(resolver, document, "before repair.bin"))
            find(By.text("before repair.bin")); find(By.text("Original ECU backup"))
            val root = android.provider.DocumentsContract.buildDocumentUri(CarFilesDocumentsProvider.AUTHORITY, CarFilesDocumentsProvider.folder(prefs, car.id))
            val otherRoot = android.provider.DocumentsContract.buildDocumentUri(CarFilesDocumentsProvider.AUTHORITY, CarFilesDocumentsProvider.folder(prefs, other.id))
            assertTrue(android.provider.DocumentsContract.isChildDocument(resolver, root, document))
            assertFalse(android.provider.DocumentsContract.isChildDocument(resolver, otherRoot, document))
            resolver.openInputStream(document)!!.use { assertArrayEquals(bytes, it.readBytes()) }
            assertTrue(CarFileStore(context, prefs.accountKey, other.id).all().isEmpty())
            shot("car-files-note")
            tap("Browse files")
            find(By.text("before repair.bin")); assertFalse(device.hasObject(By.text("Car files")))
            shot("car-files-system-browser")
            device.pressBack(); find(By.text("Car files"))
            // The provider supports folders and arbitrary writes from Android Files.
            val folder = requireNotNull(android.provider.DocumentsContract.createDocument(resolver, root, android.provider.DocumentsContract.Document.MIME_TYPE_DIR, "Invoices"))
            val nested = requireNotNull(android.provider.DocumentsContract.createDocument(resolver, folder, "text/plain", "receipt.txt"))
            resolver.openOutputStream(nested)!!.use { it.write("Paid".toByteArray()) }
            find(By.text("receipt.txt"))
            assertTrue(android.provider.DocumentsContract.isChildDocument(resolver, folder, nested))
            assertFalse(android.provider.DocumentsContract.isChildDocument(resolver, folder, document))
            assertTrue(android.provider.DocumentsContract.deleteDocument(resolver, folder))
            assertEquals(1, store.all().size)
            assertEquals("Original ECU backup", store.get(item.id).note)
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun phoneVideoRecordingExcludesScannerCameraOwnership() = fixture { prefs ->
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        kotlinx.coroutines.runBlocking {
            val cameraId = CameraSource.cameras(context).first().first
            var owner: androidx.lifecycle.LifecycleOwner? = null
            instrumentation.runOnMainSync {
                owner = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single() as androidx.lifecycle.LifecycleOwner
            }
            val recordingScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
            LocalLibrary(context, prefs).use { library ->
                val recorder = VideoRecorder(context, owner!!, library, cameraId, null, recordingScope, 5, 16, {})
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { recorder.start() }
                    try { CameraAccess.acquire().also { it() }; fail("Recording must exclude scanner acquisition") }
                    catch (error: IllegalStateException) { assertTrue(error.message!!.contains("camera is in use")) }
                } finally {
                    try { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.Main) { recorder.abort() } }
                    finally { recordingScope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
                }
                val release = CameraAccess.acquire()
                try {
                    val blocked = VideoRecorder(context, owner!!, library, cameraId, null, recordingScope, 5, 16, {})
                    try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { blocked.start() }; fail("Scanner ownership must exclude recording") }
                    catch (error: IllegalStateException) { assertTrue(error.message!!.contains("camera is in use")) }
                } finally { release() }
                CameraAccess.acquire().invoke()
            }
        }
    }

}
