package com.past9.phoneaos.assist

import org.json.JSONObject

/**
 * What Live is told the moment it hands work off, and what is left to say when the answer comes back later.
 *
 * Ayanda, 5 Dec 2026: while a hand-off was out, Live went silent even to "hello, hello": the tool result was only
 * sent after the computer answered (up to 30 s), and a Live session with an unanswered functionCall produces no turn
 * at all. So the acknowledgement goes back at once and the answer is never pushed in as a tool result.
 */
object LiveTurn {

    /** The functionResponse for a hand-off: sent before the computer is even asked, so the next turn can happen. */
    fun startAck(): JSONObject = JSONObject()
        .put("status", "started")
        .put("note", "Started. Say one short line to him now, then carry on the conversation. The result arrives later by itself: never wait for it, and never call start_work twice for the same thing.")

    /**
     * The words worth saying when the computer finally answers: a failure or a question is worth more than a
     * "sent" note, and an answer with no text leaves nothing to say.
     */
    fun laterText(status: String, error: String, note: String, said: String): String {
        val bad = status == "failed" || status == "not_sent" || status == "which_one" || error.isNotBlank()
        return (if (bad) error.ifBlank { note } else said.ifBlank { note }).trim()
    }
}
