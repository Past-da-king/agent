package com.past9.phoneaos.voice

/**
 * The model may choose to stay silent (proactive audio, which gemini-4-live cannot turn off). He asked for the opposite
 * (4 Dec 2026: "please force the live agent to speak"): when his words, or something he is to be told, get no sound and
 * no tool call, it is put to the model ONCE more. Plain logic, no Android.
 */
class Insist(private val heardMs: Long = HEARD_MS, private val toldMs: Long = TOLD_MS) {
    private val lock = Any()
    private val words = StringBuilder()
    private var heardAt = -1L
    private var told: String? = null
    private var toldAt = -1L
    private var answeredAt = Long.MIN_VALUE / 2

    fun heard(text: String, now: Long) = synchronized(lock) {
        // The transcript of his words often trails the answer to them.
        if (now - answeredAt >= LATE_WORDS_MS) {
            words.append(text); if (words.length > 400) words.delete(0, words.length - 400)
            heardAt = now
        }
    }

    fun told(text: String, now: Long) = synchronized(lock) { told = text; toldAt = now }

    /** The model made a sound or called a tool. */
    fun answered(now: Long) = synchronized(lock) { answeredAt = now; words.setLength(0); heardAt = -1L; told = null }

    /** The model ended its turn without either: what it was told is due again almost at once. */
    fun turnOver(now: Long) = synchronized(lock) { if (told != null) toldAt = now - toldMs + SOON_MS }

    /** What to send again at [now], or null. Never while the model is speaking ([busy]); a loud room does not count. */
    fun due(now: Long, busy: Boolean): String? = synchronized(lock) {
        if (busy) return null
        told?.let { t ->
            if (now - toldAt < toldMs) return null
            told = null
            return "[You did not say this out loud. They want to hear it: say it now, briefly.]\n$t"
        }
        if (heardAt < 0 || now - heardAt < heardMs) return null
        val said = words.toString().trim()
        words.setLength(0); heardAt = -1L
        if (said.count { it.isLetterOrDigit() } < 2) return null
        "[They just spoke to you and you did not answer. Their words: \"$said\". Answer out loud now. Only if that was clearly a video, music or another person and not them, say nothing.]"
    }

    companion object {
        const val HEARD_MS = 5_000L
        const val TOLD_MS = 8_000L
        private const val SOON_MS = 2_000L
        private const val LATE_WORDS_MS = 2_000L
    }
}
