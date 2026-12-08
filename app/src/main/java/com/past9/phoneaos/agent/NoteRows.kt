package com.past9.phoneaos.agent

import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/**
 * A note the agent sends the user (notify_user) is a message in the chat first (7 Dec 2026).
 *
 * Ayanda got "The first Android test build is ready for you to try: LondaCorp Site Diary 1.3.8" as a notification and
 * it was nowhere in his conversation: the notification was the only copy of the message. Now the same words are an
 * agent row in the chat (visible, never folded away as background) and the notification points at that row, so
 * tapping it opens the chat where the message is.
 */
object NoteRows {
    /** How long the same words count as the note already in the chat (a reply followed by notify_user is one message). */
    const val DEDUPE_MS = 120_000L

    /** The note as one message: its title, then its body. Empty when the agent gave neither. */
    fun text(title: String, body: String): String {
        val head = title.trim()
        val rest = body.trim()
        return when {
            head.isEmpty() -> rest
            rest.isEmpty() || rest == head -> head
            else -> "$head\n\n$rest"
        }
    }

    /**
     * Write [title]/[body] as an agent row and answer its id, or null when there is nothing to write. The words the
     * agent has just said are not written twice: that row is the note, and its id comes back so the notification
     * still has somewhere to go.
     */
    suspend fun write(db: AppDb, title: String, body: String, now: Long = System.currentTimeMillis()): Long? = runCatching {
        val words = text(title, body)
        if (words.isEmpty()) return@runCatching null
        val rows = db.chat().all().first()
        val newest = rows.lastOrNull { it.kind == "agent" }
        if (newest != null && newest.text.trim() == words && now - newest.createdAt < DEDUPE_MS) return@runCatching newest.id
        db.chat().insert(ChatItem(kind = "agent", text = words, createdAt = now,
            meta = JSONObject().put("visibility", "foreground").put("notify", true).toString()))
    }.getOrNull()
}
