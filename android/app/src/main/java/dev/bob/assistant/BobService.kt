package dev.bob.assistant

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

class BobService : LifecycleService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: BobPreferences
    private var source: VisualSource? = null
    private var speaker: RussianSpeaker? = null
    private var voice: VoiceEngine? = null
    private var backend: BackendClient? = null
    private var frame: Deferred<VisualFrame>? = null
    private var starting = false
    private var transcriptionEngine = TranscriptionEngine.VOSK
    private var wakeLock: PowerManager.WakeLock? = null
    override fun onCreate() {
        super.onCreate()
        prefs = BobPreferences(this)
    }
    @android.annotation.SuppressLint("WakelockTimeout") // Continuous foreground listening; onDestroy always releases it.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == STOP) {
            prefs.wanted = false
            BobRuntime.state.update { it.copy(status = "Боб остановлен", running = false, needsResume = true) }
            stopSelf(); return START_NOT_STICKY
        }
        if (starting || BobRuntime.state.value.running) return START_NOT_STICKY
        starting = true
        transcriptionEngine = prefs.transcriptionEngine
        try {
            val screen = prefs.source == "screen"
            val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or if (screen) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(1, notification(), types)
            BobRuntime.state.update { it.copy(running = true, needsResume = false, voiceMissing = false, status = "Подготовка русского голоса…") }
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bob:listening").apply { acquire() }
            scope.launch {
                try {
                    val talker = RussianSpeaker(this@BobService).also { speaker = it }
                    try { talker.initialize() } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        BobRuntime.state.update { it.copy(voiceMissing = true) }; throw e
                    }
                    if (transcriptionEngine == TranscriptionEngine.ANDROID) {
                        BobRuntime.status("Проверяю русский язык Android…")
                        val availability = AndroidSpeechTranscriber.availability(this@BobService)
                        check(availability.ready) { availability.message }
                    }
                    BobRuntime.status("Подготовка изображения…")
                    source = if (screen) {
                        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(PROJECTION, Intent::class.java) else @Suppress("DEPRECATION") intent?.getParcelableExtra(PROJECTION)
                        check(data != null) { "Трансляция экрана завершена. Нажмите «Продолжить» и разрешите доступ заново" }
                        val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
                        ScreenSource(this@BobService, checkNotNull(projection) { "Android не разрешил трансляцию экрана" }) { scope.launch { fail("Трансляция экрана завершена. Нажмите «Продолжить»") } }
                    } else CameraSource.open(this@BobService, this@BobService, prefs.source,
                        onFrame = { bitmap -> BobRuntime.state.update { it.copy(preview = bitmap) } },
                        onLost = { scope.launch { fail("Камера недоступна. Проверьте подключение и нажмите «Продолжить»") } })
                    backend = BackendClient(prefs)
                    BobRuntime.status("Загрузка русской модели…")
                    val engine = VoiceEngine(this@BobService, scope,
                        onTrigger = { scope.launch { BobRuntime.status("Слушаю вопрос…"); frame = scope.async { source!!.capture() } } },
                        onClip = { clip -> scope.launch { process(clip) } },
                        onError = { message -> scope.launch { fail(message) } },
                        onAudioLevel = { level -> BobRuntime.state.update { it.copy(audioLevel = level) } },
                        localTranscription = transcriptionEngine == TranscriptionEngine.VOSK,
                        onTranscribing = { scope.launch { BobRuntime.status("Распознаю вопрос на телефоне…") } })
                    voice = engine
                    engine.start()
                    delay(300)
                    BobRuntime.status("Скажите: «Боб, смотри» и задайте вопрос")
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    fail(e.russianMessage("Не удалось запустить Боба. Проверьте разрешения и нажмите «Продолжить»"))
                }
            }
        } catch (e: Exception) { fail("Не удалось запустить запись. Разрешите микрофон и камеру, затем нажмите «Продолжить»") }
        return START_NOT_STICKY
    }
    private suspend fun process(clip: VoiceClip) {
        voice?.pause()
        try {
            val transcript = when (transcriptionEngine) {
                TranscriptionEngine.VOSK -> checkNotNull(clip.localTranscript) { "Не получен результат Vosk. Повторите вопрос" }.getOrThrow()
                TranscriptionEngine.ANDROID -> {
                    BobRuntime.status("Распознаю вопрос на устройстве Android…")
                    AndroidSpeechTranscriber.transcribe(this, clip.wav)
                }
                TranscriptionEngine.OPENAI -> null
            }
            if (transcript != null) BobRuntime.state.update { it.copy(transcript = transcript, answer = "", status = "Готовлю ответ…") }
            else BobRuntime.status("Распознаю вопрос через OpenAI и готовлю ответ…")
            val image = checkNotNull(frame) { "Не удалось получить изображение. Повторите вопрос" }.await()
            val response = if (transcript != null) backend!!.ask(transcript, image) else backend!!.ask(clip.wav, image)
            BobRuntime.state.update { it.copy(transcript = response.transcript, answer = response.answer, status = "Отвечаю…") }
            speaker!!.speak(response.answer)
            delay(500) // Drain acoustic tail before clearing the recognizer and its pre-roll.
            BobRuntime.status("Скажите: «Боб, смотри» и задайте вопрос")
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            BobRuntime.status(e.russianMessage("Не удалось ответить. Проверьте сервер и повторите вопрос"))
            delay(500)
        } finally { frame?.cancel(); frame = null; if (scope.isActive) voice?.resume() }
    }
    private fun fail(message: String) {
        BobRuntime.state.update { it.copy(running = false, needsResume = true, status = message) }
        voice?.pause()
        stopSelf()
    }
    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("bob", "Боб слушает", NotificationManager.IMPORTANCE_LOW))
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, BobService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, "bob").setSmallIcon(dev.bob.assistant.R.drawable.ic_bob).setContentTitle("Боб готов помочь")
            .setContentText("Скажите: «Боб, смотри»").setContentIntent(activity).addAction(0, "Остановить", stop).setOngoing(true).build()
    }
    override fun onDestroy() {
        scope.cancel()
        voice?.close(); voice = null
        frame?.cancel(); frame = null
        source?.close(); source = null
        speaker?.close(); speaker = null
        backend?.close(); backend = null
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        BobRuntime.state.update { it.copy(running = false, needsResume = true, preview = null, audioLevel = 0f) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    companion object {
        const val STOP = "dev.bob.assistant.STOP"
        const val PROJECTION = "projection"
    }
}
