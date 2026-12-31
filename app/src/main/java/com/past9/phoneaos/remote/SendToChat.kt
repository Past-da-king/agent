package com.past9.phoneaos.remote

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.voice.VoiceMessage
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One of his messages sent on to another chat (31 Dec 2026): what the quiet "Sent to RANDOM" line under the original
 * reads from, and, until a computer has it, everything needed to send it again. Kept on this phone only, so nothing
 * about it ever reaches the chat it was sent from or that chat's agent.
 */
data class SentCopy(
    /** The send id of the copy: the id the computer keeps the message under, so it can only ever land once. */
    val id: String,
    /** The original message ([SendToChat.key]). */
    val source: String,
    val chat: String,
    /** The project's id, "" for the main chat. */
    val project: String,
    val name: String,
    val at: Long,
    val state: State = State.WAITING,
    val why: String = "",
    val text: String = "",
    val files: List<CopyFile> = emptyList(),
    val takeId: String? = null,
    val voice: Boolean = false,
    /** Its files and recording are kept here: it may go. */
    val ready: Boolean = false,
) {
    enum class State { WAITING, SENT, FAILED }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("source", source).put("chat", chat).put("project", project).put("name", name)
        .put("at", at).put("state", state.name).put("why", why).put("text", text).put("files", JSONArray(files.map { it.toJson() }))
        .put("voice", voice).put("ready", ready).apply { if (takeId != null) put("takeId", takeId) }

    companion object {
        fun of(o: JSONObject): SentCopy? {
            val id = o.optString("id").ifBlank { return null }
            return SentCopy(id, o.optString("source"), o.optString("chat"), o.optString("project"), o.optString("name"), o.optLong("at"),
                State.entries.firstOrNull { it.name == o.optString("state") } ?: State.FAILED, o.optString("why"), o.optString("text"),
                o.optJSONArray("files")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map(CopyFile::of) }.orEmpty(),
                o.optString("takeId").ifBlank { null }, o.optBoolean("voice"), o.optBoolean("ready"))
        }
    }
}

/** A file of the message: what the computer calls it, when it has it, and this phone's own copy, when there is one. */
data class CopyFile(val there: JSONObject?, val here: String) {
    val name: String get() = there?.optString("name").orEmpty().ifBlank { (there?.optString("path").orEmpty().ifBlank { here }).substringAfterLast('/').substringAfterLast('\\') }
    fun toJson(): JSONObject = JSONObject().put("here", here).apply { if (there != null) put("there", there) }
    override fun equals(other: Any?): Boolean = other is CopyFile && other.here == here && other.there?.toString() == there?.toString()
    override fun hashCode(): Int = here.hashCode()

    companion object { fun of(o: JSONObject) = CopyFile(o.optJSONObject("there"), o.optString("here")) }
}

/** A chat he can send to. [project] is "" for the main chat, which has no name of its own here. */
data class SendTarget(
    val project: String, val chat: String, val name: String,
    /** The project's other chats, newest first. */
    val others: List<String> = emptyList(),
    /** The project has no chat yet: this one is made when the message goes out. */
    val isNew: Boolean = false,
    val info: ProjectInfo? = null,
)

/**
 * "Send to another chat": his own message, word for word and with its files, sent by his tap to a chat he picks. The
 * rules only, the same ones the iPhone has (ios/Sources/AgentProtocol/SendToChat.swift). The send itself is the ordinary
 * one (chat.sendOnce), so nothing here is a new road to an agent, and no agent tool reaches it.
 */
object SendToChat {
    const val MAIN = "main"
    const val KEPT = 300

    /**
     * The id a copy goes out under. The start says he sent this message on himself: the computer then keeps the answer
     * in the chat it went to instead of also telling the main chat. A computer that does not know it sees an ordinary id.
     */
    fun newId(): String = "copy-" + java.util.UUID.randomUUID()

    /** A second tap this soon after a send is a double tap, not a second wish. */
    private const val DOUBLE_TAP_MS = 5_000L
    /** How long the project list may be behind a first chat that was just made for one. */
    private const val NEW_CHAT_MS = 60_000L

    /** What a message carries on: null words and files means there is nothing to send. */
    data class Payload(val text: String, val files: List<JSONObject>)

    private fun json(meta: String) = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()

    /** The same message is `send-<id>` once the computer has it, and while it waits here (Outbox.echo). */
    fun key(item: ChatItem): String = json(item.meta).optString("rid").removePrefix("send-").ifBlank { "local-${item.id}" }

    /** His own words: never a row another agent, a call or the app wrote. */
    fun isOwn(item: ChatItem): Boolean {
        if (item.kind != "user" || !Sender.isHis(item.kind, item.meta, item.text) || Background.of(item.kind, item.text, item.meta)) return false
        val m = json(item.meta)
        return Background.senderOf(item.meta).isBlank() && !m.has("live") && !m.optBoolean("call")
    }

    /** A dictated or voice message whose words are still being written down on the computer. */
    fun isWritingDown(item: ChatItem): Boolean =
        Outbox.entry(item.meta) == null && json(item.meta).optJSONObject("dictation")?.optBoolean("pending") == true

