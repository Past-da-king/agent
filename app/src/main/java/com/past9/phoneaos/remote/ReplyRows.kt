package com.past9.phoneaos.remote

import org.json.JSONArray
import org.json.JSONObject

/**
 * Which of the computer's chat rows ring the phone as a reply, and which ones already did (8 Dec 2026).
 *
 * The phone used to ring only from the live "turn ended" event, reading whatever agent words the chat held then. Off
 * screen on mobile data the link is paused, so nothing ever rang; and when the reply rows came a little after the event
 * the phone gave up after 1.8 s, or rang with the words of the turn before. Now it rings from the ROWS themselves, as
 * they arrive (live, or in the catch-up after a reply wake), each row at most once.
 */
object ReplyRows {
    /**
     * A reply of his main agent to him: an agent row of the main chat, with words, that is not background (a project,
     * helper or routine writing into the chat, Background.kt) and not the computer's own step rows.
     */
    fun isReply(kind: String, text: String, meta: String): Boolean {
        if (kind != "agent" || text.isBlank()) return false
        val m = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: return false
        val chat = m.optString("chat")
        if (chat.isNotEmpty() && chat != "main") return false
        // A helper's or project's own words carry where they came from; those never ring as his agent's reply.
        if (m.optString("helper").isNotBlank() || m.optString("projectChat").isNotBlank()) return false
        return !Background.of(kind, text, meta)
    }

    /** The same for one of the computer's rows as it arrived. */
    fun isReply(row: JSONObject): Boolean = isReply(row.optString("kind"), row.optString("text"), row.optString("meta"))

    /** What a row is called for "already rang": the computer's id when it has one, else the phone's own number. */
    fun key(rid: String?, localId: Long): String = rid?.takeIf { it.isNotBlank() } ?: "local:$localId"
}

/**
 * The replies that already rang (or that he saw on screen), so the live path and the catch-up path never ring twice for
 * one row. Kept on disk (the last [max]), because a reply wake can start the app afresh.
 */
internal class RungReplies(private val read: () -> String?, private val write: (String) -> Unit, private val max: Int = 200) {
    private val keys: LinkedHashSet<String> by lazy {
        LinkedHashSet<String>().apply {
            runCatching { val a = JSONArray(read() ?: "[]"); for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { add(it) } }
        }
    }

    @Synchronized fun has(key: String): Boolean = key in keys

    /** Mark these as done. True when any was new. */
    @Synchronized fun mark(list: Collection<String>): Boolean {
        var changed = false
        for (k in list) if (keys.add(k)) changed = true
        if (!changed) return false
        while (keys.size > max) keys.remove(keys.first())
        runCatching { write(JSONArray(keys.toList()).toString()) }
        return true
    }
}
