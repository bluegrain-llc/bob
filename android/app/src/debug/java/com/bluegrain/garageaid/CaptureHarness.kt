package com.bluegrain.garageaid

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.app.NotificationCompat

/** Debug-only, non-exported capture harness: no microphone, backend, or speech mocking. */
internal object CaptureHarness {
    @Volatile var source: ScreenSource? = null
    @Volatile var projection: MediaProjection? = null
    @Volatile var ended = false
    val color = mutableIntStateOf(android.graphics.Color.RED)
}
class CaptureHarnessActivity : ComponentActivity() {
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        check(it.resultCode == Activity.RESULT_OK && it.data != null)
        startForegroundService(Intent(this, CaptureHarnessService::class.java).putExtra("projection", it.data))
    }
    override fun onCreate(state: android.os.Bundle?) {
        super.onCreate(state)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { Box(Modifier.fillMaxSize().background(Color(CaptureHarness.color.intValue))) { Text(intent.getStringExtra("fixtureLabel") ?: "Проверка захвата экрана") } }
        if (state == null && !intent.getBooleanExtra("visualOnly", false)) {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent()
            consent.launch(intent)
        }
    }
}
class CaptureHarnessService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("garageaid-capture-test", "Проверка экрана", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, NotificationCompat.Builder(this, "garageaid-capture-test").setSmallIcon(R.drawable.ic_garageaid).setContentTitle("Проверка захвата экрана").build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val data = if (Build.VERSION.SDK_INT >= 33) intent!!.getParcelableExtra("projection", Intent::class.java) else @Suppress("DEPRECATION") intent!!.getParcelableExtra<Intent>("projection")
        val projection = checkNotNull(getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, checkNotNull(data)))
        CaptureHarness.projection = projection
        CaptureHarness.source = ScreenSource(this, projection) { CaptureHarness.ended = true; android.os.Handler(mainLooper).post { stopSelf() } }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        CaptureHarness.source?.close(); CaptureHarness.source = null; CaptureHarness.projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
