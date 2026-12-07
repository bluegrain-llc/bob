package dev.bob.assistant

import java.util.UUID

enum class ListeningMode { ASLEEP, AWAKE }
enum class InteractionActivity { IDLE, THINKING, SPEAKING, RECORDING, FINALIZING }
enum class LocalCommand { WAKE, SLEEP, CANCEL, PHOTO, VIDEO_START, VIDEO_STOP, CONFIGURATION, TEXT, DEVICES, DIALOGS, MEDIA, SETTINGS }
data class RoutedCommand(val command: LocalCommand, val remainder: String = "")

/** Match entire commands. Embedded, hypothetical and negated requests are ordinary speech. */
object CommandRouter {
    fun normalized(text: String) = text.lowercase().replace('ё', 'е').replace(Regex("[^а-яa-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
    fun route(text: String, awake: Boolean): RoutedCommand? {
        val words = normalized(text)
        if (words == "боб проснись" || words.startsWith("боб проснись ")) return RoutedCommand(LocalCommand.WAKE, words.removePrefix("боб проснись").trim())
        if (!awake) return null
        val plain = words.removePrefix("боб ")
        val command = when (plain) {
            "спи", "засни" -> LocalCommand.SLEEP
            "отмена", "отмени" -> LocalCommand.CANCEL
            "фото", "сделай фото", "сфотографируй" -> LocalCommand.PHOTO
            "видео", "начни запись видео", "запиши видео" -> LocalCommand.VIDEO_START
            "стоп видео", "останови запись", "останови запись видео", "закончи запись" -> LocalCommand.VIDEO_STOP
            "настройка", "настройки" -> LocalCommand.CONFIGURATION
            "текст" -> LocalCommand.TEXT
            "устройства" -> LocalCommand.DEVICES
            "диалоги" -> LocalCommand.DIALOGS
            "медиа" -> LocalCommand.MEDIA
            "конфигурация" -> LocalCommand.SETTINGS
            else -> null
        }
        if (command != null) return RoutedCommand(command)
        return null
    }
    fun stripWake(text: String) = text.replace(Regex("(?i)^\\s*боб[ ,.!]*проснись[ ,.!]*"), "").trim()
}

/** All methods run on the service's Main dispatcher, including UI and voice callbacks. */
class InteractionCoordinator(initialSelection: String? = null, initialRevision: Long = 0) {
    var mode = ListeningMode.ASLEEP; private set
    var activity = InteractionActivity.IDLE; private set
    var selected: String? = initialSelection; private set
    var revision: Long = initialRevision; private set
    var confirmation: Confirmation? = null; private set
    data class Confirmation(val id: String = UUID.randomUUID().toString(), val kind: String, val targets: List<String>, val revision: Long, val expiresAt: Long)
    fun wake() { mode = ListeningMode.AWAKE }
    fun sleep() { mode = ListeningMode.ASLEEP; invalidate() }
    fun cancel() = invalidate()
    private fun invalidate() { revision++; confirmation = null; activity = InteractionActivity.IDLE }
    fun select(id: String?) { invalidate(); selected = id }
    fun activity(value: InteractionActivity) { activity = value }
    fun preview(kind: String, targets: List<String>, now: Long): Confirmation {
        require(targets.isNotEmpty())
        return Confirmation(kind = kind, targets = targets.distinct(), revision = revision, expiresAt = now + 30_000).also { confirmation = it }
    }
    fun confirm(now: Long): Confirmation? {
        val saved = confirmation; confirmation = null
        return saved?.takeIf { it.revision == revision && it.expiresAt >= now && mode == ListeningMode.AWAKE }
    }
    fun accepts(id: String, expectedRevision: Long) = mode == ListeningMode.AWAKE && selected == id && revision == expectedRevision
}

/** Sample-relative interval muting keeps length and A/V synchronization unchanged. */
object ControlAudioCleanup {
    fun startSample(utteranceStart: Long, recordingStart: Long): Long = (utteranceStart - recordingStart - 3200).coerceAtLeast(0)
    fun mute(chunk: ShortArray, offset: Long, from: Long?, through: Long = Long.MAX_VALUE) {
        if (from == null) return
        val start = (from - offset).coerceIn(0, chunk.size.toLong()).toInt()
        val end = (through - offset).coerceIn(0, chunk.size.toLong()).toInt()
        if (end > start) java.util.Arrays.fill(chunk, start, end, 0.toShort())
    }
}

/** Retain a control's first sample across Vosk endpoints during deliberately slow speech. */
class RecordingControls {
    data class Match(val command: RoutedCommand, val start: Long)
    private var pending = ""
    private var first = 0L
    private var until = 0L
    private var uncertainStart: Long? = null
    private var uncertainUntil = 0L
    private val phrases = listOf("боб стоп видео", "стоп видео", "боб останови запись", "боб останови запись видео", "боб закончи запись", "боб спи", "боб отмена", "останови запись", "останови запись видео", "спи", "отмена")
    fun reset() { pending = ""; first = 0; until = 0; uncertainStart = null; uncertainUntil = 0 }
    fun feed(text: String, start: Long, end: Long): Match? {
        val words = CommandRouter.normalized(text)
        if (end > until) pending = ""
        if (end > uncertainUntil) uncertainStart = null
        if (words.isEmpty()) {
            if (uncertainStart == null && pending.isEmpty()) { uncertainStart = start; uncertainUntil = end + 15 * 16000 }
            return null
        }
        val joined = if (pending.isEmpty()) words else "$pending $words"
        val command = CommandRouter.route(joined, true)
        if (command?.command in setOf(LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP)) {
            val detectedStart = if (pending.isEmpty()) start else first
            val result = Match(command!!, minOf(detectedStart, uncertainStart ?: detectedStart)); reset(); return result
        }
        if (phrases.any { it.startsWith("$joined ") }) {
            if (pending.isEmpty()) first = start
            pending = joined; until = end + 15 * 16000
            if (joined.startsWith("боб")) uncertainStart = null
        } else {
            pending = ""
            // An isolated name can be decoded as an unrelated syllable. Retain its
            // sample boundary until the next complete control, never as a trigger.
            if (words.split(' ').size == 1) { uncertainStart = start; uncertainUntil = end + 15 * 16000 }
            else { uncertainStart = null; uncertainUntil = 0 }
        }
        return null
    }
}
