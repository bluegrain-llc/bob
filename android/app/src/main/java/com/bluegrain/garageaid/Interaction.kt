package com.bluegrain.garageaid

import java.util.UUID

enum class ListeningMode { ASLEEP, AWAKE }
enum class InteractionActivity { IDLE, THINKING, SPEAKING, RECORDING, FINALIZING }
enum class LocalCommand { WAKE, SLEEP, CANCEL, PHOTO, VIDEO_START, VIDEO_STOP, CONFIGURATION, TEXT, DEVICES, OBD, DIALOGS, MEDIA, SETTINGS }
data class RoutedCommand(val command: LocalCommand, val remainder: String = "")

/** Match entire commands. Embedded, hypothetical and negated requests are ordinary speech. */
object CommandRouter {
    fun normalized(text: String) = text.lowercase(java.util.Locale.ROOT).replace('ё', 'е').replace(Regex("[^а-яa-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
    val phrases = linkedMapOf(
        "sleep" to LocalCommand.SLEEP, "go to sleep" to LocalCommand.SLEEP, "cancel" to LocalCommand.CANCEL,
        "photo" to LocalCommand.PHOTO, "take a photo" to LocalCommand.PHOTO, "take photo" to LocalCommand.PHOTO, "take a picture" to LocalCommand.PHOTO,
        "video" to LocalCommand.VIDEO_START, "start recording" to LocalCommand.VIDEO_START, "start recording video" to LocalCommand.VIDEO_START, "record video" to LocalCommand.VIDEO_START,
        "stop video" to LocalCommand.VIDEO_STOP, "stop recording" to LocalCommand.VIDEO_STOP, "stop recording video" to LocalCommand.VIDEO_STOP,
        "setup" to LocalCommand.CONFIGURATION, "configure" to LocalCommand.CONFIGURATION, "text" to LocalCommand.TEXT,
        "devices" to LocalCommand.DEVICES, "conversations" to LocalCommand.DIALOGS, "media" to LocalCommand.MEDIA, "settings" to LocalCommand.SETTINGS,
        "obd" to LocalCommand.OBD, "obd setup" to LocalCommand.OBD, "connect obd dongle" to LocalCommand.OBD,
        "connect my dongle" to LocalCommand.OBD, "connect to dongle" to LocalCommand.OBD,
        "connect to the dongle" to LocalCommand.OBD, "connect dongle" to LocalCommand.OBD,
    )
    fun route(text: String, awake: Boolean, helperName: String = AssistantName.DEFAULT): RoutedCommand? {
        val words = normalized(text)
        val name = normalized(helperName)
        val wake = "$name wake up"
        if (words == wake || words.startsWith("$wake ")) return RoutedCommand(LocalCommand.WAKE, stripWake(text, helperName))
        if (!awake) return null
        return phrases[words.removePrefix("$name ")]?.let { RoutedCommand(it) }
    }
    fun stripWake(text: String, helperName: String = AssistantName.DEFAULT): String {
        val separator = "[^а-яa-z0-9]+"
        val name = normalized(helperName).split(' ').joinToString(separator) { Regex.escape(it) }
        val prefix = Regex("^[^а-яa-z0-9]*$name${separator}wake${separator}up(?![а-яa-z0-9])(?:\\s|[,!]|\\.(?![0-9]))*", RegexOption.IGNORE_CASE)
        return text.replaceFirst(prefix, "").trim()
    }
    /** Extract the original diagnostic question following a standalone English "and". */
    fun forwardedQuestion(text: String, helperName: String = AssistantName.DEFAULT): String? {
        val body = serverText(text, helperName)
        return Regex("(?<![\\p{L}\\p{N}])and(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            .find(body)?.let { body.substring(it.range.last + 1).trim() }
    }
    /** Keep explicit consent compatible with servers that know only the original name suggestions. */
    fun serverText(text: String, helperName: String): String {
        val words = normalized(text)
        val body = words.removePrefix("${normalized(helperName)} ")
        if (body == "apply settings" || body == "confirm deletion") return body
        if (body.startsWith("send ") || body.startsWith("forward ")) {
            val name = normalized(helperName).split(' ').joinToString("[^а-яa-z0-9]+") { Regex.escape(it) }
            return text.replaceFirst(Regex("^[^а-яa-z0-9]*$name(?:[^а-яa-z0-9]+|$)", RegexOption.IGNORE_CASE), "").trim()
        }
        return text
    }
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
class RecordingControls(private val helperName: String = AssistantName.DEFAULT) {
    data class Match(val command: RoutedCommand, val start: Long)
    private var pending = ""
    private var first = 0L
    private var until = 0L
    private var uncertainStart: Long? = null
    private var uncertainUntil = 0L
    private val phrases = CommandRouter.phrases.filterValues { it in setOf(LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP) }.keys.flatMap { listOf(it, "${CommandRouter.normalized(helperName)} $it") }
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
        val command = CommandRouter.route(joined, true, helperName)
        if (command?.command in setOf(LocalCommand.SLEEP, LocalCommand.CANCEL, LocalCommand.VIDEO_STOP)) {
            val detectedStart = if (pending.isEmpty()) start else first
            val result = Match(command!!, minOf(detectedStart, uncertainStart ?: detectedStart)); reset(); return result
        }
        if (phrases.any { it.startsWith("$joined ") }) {
            if (pending.isEmpty()) first = start
            pending = joined; until = end + 15 * 16000
            if (joined.startsWith(CommandRouter.normalized(helperName))) uncertainStart = null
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
