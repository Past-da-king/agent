package com.past9.phoneaos.voice

/**
 * Recognises the agent's own words coming back as if Ayanda had said them.
 *
 * The level gate ([EchoGate]) stops the echo before it reaches the model, but no gate is perfect: a few syllables slip
 * through, the model transcribes them, and the call fills with "YOU: I'm right here" a second after the agent said it.
 * This is the belt to that brace. The last few lines the agent actually said are kept, and an incoming "user" line that
 * is a piece of one of them - exact, a prefix, a fragment, or mostly the same words - is dropped: it is never shown as
 * his line, never counted as his turn and never extends it.
 *
 * His real speech always passes: different words never match, and a one-word answer ("yes", "no", "stop", "wait") is
 * only ever dropped when it is word for word the whole of what the agent just said.
 */
class SelfHeard(
    /** How long after the agent said something its echo can still come back. */
    private val windowMs: Long = 30_000L,
    /** How many of the agent's last lines are remembered. */
    private val keep: Int = 8,
) {
    private class Said(val words: List<String>, val at: Long)

    private val said = ArrayDeque<Said>()

    /** "User" lines dropped as the agent's own voice. */
    var dropped = 0
        private set

    /** Lines that went through as his. */
    var kept = 0
        private set

    /** The agent said this ([LiveSession]'s outputTranscription). */
    @Synchronized fun agentSaid(text: String, at: Long = System.currentTimeMillis()) {
        val words = words(text)
        if (words.isEmpty()) return
        said.addLast(Said(words, at))
        while (said.size > keep) said.removeFirst()
    }

    /** True when this incoming transcript is the agent's own words, not his. */
    @Synchronized fun isOwnVoice(text: String, at: Long = System.currentTimeMillis()): Boolean {
        val words = words(text)
        if (words.isEmpty()) return false
        var own = false
        for (line in said) {
            if (at - line.at > windowMs) continue
            if (same(words, line.words)) { own = true; break }
        }
        if (own) dropped++ else kept++
        return own
    }

    /** An exact match, a run of two or more of his words inside the agent's line, or mostly the same words. */
    private fun same(mine: List<String>, theirs: List<String>): Boolean {
        if (mine == theirs) return true
        if (mine.size >= 2 && inside(mine, theirs)) return true
        if (theirs.size >= 2 && inside(theirs, mine)) return true
        val a = mine.toSet()
        val b = theirs.toSet()
        val common = a.count { it in b }
        return common >= 2 && common.toFloat() / maxOf(a.size, b.size) >= 0.6f
    }

    /** [part] as a run of consecutive words inside [whole]. */
    private fun inside(part: List<String>, whole: List<String>): Boolean {
        if (part.isEmpty() || part.size > whole.size) return false
        var i = 0
        while (i + part.size <= whole.size) {
            var j = 0
            while (j < part.size && whole[i + j] == part[j]) j++
            if (j == part.size) return true
            i++
        }
        return false
    }

    private fun words(text: String): List<String> {
        val clean = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i].lowercaseChar()
            clean.append(if (c.isLetterOrDigit()) c else ' ')
            i++
        }
        return clean.toString().split(' ').filter { it.isNotBlank() }
    }
}
