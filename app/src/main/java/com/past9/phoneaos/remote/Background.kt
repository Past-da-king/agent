package com.past9.phoneaos.remote

import com.past9.phoneaos.data.ChatItem
import org.json.JSONObject

/**
 * Which chat rows are BACKGROUND: what the main agent receives from its own project chats, helpers, routines, desks and
 * workers (Ayanda, 5 Dec 2026). They are still rows, still in the data and still in the agent's context; they are just not
 * drawn in his chat. Where they were left out, the chat draws one quiet line ("6 background updates") that opens them.
 *
 * Who sent a row is READ, never guessed from its words: a real reply can begin "From the routine list I pulled earlier".
 * In this order, exactly as the desktop decides it (shared/sender.ts, legacyVia()):
 * 1. the row's stored `meta.visibility` ("foreground" | "background"); a top-level visibility is tolerated on the way in;
 * 2. an old row's anchored envelope in its text ([LEGACY], the desktop's legacyVia());
 * 3. the sender the computer marks, meta.via.from, then the older flat meta.from;
 * 4. nothing at all: foreground.
 * Background senders are exactly main, project, helper, routine, desk, worker and system. Call, device and a row with no
 * sender stay visible, as does his own typed message, an @-mention card, any card waiting on him, the agent's own replies
 * (only INBOUND agent-to-agent rows hide) and the helper step rows the chat already hides by its own rule.
 *
 * All of these rows arrive as kind "user", so kind is never the test. In his own main chat 7,342 rows of 455,004 are
 * background.
 */
object Background {
    const val BACKGROUND = "background"
    const val FOREGROUND = "foreground"

    /** Settings' own switch on this phone: the key is the desktop's, the value is this phone's. Off by default. */
    const val SETTING = "showBackgroundMessages"

    /**
     * The senders whose rows are background, exactly the desktop's list. "system" joined it on 8 Dec 2026 (the desktop's
     * shared/sender.ts the same day): the app telling the agent something is for the agent, not for him.
     */
    val SENDERS = setOf("main", "project", "helper", "routine", "desk", "worker", "system")

    /**
     * The envelopes an OLD row may still carry in its text, anchored at the start, exactly as the desktop recovers them
     * (legacyVia). Anything else - "From the routine list I pulled earlier" - is ordinary words.
     */
    private val LEGACY = listOf(
        Regex("""^\[From project """) to "project",
        Regex("""^\[Helper #""") to "helper",
        Regex("""^\[Helpers finished""") to "helper",
        Regex("""^\[From [^\]\n]+, the main agent\]""") to "main",
    )

    /** What the row says about itself: "background", "foreground", or "" when it says nothing (an older node, an old row). */
    fun stated(meta: String, row: JSONObject? = null): String = stated(parse(meta), row)

    private fun parse(meta: String): JSONObject = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()

    private fun stated(m: JSONObject, row: JSONObject?): String {
        val stored = m.optString("visibility")
        if (stored == BACKGROUND || stored == FOREGROUND) return stored
        val top = row?.optString("visibility").orEmpty()
        return if (top == BACKGROUND || top == FOREGROUND) top else ""
    }

    /** The sender an old row's anchored envelope names, or "" when its text carries none. */
    fun legacySender(text: String): String = LEGACY.firstOrNull { (re, _) -> re.containsMatchIn(text.trimStart()) }?.second.orEmpty()

    /** The sender as the computer marks it: meta.via.from first, then the older flat meta.from, then "". */
    fun senderOf(meta: String): String = senderOf(parse(meta))

    fun senderOf(m: JSONObject): String {
        m.optJSONObject("via")?.optString("from").orEmpty().takeIf { it.isNotBlank() }?.let { return it }
        return m.optString("from")
    }

    /** The sender of a row however it was written: the envelope first only when the row marks no sender of its own. */
    fun sender(kind: String, text: String, meta: String = "{}", row: JSONObject? = null): String {
        val marked = senderOf(meta).ifBlank { row?.optString("via").orEmpty() }
        if (marked.isNotBlank()) return marked
        return legacySender(text)
    }

    /** A card is something waiting on him: it is never folded away, whatever sent it. */
    private fun isCard(kind: String): Boolean = kind == "question" || kind == "approval"

    /** The step rows of a helper or of a running turn: the chat leaves those out by its own rule, so never fold them twice. */
    private fun isStepRow(kind: String): Boolean = kind == "helper" || kind == "activity"

    /** An @-mention card (a project's answer, or his send going out) is his own thread: it stays, always. */
    private fun isMention(meta: String): Boolean = meta.contains("\"mentionReply\"") || meta.contains("\"mention\"")

    /**
     * One row: what it says about itself, then an old row's envelope, then who sent it.
     *
     * A reply of the agent's own - a row that names no sender at all - is ALWAYS drawn (7 Dec 2026). His two answers
     * were written, marked background by a computer because a project note had arrived in the same turn, and folded
     * away: he saw tool steps and none of the answers. What folds is what the agent RECEIVES from its own machinery.
     */
    fun of(kind: String, text: String, meta: String = "{}", row: JSONObject? = null): Boolean = ofParsed(kind, text, meta, parse(meta), row)

    /** A row of the chat: its meta is parsed once (ChatItem.json). */
    fun of(item: com.past9.phoneaos.data.ChatItem): Boolean = ofParsed(item.kind, item.text, item.meta, item.json)

    /** [m]: [meta] as it was already parsed. */
    fun ofParsed(kind: String, text: String, meta: String, m: JSONObject, row: JSONObject? = null): Boolean {
        val said = stated(m, row)
        // A reply of the agent's own - a row that names no sender at all - is always drawn (7 Dec 2026). His two
        // answers were written, marked background by a computer because a project note came in during the same turn,
        // and folded away: he saw tool steps where the answers belonged.
        val ownReply = kind == "agent" && senderOf(m).ifBlank { row?.optString("via").orEmpty() }.isBlank() && legacySender(text).isBlank()
        if (said == BACKGROUND) return !ownReply
        if (isCard(kind) || isStepRow(kind) || isMention(meta)) return false
        if (said == FOREGROUND) return false
        val legacy = legacySender(text)
        if (legacy.isNotBlank()) return legacy in SENDERS
        return senderOf(m).ifBlank { row?.optString("via").orEmpty() } in SENDERS
    }

    /** One of the computer's own rows (the project chat screens read these as they come). */
    fun ofRow(o: JSONObject): Boolean = of(o.optString("kind"), o.optString("text"), o.optString("meta"), o)

    /**
     * The background rows of a chat, by the phone's own row id. The agent's own replies are foreground: only the inbound
     * agent-to-agent rows fold away, exactly as on the desktop.
     */
    fun hidden(items: List<ChatItem>): Set<Long> = items.filter { of(it.kind, it.text, it.meta) }.mapTo(HashSet()) { it.id }

    /** The same, for the computer's rows as the project chat screens hold them (its ids are strings). */
    fun hiddenRows(rows: List<JSONObject>): Set<String> = rows.filter { ofRow(it) }.mapTo(HashSet()) { it.optString("id") }
}
