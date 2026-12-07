package dev.bob.assistant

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
        assumeTrue(InstrumentationRegistry.getArguments().getString("bobDesignE2E")=="true")
        val context=instrumentation.targetContext
        val device=UiDevice.getInstance(instrumentation)
        val railMotionOnly=InstrumentationRegistry.getArguments().getString("bobDesignRailMotionOnly")=="true"
        if(railMotionOnly)device.setOrientationNatural()
        val storage=context.getSharedPreferences("bob",Context.MODE_PRIVATE)
        val original=storage.all.toMap()
        context.stopService(Intent(context,BobService::class.java));Thread.sleep(1200)
        var scenario:ActivityScenario<MainActivity>?=null
        val sample=File(context.cacheDir,"bob-design-sample.jpg")
        val screenshots=File(context.filesDir,"design-review").apply{mkdirs()}
        val prefix=InstrumentationRegistry.getArguments().getString("bobDesignPrefix").orEmpty()
        fun waitIdle(){instrumentation.waitForIdleSync();device.waitForIdle(1500);Thread.sleep(250)}
        fun clickText(text:String){val item=device.wait(Until.findObject(By.text(text)),5000);assertNotNull("Missing $text",item);item.click();waitIdle()}
        fun clickDescription(text:String){val item=device.wait(Until.findObject(By.desc(text)),5000);assertNotNull("Missing $text",item);item.click();waitIdle()}
        fun navigate(page:String){instrumentation.runOnMainSync{BobRuntime.state.update{it.copy(navigationRequest=NavigationRequest(page))}};waitIdle()}
        fun screenshot(name:String){waitIdle();scenario?.onActivity { it.window.decorView.invalidate() };Thread.sleep(900);assertTrue(device.takeScreenshot(File(screenshots,"$prefix$name.png")))}
        try {
            val prefs=BobPreferences(context)
            prefs.serverUrl="http://127.0.0.1:9";prefs.token="design-fixture-no-real-credentials-0000";prefs.source="";prefs.wanted=false;prefs.selectedDialog=null
            instrumentation.context.assets.open("bob-design-sample.png").use{input->sample.outputStream().use{input.copyTo(it)}}
            BobRuntime.state.value=BobState()
            scenario=ActivityScenario.launch(MainActivity::class.java)
            val sessions=listOf("generator" to "Проверка генератора","brakes" to "Передние тормоза","cooling" to "Система охлаждения","battery" to "Проверка аккумулятора").mapIndexed{index,(id,title)->LibraryDatabase.Session().apply{this.id=id;this.title=title;created=System.currentTimeMillis()-index*3600000L;closed=index==3}}
            val media=listOf("Разъём генератора","Генератор, общий вид","Проверка разъёма","Осмотр генератора").mapIndexed{index,title->LibraryDatabase.Media().apply{id="sample-$index";label=title;type="photo";created=System.currentTimeMillis()-index*60000;path=sample.path;status="ready";source="camera:0";session="generator"}}
            val history=listOf("user" to "Посмотри на разъём генератора","assistant" to "Фото получено. Покажите маркировку на корпусе крупнее.").mapIndexed{index,(who,body)->LibraryDatabase.Message().apply{id="message-$index";session="generator";role=who;text=body;status="sent";created=System.currentTimeMillis()}}
            instrumentation.runOnMainSync{BobRuntime.state.value=BobState(running=true,mode=ListeningMode.AWAKE,selectedDialog="generator",sessions=sessions,dialogPreviews=mapOf("generator" to "Покажите маркировку на корпусе крупнее.","brakes" to "Как проверить износ колодок?","cooling" to "Обсудили следы антифриза у патрубка."),media=media,history=history,status="Слушает",photoSource="camera:0",videoSource="camera:0")}
            if(railMotionOnly) {
                navigate("dialog")
                val keyboard=device.wait(Until.findObject(By.desc("Написать вопрос")),5000).visibleBounds
                Thread.sleep(2500)
                device.click(keyboard.centerX(),keyboard.centerY())
                Thread.sleep(800)
                assertNotNull(device.findObject(By.text("«Боб, текст»")))
                assertNull(device.findObject(By.desc("Вернуться к голосовым действиям")))
                device.swipe(device.displayWidth/2,keyboard.centerY(),device.displayWidth/2-220,keyboard.centerY(),15)
                waitIdle()
                device.dumpWindowHierarchy(File(screenshots,"${prefix}rail-settled.xml"))
                assertEquals("generator",BobRuntime.state.value.selectedDialog)
                assertNotNull(device.findObject(By.text("Проверка генератора")))
                screenshot("rail-settled")
                return
            }
            if(InstrumentationRegistry.getArguments().getString("bobDesignCaptureOnly")=="true") {
                listOf("dialog" to "conversation","configuration" to "configuration","sessions" to "dialogs","media" to "media","devices" to "devices").forEach{(route,name)->navigate(route);screenshot(name)}
                return
            }
            navigate("dialog");screenshot("conversation")
            assertNotNull(device.wait(Until.findObject(By.text("«Боб, спи»")),5000))
            clickDescription("Написать вопрос") // first tap focuses; never executes while moving
            assertNotNull(device.wait(Until.findObject(By.text("«Боб, текст»")),5000))
            clickDescription("Написать вопрос")
            screenshot("typing-attempt")
            device.dumpWindowHierarchy(File(screenshots,"typing-attempt.xml"))
            assertNotNull(device.wait(Until.findObject(By.desc("Вернуться к голосовым действиям")),5000))
            clickDescription("Вернуться к голосовым действиям")
            navigate("configuration");screenshot("configuration")
            clickText("Распознавание речи")
            assertNotNull(device.wait(Until.findObject(By.text("Через OpenAI (платно)")),5000))
            clickText("Отмена")
            assertEquals(TranscriptionEngine.VOSK,prefs.transcriptionEngine)
            clickText("Распознавание речи")
            instrumentation.runOnMainSync { BobRuntime.state.update { it.copy(activity=InteractionActivity.RECORDING) } }
            assertNotNull(device.wait(Until.findObject(By.text("Сначала завершите и сохраните видео.")),5000))
            clickText("Остановить и сохранить")
            assertTrue(BobRuntime.state.value.running)
            assertEquals(InteractionActivity.RECORDING,BobRuntime.state.value.activity)
            instrumentation.runOnMainSync { BobRuntime.state.update { it.copy(activity=InteractionActivity.IDLE) } }
            clickText("Отмена")
            clickText("Ограничения видео");clickText("Отмена")
            navigate("sessions");screenshot("dialogs")
            clickText("Завершённые");assertNotNull(device.wait(Until.findObject(By.text("Проверка аккумулятора")),5000));assertNull(device.findObject(By.text("Передние тормоза")))
            clickText("Открытые");assertNotNull(device.wait(Until.findObject(By.text("Передние тормоза")),5000))
            clickText("Новый диалог");clickText("Создать");assertNotNull(device.wait(Until.findObject(By.text("О чём поговорим?")),5000));clickText("Отмена")
            navigate("media");screenshot("media")
            clickText("Видео");assertNotNull(device.wait(Until.findObject(By.text("Нет файлов")),5000));clickText("Фото")
            clickText("Разъём генератора");screenshot("asset")
            assertNotNull(device.wait(Until.findObject(By.text("Прикрепление не отправляет файл")),5000))
            clickDescription("Действия с файлом");clickText("Удалить…")
            assertNotNull(device.wait(Until.findObject(By.textContains("Файл будет удалён с телефона")),5000));clickText("Отмена")
            assertTrue(sample.exists())
            clickDescription("Назад")
            navigate("devices");screenshot("devices")
            clickText("Источник видео");assertNotNull(device.wait(Until.findObject(By.text("Отключено")),5000));clickText("Отмена")
            navigate("dialog")
            scenario.recreate();waitIdle();assertNotNull(device.wait(Until.findObject(By.text("Проверка генератора")),5000))
        } finally {
            scenario?.close();context.stopService(Intent(context,BobService::class.java));Thread.sleep(600)
            sample.delete()
            val editor=storage.edit().clear()
            original.forEach{(key,value)->when(value){is String->editor.putString(key,value);is Boolean->editor.putBoolean(key,value);is Int->editor.putInt(key,value);is Long->editor.putLong(key,value);is Float->editor.putFloat(key,value);is Set<*>->editor.putStringSet(key,value.filterIsInstance<String>().toSet())}}
            assertTrue(editor.commit());BobRuntime.state.value=BobState()
            if(railMotionOnly)device.unfreezeRotation()
        }
    }
}
