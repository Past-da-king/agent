package com.past9.phoneaos.voice

import org.json.JSONObject

/**
 * What a dictated message says about its whole take (instant send, 19 Nov 2026): "Refining" while the clean text is
 * still being written down behind it, a Retry when that failed. Read from the message's own meta (`dictation: {id, state}`,
 * set by this phone or by the computer that owns the chat) and from the takes on this phone.
 */
object TakeMark {
    enum class Kind { NONE, REFINING, FAILED }
    data class Mark(val kind: Kind, val id: String = "")

    private val NONE = Mark(Kind.NONE)

    /**
     * How long a row may say "Refining" with nothing behind it. A take the computer never answers (the link was down, the
     * computer was restarted, the take was written off) used to keep the spinner for ever: an eight minute note still said
     * Refining eight minutes after the computer had marked it failed (10 Dec 2026). Past this, the row offers Retry instead.
     */
    val REFINE_CEILING_MS = TakeFlow.holdCapMs(0) + 240_000L

    fun of(meta: String, text: String, takes: Map<String, Take>, now: Long, sentAt: Long = 0L): Mark {
        val d = runCatching { JSONObject(meta.ifBlank { "{}" }).optJSONObject("dictation") }.getOrNull()
        val state = d?.optString("state").orEmpty()
        // The computer's row: {id, pending: true} while refining, {id, pending: false, final: true} when replaced,
        // {id, pending: false, failed: true} when the pass failed. This phone's own rows say it with state.
        val failedRow = d?.optBoolean("failed") == true || state == "failed"
        val doneRow = d?.optBoolean("final") == true || state == "done"
        val pendingRow = d?.optBoolean("pending", state == "refining") == true
        val id = d?.optString("id")?.takeIf { it.isNotBlank() }
            ?: takes.values.lastOrNull { it.state != "done" && it.live == text && text.isNotBlank() }?.id
            ?: return NONE
        if (doneRow) return NONE
        val t = takes[id]
        // The row has been waiting on the computer for longer than any pass could take: say so and offer Retry, never a
        // spinner that can never end.
        val stale = sentAt > 0L && now - sentAt > REFINE_CEILING_MS
        if (failedRow || t?.state == "failed") return Mark(Kind.FAILED, id)
        if (t == null) return if (pendingRow) (if (stale) Mark(Kind.FAILED, id) else Mark(Kind.REFINING, id)) else NONE
        return when (t.state) {
            "queued", "running" -> Mark(Kind.REFINING, id)
            // The computer has it: it replaces the message when the pass is done. A message whose words changed is done; one that
            // never changed after the take's own cap was answered some other way (an older computer): no marker forever.
            "handed" -> if (text != t.live) NONE
                else if (now - t.acceptedAt > TakeFlow.holdCapMs(t.seconds) + 15_000) NONE
                else if (stale) Mark(Kind.FAILED, id)
                else Mark(Kind.REFINING, id)
            else -> NONE
        }
    }
}
