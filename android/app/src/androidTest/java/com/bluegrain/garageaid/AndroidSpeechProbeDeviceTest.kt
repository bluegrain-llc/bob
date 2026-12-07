package com.bluegrain.garageaid

import android.content.Intent
import android.os.Build
import android.speech.*
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in capability query only; never opens a microphone or uploads audio. */
class AndroidSpeechProbeDeviceTest {
    @Test fun queryEnglishRecognitionSupport() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidAndroidProbe") == "true")
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (offline in listOf(true, false)) {
            if (offline && !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                Log.i("GarageAidAndroidProbe", "offline=true available=false"); continue
            }
            var engine: SpeechRecognizer? = null
            try {
                val result = CompletableDeferred<String>()
                withContext(Dispatchers.Main) {
                    engine = if (offline) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                    engine!!.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
                        override fun onSupportResult(support: RecognitionSupport) {
                            result.complete("installed=${support.installedOnDeviceLanguages}; pending=${support.pendingOnDeviceLanguages}; supported=${support.supportedOnDeviceLanguages}; online=${support.onlineLanguages}")
                        }
                        override fun onError(error: Int) { result.complete("error=$error") }
                    })
                }
                Log.i("GarageAidAndroidProbe", "offline=$offline ${withTimeout(15_000) { result.await() }}")
            } finally { withContext(Dispatchers.Main) { engine?.destroy() } }
        }
    }
}
