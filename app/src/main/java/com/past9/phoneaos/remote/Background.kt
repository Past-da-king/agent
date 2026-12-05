package com.past9.phoneaos.remote

import com.past9.phoneaos.data.ChatItem
import org.json.JSONObject

/**
 * Which chat rows are BACKGROUND: what the main agent receives from its own project chats, helpers, routines, desks and
 * workers (Ayanda, 5 Dec 2026). They are still rows, still in the data and still in the agent's context; they are just not
 * drawn in his chat. Where they were left out, the chat draws one quiet line ("6 background updates") that opens them.
 *
 * Who sent a row is READ, never guessed from its words: a real reply can begin "From the routine list I pulled earlier".
 * In this order, exactly as the desktop decides it:
 * 1. the row's own `visibility` ("foreground" | "background"), on the row or inside its meta;
 * 2. the row's sender, from meta.from or meta.via.from (how the computer marks every row it writes);
 * 3. for an old row with no sender at all, the anchored envelope in its text ([LEGACY]) - the desktop's legacyVia().
 * Background is a sender of project, helper, routine, desk, worker or main. Call, system, device and a row with no sender
 * stay visible, as does his own typed message, an @-mention card and any card waiting on him.
 *
 * All of these rows arrive as kind "user", so kind is never the test. In his own main chat 7,342 rows of 455,004 are
 * background.
 */
object Background {
    const val BACKGROUND = "background"
    const val FOREGROUND = "foreground"

    /** Settings' own switch on this phone: the key is the desktop's, the value is this phone's. Off by default. */
    const val SETTING = "showBackgroundMessages"

    /** The senders whose rows are background (desktop: shared/sender.ts). */
    val SENDERS = setOf("project", "helper", "routine", "desk", "worker", "main")

    /**
     * The envelopes an OLD row may still carry in its text, anchored at the start and closed with a bracket, exactly as
     * the desktop recovers them. Anything else - "From the routine list I pulled earlier" - is ordinary words.
     */
    private val LEGACY = listOf(
        Regex("""^\[From project """) to "project",
        Regex("""^\[Helper #""") to "helper",
        Regex("""^\[Helpers finished""") to "helper",
        Regex("""^\[From [^\]\n]+, the main agent\]""") to "main",
    )

    /** What the row itself says: "background", "foreground", or "" when it says nothing (an older node, or an old row). */
    fun stated(meta: String, row: JSONObject? = null): String {
        val top = row?.optString("visibility").orEmpty()
        if (top == BACKGROUND || top == FOREGROUND) return top
        val m = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: return ""
        val v = m.optString("visibility")
        return if (v == BACKGROUND || v == FOREGROUND) v else ""
    }

    /** The row's sender as the computer marks it (meta.from, or meta.via.from), or "" when it marks none. */
    fun senderOf(meta: String): String {
        val m = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: return ""
        m.optString("from").takeIf { it.isNotBlank() }?.let { return it }
        return m.optJSONObject("via")?.optString("from").orEmpty()
    }

    /** The sender an old row's anchored envelope names, or "" when its text carries none. */
    fun legacySender(text: String): String = LEGACY.firstOrNull { (re, _) -> re.containsMatchIn(text.trimStart()) }?.second.orEmpty()

    /** The sender of a row however it was written: structural first, the anchored envelope only as the last resort. */
    fun sender(kind: String, text: String, meta: String = "{}", row: JSONObject? = null): String =
        senderOf(meta).ifBlank { row?.optString("via").orEmpty() }.ifBlank { legacySender(text) }

    /** A card is something waiting on him: it is never folded away, whatever sent it. */
    private fun isCard(kind: String): Boolean = kind == "question" || kind == "approval"

    /** An @-mention card (a project's answer, or his send going out) is his own thread: it stays, always. */
    private fun isMention(meta: String): Boolean = meta.contains("\"mentionReply\"") || meta.contains("\"mention\"")

    /** One row: what it says about itself, then who sent it, then (only for an old row) its envelope. */
    fun of(kind: String, text: String, meta: String = "{}", row: JSONObject? = null): Boolean {
        val said = stated(meta, row)
        if (said == BACKGROUND) return true
        if (isCard(kind) || isMention(meta)) return false
        if (said == FOREGROUND) return false
        return sender(kind, text, meta, row) in SENDERS
    }

    /** One of the computer's own rows (the project chat screens read these as they come). */
    fun ofRow(o: JSONObject): Boolean = of(o.optString("kind"), o.optString("text"), o.optString("meta"), o)

    /**
     * The background rows of a chat, by the phone's own row id: the rows themselves, plus the agent's replies into them
     * (meta.replyTo names the row being answered). His own typed messages are never in it.
     */
    fun hidden(items: List<ChatItem>): Set<Long> {
        val out = items.filter { of(it.kind, it.text, it.meta) }.mapTo(HashSet()) { it.id }
        if (out.isEmpty()) return out
        // A reply to a background row is background too, and so is a reply to that reply: keep going until it settles.
        repeat(4) {
            var grew = false
            items.forEach { it ->
                if (it.kind != "agent" && it.kind != "report") return@forEach
                if (it.id in out) return@forEach
                val replyTo = runCatching { JSONObject(it.meta).optLong("replyTo") }.getOrDefault(0L)
                if (replyTo > 0 && replyTo in out) { out += it.id; grew = true }
            }
            if (!grew) return out
        }
        return out
    }

    /** The same, for the computer's rows as the project chat screens hold them (its ids are strings). */
    fun hiddenRows(rows: List<JSONObject>): Set<String> {
        val out = rows.filter { ofRow(it) }.mapTo(HashSet()) { it.optString("id") }
        if (out.isEmpty()) return out
        repeat(4) {
            var grew = false
            rows.forEach { o ->
                val kind = o.optString("kind")
                if (kind != "agent" && kind != "report") return@forEach
                val id = o.optString("id")
                if (id in out) return@forEach
                val replyTo = runCatching { JSONObject(o.optString("meta").ifBlank { "{}" }).optString("replyTo") }.getOrDefault("")
                if (replyTo.isNotBlank() && replyTo in out) { out += id; grew = true }
            }
            if (!grew) return out
        }
        return out
    }
}
