package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.update
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Opt-in UI acceptance with an isolated account and fabricated records, never private media. */
class DesignDeviceTest {
    @Test fun approvedScreensNavigateAndKeepSettingsExplicit() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidDesignE2E")=="true")
        val context=instrumentation.targetContext
        val device=UiDevice.getInstance(instrumentation)
        val railMotionOnly=InstrumentationRegistry.getArguments().getString("garageaidDesignRailMotionOnly")=="true"
        if(railMotionOnly)device.setOrientationNatural()
        val storage=context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val original=storage.all.toMap()
        context.stopService(Intent(context,GarageAidService::class.java));Thread.sleep(1200)
        var scenario:ActivityScenario<MainActivity>?=null
        val sample=File(context.cacheDir,"garageaid-design-sample.jpg")
        val screenshots=File(context.filesDir,"design-review").apply{mkdirs()}
        val prefix=InstrumentationRegistry.getArguments().getString("garageaidDesignPrefix").orEmpty()
        fun waitIdle(){instrumentation.waitForIdleSync();device.waitForIdle(1500);Thread.sleep(250)}
        fun clickText(text:String){val item=device.wait(Until.findObject(By.text(text)),5000);assertNotNull("Missing $text",item);item.click();waitIdle()}
        fun clickDescription(text:String){val item=device.wait(Until.findObject(By.desc(text)),5000);assertNotNull("Missing $text",item);item.click();waitIdle()}
        fun navigate(page:String){instrumentation.runOnMainSync{GarageAidRuntime.state.update{it.copy(navigationRequest=NavigationRequest(page))}};waitIdle()}
        fun screenshot(name:String){waitIdle();scenario?.onActivity { it.window.decorView.invalidate() };Thread.sleep(900);assertTrue(device.takeScreenshot(File(screenshots,"$prefix$name.png")))}
        try {
            val prefs=GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
            prefs.finishSetup()
            prefs.serverUrl="http://127.0.0.1:9";prefs.token="design-fixture-no-real-credentials-0000";prefs.source="";prefs.wanted=false;prefs.selectedDialog=null
            instrumentation.context.assets.open("garageaid-design-sample.png").use{input->sample.outputStream().use{input.copyTo(it)}}
            GarageAidRuntime.state.value=GarageAidState()
            scenario=ActivityScenario.launch(MainActivity::class.java)
            val sessions=listOf("generator" to "Alternator check","brakes" to "Front brakes","cooling" to "Cooling system","battery" to "Battery check").mapIndexed{index,(id,title)->LibraryDatabase.Session().apply{this.id=id;this.title=title;created=System.currentTimeMillis()-index*3600000L;closed=index==3}}
            val media=listOf("Alternator connector","Alternator overview","Connector check","Alternator inspection").mapIndexed{index,title->LibraryDatabase.Media().apply{id="sample-$index";label=title;type="photo";created=System.currentTimeMillis()-index*60000;path=sample.path;status="ready";source="camera:0";session="generator"}}
            val history=listOf("user" to "Look at the alternator connector","assistant" to "Photo received. Show a closer view of the housing label.").mapIndexed{index,(who,body)->LibraryDatabase.Message().apply{id="message-$index";session="generator";role=who;text=body;status="sent";created=System.currentTimeMillis()}}
            instrumentation.runOnMainSync{GarageAidRuntime.state.value=GarageAidState(running=true,mode=ListeningMode.AWAKE,selectedDialog="generator",sessions=sessions,dialogPreviews=mapOf("generator" to "Show a closer view of the housing label.","brakes" to "How do I check pad wear?","cooling" to "Discussed coolant traces near the hose."),media=media,history=history,status="Listening",photoSource="camera:0",videoSource="camera:0")}
            if(railMotionOnly) {
                navigate("dialog")
                val keyboard=device.wait(Until.findObject(By.desc("Type a question")),5000).visibleBounds
                Thread.sleep(2500)
                device.click(keyboard.centerX(),keyboard.centerY())
                Thread.sleep(800)
                val hint=device.findObject(By.text("«Garage Aid, text»"))
                assertNotNull(hint)
                val hintShownAt=android.os.SystemClock.elapsedRealtime()
                val focusedBounds=device.findObject(By.desc("Type a question")).visibleBounds
                val messageBounds=device.findObject(By.text("Look at the alternator connector")).visibleBounds
                val conversationBounds=device.findObject(By.text("Look at the alternator connector")).parent.visibleBounds
                assertTrue("Hint must sit above the action strip",hint.visibleBounds.bottom<focusedBounds.top)
                assertTrue("Hint must overlay the conversation",android.graphics.Rect.intersects(conversationBounds,hint.visibleBounds))
                assertTrue(device.takeScreenshot(File(screenshots,"${prefix}rail-hint.png")))
                Thread.sleep(1500)
                instrumentation.runOnMainSync{GarageAidRuntime.state.update{it.copy(transcript="Unrelated speech update")}}
                assertNotNull("Hint must remain visible during its five-second lifetime",device.findObject(By.text("«Garage Aid, text»")))
                assertTrue("Hint must expire without unrelated updates restarting its timer",device.wait(Until.gone(By.text("«Garage Aid, text»")),4000))
                assertTrue("Hint must not expire early",android.os.SystemClock.elapsedRealtime()-hintShownAt>=3500)
                assertEquals("Dismissing the hint must not move the strip",focusedBounds,device.findObject(By.desc("Type a question")).visibleBounds)
                assertEquals("Dismissing the hint must not move dialog text",messageBounds,device.findObject(By.text("Look at the alternator connector")).visibleBounds)
                assertEquals("Dismissing the hint must not resize the conversation",conversationBounds,device.findObject(By.text("Look at the alternator connector")).parent.visibleBounds)
                assertTrue(device.takeScreenshot(File(screenshots,"${prefix}rail-hint-dismissed.png")))
                assertNull(device.findObject(By.desc("Return to voice actions")))
                device.swipe(device.displayWidth/2,keyboard.centerY(),device.displayWidth/2-220,keyboard.centerY(),15)
                waitIdle()
                assertNotNull("Changing the focused action must show a fresh hint",device.wait(Until.findObject(By.text("«Choose from Android Files»")),2000))
                device.dumpWindowHierarchy(File(screenshots,"${prefix}rail-settled.xml"))
                assertEquals("generator",GarageAidRuntime.state.value.selectedDialog)
                assertNotNull(device.findObject(By.text("Look at the alternator connector")))
                assertNull(device.findObject(By.text("Menu")))
                screenshot("rail-settled")
                return
            }
            if(InstrumentationRegistry.getArguments().getString("garageaidDesignCaptureOnly")=="true") {
                listOf("dialog" to "conversation","configuration" to "configuration","sessions" to "dialogs","devices" to "devices").forEach{(route,name)->
                    navigate(route);screenshot(name)
                    if(route=="dialog") {
                        clickDescription("Open navigation menu");screenshot("navigation-menu")
                        assertNotNull(device.findObject(By.text("GarageAid listening")))
                        assertNotNull(device.findObject(By.text("Stop GarageAid")))
                        clickDescription("Close navigation menu")
                    }
                }
                return
            }
            navigate("dialog")
            assertNotNull(device.wait(Until.findObject(By.text("«Garage Aid, sleep»")),5000))
            assertNull(device.findObject(By.text("Alternator check")))
            assertNull(device.findObject(By.desc("GarageAid actions")))
            assertNull(device.findObject(By.desc("Devices")))
            assertNull(device.findObject(By.desc("Media")))
            assertNull(device.findObject(By.desc("Dialogs")))
            screenshot("conversation")
            // Conversation swipes open navigation; the separately tested strip never does.
            device.swipe(device.displayWidth*3/4,device.displayHeight/3,device.displayWidth/4,device.displayHeight/3,20)
            assertNotNull(device.wait(Until.findObject(By.text("Menu")),3000))
            assertNull(device.findObject(By.text("«Garage Aid, sleep»")))
            screenshot("navigation-menu")
            device.pressBack();waitIdle()
            assertNull(device.findObject(By.text("Menu")))
            assertEquals("generator",GarageAidRuntime.state.value.selectedDialog)
            clickDescription("Open navigation menu")
            device.click(device.displayWidth/12,device.displayHeight/2)
            waitIdle();assertNull(device.findObject(By.text("Menu")))
            clickDescription("Open navigation menu");clickDescription("Close navigation menu")
            assertNull(device.findObject(By.text("Menu")))
            clickDescription("Open navigation menu")
            device.swipe(device.displayWidth/2,device.displayHeight/3,device.displayWidth*9/10,device.displayHeight/3,20)
            waitIdle();assertNull(device.findObject(By.text("Menu")))
            listOf("Dialogs","Devices","Settings").forEach { destination ->
                clickDescription("Open navigation menu");clickText(destination)
                assertNull(device.findObject(By.text("Menu")))
                assertNotNull(device.findObject(By.text(destination)))
                assertEquals("generator",GarageAidRuntime.state.value.selectedDialog)
                device.pressBack();waitIdle()
            }
            clickDescription("Open navigation menu")
            assertNotNull(device.findObject(By.text("GarageAid listening")))
            assertNotNull(device.findObject(By.text("Stop GarageAid")))
            device.pressBack();waitIdle()
            clickDescription("Type a question") // first tap focuses; never executes while moving
            assertNotNull(device.wait(Until.findObject(By.text("«Garage Aid, text»")),5000))
            clickDescription("Type a question")
            screenshot("typing-attempt")
            device.dumpWindowHierarchy(File(screenshots,"typing-attempt.xml"))
            assertNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")),5000))
            device.pressBack();waitIdle()
            device.pressBack();waitIdle()
            navigate("configuration");screenshot("configuration")
            clickText("Speech recognition")
            assertNotNull(device.wait(Until.findObject(By.text("OpenAI (paid)")),5000))
            clickText("Cancel")
            assertEquals(TranscriptionEngine.VOSK,prefs.transcriptionEngine)
            clickText("Speech recognition")
            instrumentation.runOnMainSync { GarageAidRuntime.state.update { it.copy(activity=InteractionActivity.RECORDING) } }
            assertNotNull(device.wait(Until.findObject(By.text("Stop and save the video first.")),5000))
            clickText("Stop and save")
            assertTrue(GarageAidRuntime.state.value.running)
            assertEquals(InteractionActivity.RECORDING,GarageAidRuntime.state.value.activity)
            instrumentation.runOnMainSync { GarageAidRuntime.state.update { it.copy(activity=InteractionActivity.IDLE) } }
            clickText("Cancel")
            clickText("Video limits");clickText("Cancel")
            navigate("sessions");screenshot("dialogs")
            clickText("Closed");assertNotNull(device.wait(Until.findObject(By.text("Battery check")),5000));assertNull(device.findObject(By.text("Front brakes")))
            clickText("Open");assertNotNull(device.wait(Until.findObject(By.text("Front brakes")),5000))
            clickText("New dialog");clickText("Create");assertNotNull(device.wait(Until.findObject(By.text("What are we working on?")),5000));clickText("Cancel")
            // Android Files management and document picking have their own native acceptance test.
            navigate("devices");screenshot("devices")
            clickText("Video source");assertNotNull(device.wait(Until.findObject(By.text("Disabled")),5000));clickText("Cancel")
            navigate("dialog")
            scenario.recreate();waitIdle();assertNotNull(device.wait(Until.findObject(By.text("Look at the alternator connector")),5000))
            assertNull(device.findObject(By.desc("GarageAid actions")))
        } finally {
            scenario?.close();context.stopService(Intent(context,GarageAidService::class.java));Thread.sleep(600)
            sample.delete()
            val editor=storage.edit().clear()
            original.forEach{(key,value)->when(value){is String->editor.putString(key,value);is Boolean->editor.putBoolean(key,value);is Int->editor.putInt(key,value);is Long->editor.putLong(key,value);is Float->editor.putFloat(key,value);is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())}}
            assertTrue(editor.commit());GarageAidRuntime.state.value=GarageAidState()
            if(railMotionOnly)device.unfreezeRotation()
        }
    }
}