    /** His exact words and every file the computer has of the message, or null when there is nothing to send. */
    fun payload(item: ChatItem): Payload? {
        if (!isOwn(item) || isWritingDown(item)) return null
        val m = json(item.meta)
        val files = m.optJSONArray("attachments")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            .filter { it.optString("path").isNotBlank() }
        val unheard = VoiceMessage.isVoice(item.meta) && item.text.startsWith("[voice note, not transcribed]")
        val pictures = (m.optJSONArray("images")?.length() ?: 0) + (m.optJSONArray("files")?.length() ?: 0) > 0
        if ((item.text.isBlank() || unheard) && files.isEmpty() && !pictures && Outbox.entry(item.meta)?.takeId == null) return null
        return Payload(item.text, files)
    }

    /** A last-used entry is the project id, or `project:chat` when he picked one chat of several. The main chat is "". */
    private fun entry(recent: String): Pair<String, String> =
        if (':' in recent) recent.substringBeforeLast(':') to recent.substringAfterLast(':') else recent to ""

    fun recentKey(t: SendTarget): String = if (t.project.isEmpty()) "" else t.project + ":" + t.chat

    fun remember(t: SendTarget, recent: List<String>): List<String> =
        (listOf(recentKey(t)) + recent.filter { entry(it).first != t.project }).take(12)

    private fun target(p: ProjectInfo, source: String, preferred: String): SendTarget? {
        if (p.hidden || p.id == RunningList.ARCHIVE || p.name.isBlank()) return null
        if (p.chats.isEmpty()) return SendTarget(p.id, ProjectsApi.newChatId(), p.name, isNew = true, info = p)
        val open = p.chats.filter { it != source }.reversed()
        val chat = open.firstOrNull { it == preferred } ?: open.firstOrNull() ?: return null
        return SendTarget(p.id, chat, p.name, open.filter { it != chat }, info = p)
    }

    /** Every chat he can send to: the ones he used last first, then the main chat, then his projects in the computer's order. */
    fun targets(projects: List<ProjectInfo>, main: String, source: String, recent: List<String>): List<SendTarget> {
        val used = recent.map(::entry)
        val list = (if (source == MAIN) emptyList() else listOf(SendTarget("", MAIN, main))) +
            projects.mapNotNull { p -> target(p, source, used.firstOrNull { it.first == p.id }?.second.orEmpty()) }
        val first = used.mapNotNull { u -> list.firstOrNull { it.project == u.first } }
        return first + list.filter { t -> first.none { it.project == t.project } }
    }

    /** The one-tap choice: the chat he picked in Settings, else the one he used last. Never one he can no longer see. */
    fun direct(projects: List<ProjectInfo>, main: String, source: String, recent: List<String>, pick: String): SendTarget? {
        val list = targets(projects, main, source, recent)
        val wanted = (if (pick.isEmpty()) emptyList() else listOf(if (pick == MAIN) "" else pick)) + recent
        return wanted.map(::entry).firstNotNullOfOrNull { w -> list.firstOrNull { it.project == w.first } }
    }

    /**
     * The message the one-tap chip sits under: his newest one, once an answer is under it and the turn has ended. What
     * the answer says plays no part.
     */
    fun chipRow(items: List<ChatItem>, working: Boolean): Long? {
        if (working) return null
        val at = items.indexOfLast { isOwn(it) }
        if (at < 0) return null
        val answered = items.drop(at + 1).any { it.kind in setOf("agent", "voice", "report") && !Background.of(it.kind, it.text, it.meta) }
        return if (answered) items[at].id else null
    }

    /**
     * The chat to send to as he picks it. A project without chats gets its first one from the first message sent there: a
     * second message sent before the list shows it (offline, or at once) goes to that same chat, not to another new one.
     */
    fun settled(to: SendTarget, copies: List<SentCopy>, now: Long): SendTarget {
        if (!to.isNew) return to
        val first = copies.lastOrNull { it.project == to.project && (it.state == SentCopy.State.WAITING || (it.state == SentCopy.State.SENT && now - it.at < NEW_CHAT_MS)) }
        return if (first == null) to else to.copy(chat = first.chat)
    }

    fun maySend(copies: List<SentCopy>, source: String, chat: String, now: Long): Boolean = copies.none {
        it.source == source && it.chat == chat && (it.state == SentCopy.State.WAITING || (it.state == SentCopy.State.SENT && now - it.at < DOUBLE_TAP_MS))
    }

    enum class Place { READY, CREATE, GONE }

    /**
     * Looked up again when the message goes out: a chat can be deleted while the phone was offline. A hidden project
     * still has its chats, and he chose this one while he could see it, so it is still sent.
     */
    fun place(chat: String, project: String, projects: List<ProjectInfo>): Place {
        if (chat == MAIN) return Place.READY
        val p = projects.firstOrNull { it.id == project } ?: return Place.GONE
        return if (chat in p.chats) Place.READY else if (p.chats.isEmpty()) Place.CREATE else Place.GONE
    }

    /** A model id as a person reads it: "deepseek-v4.1-flash" is "DeepSeek V4.1 Flash". */
    fun modelName(id: String): String {
        val words = ArrayList<String>()
        for (part in id.substringAfterLast('/').substringBefore(':').split('-', '_', ' ').filter { it.isNotEmpty() }) {
            val last = words.lastOrNull()
            if (last != null && part.length <= 2 && part.all(Char::isDigit) && last.length <= 2 && last.all(Char::isDigit)) { words[words.size - 1] = "$last.$part"; continue }
            words += when (part.lowercase(Locale.ROOT)) { "gpt" -> "GPT"; "deepseek" -> "DeepSeek"; else -> part.replaceFirstChar { it.uppercase(Locale.ROOT) } }
        }
        return words.joinToString(" ")
    }
}
