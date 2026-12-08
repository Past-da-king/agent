package com.past9.phoneaos.remote

import android.content.Context
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import org.json.JSONObject
import java.io.File

/**
 * A file sent to this phone is a message in the chat (7 Dec 2026).
 *
 * A file that only landed in Downloads was a file Ayanda never saw: he expects what the agent hands him to be in the
 * conversation, as a card he taps to open or save. So the file gets a copy inside the app, and a chat row that the chat
 * draws as that card (ui/screens/Chat.kt, FileCard). The row is marked keepLocal because the computer knows nothing of
 * it: a full read from the computer puts the chat back together from its own rows and would otherwise take it away.
 */
object FileCards {
    /** Where a received file's own copy lives, inside the app's storage. */
    fun copy(context: Context, name: String, source: File): File {
        val safe = name.replace(Regex("[\\\\/]"), "_").ifBlank { "file" }
        val target = File(context.filesDir, "received/$safe").apply { parentFile?.mkdirs() }
        source.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    /**
     * The row, in the main chat: what the file is, who sent it and where its copy is. Null when there is nothing to
     * write (the app has no copy of the file).
     */
    suspend fun added(db: AppDb, file: File, name: String, mime: String, from: String, now: Long = System.currentTimeMillis()): Long? {
        if (!file.exists()) return null
        val meta = JSONObject()
            .put("tool", "send_file")
            .put("status", "done")
            .put("summary", name)
            .put("file", file.absolutePath)
            .put("mime", mime)
            .put("keepLocal", true)
            .apply { if (from.isNotBlank()) put("from", from) }
        return db.chat().insert(ChatItem(kind = "activity", text = name, meta = meta.toString(), createdAt = now))
    }

    /** The rows a full read from the computer must leave alone: the phone wrote them and nobody else has them. */
    fun keptLocal(db: AppDb): List<Long> = runCatching {
        db.query("SELECT id FROM chat_items WHERE meta LIKE '%\"keepLocal\":true%'", null).use { c ->
            val out = ArrayList<Long>()
            while (c.moveToNext()) out += c.getLong(0)
            out
        }
    }.getOrDefault(emptyList())
}
