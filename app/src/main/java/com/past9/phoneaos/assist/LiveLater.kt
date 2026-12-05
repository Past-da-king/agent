package com.past9.phoneaos.assist

/**
 * A result that came back AFTER the turn it belonged to.
 *
 * Live answers him itself and hands work off without waiting, so a result can land seconds or minutes later, when the
 * conversation has moved on. This is the policy for that: what is worth saying at all, and when.
 *
 * Rules (Ayanda, 5 Dec 2026): a finished outcome, a decision, a blocker or a question is worth one line; progress
 * chatter is never worth it; a result that he has already moved past is dropped unless it is a blocker or a decision,
 * and then it is said with the fact that it belongs to what he asked earlier. Nothing is said while he is speaking.
 */
class LiveLater(private val staleAfterMs: Long = 90_000L, private val max: Int = 4) {

    data class Item(val text: String, val askedAt: Long, val cameAt: Long, val late: Boolean)

    private val queue = ArrayDeque<Item>()
    private var lastUserAt = 0L

    /** What was thrown away and why: "progress", "stale" or "over the cap". For tests and the call log. */
    val dropped = mutableListOf<Pair<String, String>>()

    fun userSpoke(now: Long) { lastUserAt = now }

    val waiting: Int get() = queue.size

    fun clear() { queue.clear() }

    /** "Still working on it", "started", "on it" and friends: never something to say out loud. */
    fun progress(text: String): Boolean {
        val t = text.lowercase()
        if (t.contains("still working") || t.contains("in progress") || t.contains("on it,") ) return true
        if (t.isBlank()) return true
        val short = t.length <= 40
        return short && listOf("on it", "started", "working", "running", "queued", "busy", "looking into it").any { t.startsWith(it) }
    }

    /** A blocker, a decision or a question: worth saying even if he has moved on. */
    fun important(text: String): Boolean {
        val t = text.lowercase()
        return listOf(
            "can't", "cannot", "couldn't", "failed", "blocked", "needs your", "need your", "which one",
            "do you want", "approve", "decline", "permission", "error", "is it ok", "should i", "decide"
        ).any { t.contains(it) }
    }

    /**
     * The agent answered a hand-off. Returns true when it was kept to be said, false when it was dropped.
     * [askedAt] is when he asked (the hand-off), [now] when the answer came back.
     */
    fun offer(text: String, askedAt: Long, now: Long): Boolean {
        val t = text.trim()
        if (progress(t)) { dropped += t to "progress"; return false }
        val late = lastUserAt > askedAt && now - askedAt >= staleAfterMs
        if (late && !important(t)) { dropped += t to "stale"; return false }
        queue.addLast(Item(if (late) "About what you asked earlier: $t" else t, askedAt, now, late))
        while (queue.size > max) dropped += queue.removeFirst().text to "over the cap"
        return true
    }

    /** The next thing to say, only when it is his turn to be silent (the caller passes whether he is quiet). */
    fun due(quiet: Boolean): String? = if (quiet) queue.removeFirstOrNull()?.text else null
}
