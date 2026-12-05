package com.past9.phoneaos.assist

/**
 * A result that came back AFTER the turn it belonged to.
 *
 * Ayanda, 5 Dec 2026: Live answers him itself and hands work off without waiting, so the answer can land seconds or
 * minutes later, when the conversation has moved on. 4 Dec rule: a requested outcome comes back once, in order, in
 * full. So there is no age limit and no topic heuristic here; only a duplicate of something already waiting, or plain
 * progress chatter, is ever suppressed. Nothing speaks while he is talking.
 */
class LiveLater {

    data class Item(val text: String, val askedAt: Long, val cameAt: Long, val late: Boolean)

    private val queue = ArrayDeque<Item>()
    private var lastUserAt = 0L

    /** What was suppressed and why: "progress" or "duplicate". For tests and the call notes. */
    val dropped = mutableListOf<Pair<String, String>>()

    fun userSpoke(now: Long) { lastUserAt = now }

    val waiting: Int get() = queue.size

    fun clear() { queue.clear() }

    /** "Still working on it", "on it" and friends: not an outcome, never something to say out loud. */
    fun progress(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isBlank()) return true
        if (t.contains("still working") || t.contains("in progress")) return true
        return t.length <= 40 && listOf("on it", "started", "working", "running", "queued", "busy", "looking into it").any { t.startsWith(it) }
    }

    /**
     * The agent answered a hand-off. True when kept to be said, false when suppressed.
     * [askedAt] is when he asked; [now] when the answer came back.
     */
    fun offer(text: String, askedAt: Long, now: Long): Boolean {
        val t = text.trim()
        if (progress(t)) { dropped += t to "progress"; return false }
        if (queue.any { it.text == t }) { dropped += t to "duplicate"; return false }
        val late = lastUserAt > askedAt
        queue.addLast(Item(if (late) "About what you asked earlier: $t" else t, askedAt, now, late))
        return true
    }

    /** The next thing to say, only when he is quiet. */
    fun due(quiet: Boolean): String? = if (quiet) queue.removeFirstOrNull()?.text else null
}
