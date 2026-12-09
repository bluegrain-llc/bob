package com.bluegrain.garageaid

import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Acquisition is text evidence only; it never proves installed vehicle or ECU identity. */
internal object VinText {
    private val syntax = Regex("[A-HJ-NPR-Z0-9]{17}")
    fun normalize(value: String): String = value.uppercase(Locale.ROOT).filterNot(Char::isWhitespace)
    fun valid(value: String) = syntax.matches(value)
    fun warning(value: String): String? {
        if (!valid(value)) return "Use 17 letters and digits. I, O and Q are not used. Review uncertain characters."
        val alphabet = "ABCDEFGHJKLMNPRSTUVWXYZ"
        val values = intArrayOf(1,2,3,4,5,6,7,8,1,2,3,4,5,7,9,2,3,4,5,6,7,8,9)
        val weights = intArrayOf(8,7,6,5,4,3,2,10,0,9,8,7,6,5,4,3,2)
        val sum = value.indices.sumOf { i -> (value[i].digitToIntOrNull() ?: values[alphabet.indexOf(value[i])]) * weights[i] }
        val expected = if (sum % 11 == 10) 'X' else ('0'.code + sum % 11).toChar()
        return if (value[8] != expected) "Check digit does not match the US calculation. Market applicability is unknown; review the VIN before using it." else null
    }
    // Whitespace may surround a VIN, but never take an arbitrary 17-character slice of longer text.
    fun candidates(lines: List<String>): Set<String> = lines.map(::normalize)
        .filter { it.length == 17 && it.all(Char::isLetterOrDigit) }.toSet()
    private val words = ("alpha bravo charlie delta echo foxtrot golf hotel india juliett kilo lima mike november oscar papa quebec romeo sierra tango uniform victor whiskey xray yankee zulu")
        .split(' ').mapIndexed { index, word -> word to ('A'.code + index).toChar() }.toMap() +
        ("zero one two three four five six seven eight nine").split(' ').mapIndexed { index, word -> word to ('0'.code + index).toChar() }.toMap() +
        mapOf("juliet" to 'J', "whisky" to 'W')
    val spokenWords: List<String> get() = words.keys.toList() + ('a'..'z').map(Char::toString)
    fun dictated(text: String): String? {
        val tokens = text.lowercase(Locale.ROOT).trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        if (tokens.isEmpty()) return null
        return tokens.map { word -> words[word] ?: word.singleOrNull()?.takeIf { it.isLetterOrDigit() }?.uppercaseChar() ?: return null }.joinToString("")
    }
}

/** Distinct fresh frames must agree; a repeated callback is not another observation. */
internal class VinStability {
    private var candidate: String? = null
    private var first = 0L
    private var last = -1L
    private var count = 0
    private var delivered = false
    fun observe(lines: List<String>, quality: Boolean, time: Long): String? {
        if (delivered || time <= last) return null
        val gap = last >= 0 && time - last > 1200
        last = time
        val options = VinText.candidates(lines)
        val next = options.singleOrNull()?.takeIf(VinText::valid)
        if (!quality || next == null) { candidate = null; count = 0; return null }
        if (next != candidate || gap) { candidate = next; first = time; count = 1 } else count++
        if (count >= 3 && time - first >= 600) { delivered = true; return next }
        return null
    }
}

/** One physical camera owner across foreground scanning and assistant capture/recording. */
internal object CameraAccess {
    const val busy = "The camera is in use. Pause scanning or finish the current capture or recording, then try again."
    const val releaseFailed = "Camera release did not finish. Reconnect the camera and try again."
    private var owner: Lease? = null
    class Lease internal constructor() : () -> Unit {
        internal var closing = false
        internal val ended = kotlinx.coroutines.CompletableDeferred<Unit>()
        fun beginClosing() { synchronized(CameraAccess) { if (owner === this) closing = true } }
        override fun invoke() { synchronized(CameraAccess) { if (owner === this) { owner = null; ended.complete(Unit) } } }
    }
    @Synchronized fun acquire(): Lease {
        check(owner == null) { busy }
        return Lease().also { owner = it }
    }
    /** Wait only for teardown; a live capture still rejects another owner. */
    suspend fun acquireWhenReady(): Lease {
        val start = System.nanoTime()
        while (true) {
            currentCoroutineContext().ensureActive()
            val previous = synchronized(CameraAccess) {
                val current = owner ?: return acquire()
                check(current.closing) { busy }
                current
            }
            val remaining = 10_000 - (System.nanoTime() - start) / 1_000_000
            check(remaining > 0) { releaseFailed }
            check(kotlinx.coroutines.withTimeoutOrNull(remaining) { previous.ended.await(); true } == true) { releaseFailed }
        }
    }
}

/** The preview fills a 16:9 viewport without stretching; OCR uses its central guide. */
internal data class VinRegion(val left: Int, val top: Int, val width: Int, val height: Int)
internal data class VinGuide(val left: Float, val top: Float, val width: Float, val height: Float)
internal object VinCrop {
    fun region(width: Int, height: Int): VinRegion {
        require(width >= 20 && height >= 20)
        val visibleWidth = minOf(width, height * 16 / 9)
        val visibleHeight = minOf(height, width * 9 / 16)
        return VinRegion((width - visibleWidth) / 2 + visibleWidth / 20,
            (height - visibleHeight) / 2 + visibleHeight / 3, visibleWidth * 9 / 10, visibleHeight / 3)
    }
    fun guide(width: Int, height: Int, viewWidth: Float, viewHeight: Float): VinGuide {
        val crop = region(width, height)
        val scale = maxOf(viewWidth / width, viewHeight / height)
        return VinGuide((viewWidth - width * scale) / 2 + crop.left * scale,
            (viewHeight - height * scale) / 2 + crop.top * scale, crop.width * scale, crop.height * scale)
    }
}
