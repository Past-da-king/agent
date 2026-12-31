package com.past9.phoneaos.ui

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Background
import org.json.JSONObject

/**
 * What the MAIN chat draws (8 Dec 2026, Ayanda): only him and his main agent. His messages, the main agent's replies to
 * him (and the steps of a turn that answers him), cards that need him, and files sent to him. Everything the agent's own
 * machinery produces - what projects, helpers, routines, desks and the app send it, the replies and steps of a turn that
 * answers one of those, helper cards and helper steps - stays out of the thread entirely, with no folded "N background
 * updates" line in its place (those lines had become all he saw). It all stays in the data and the agent still reads
 * it; helpers stay on the Profile screen and the running list; Settings' "Show background agent messages" puts the rest
 * back inline, muted.
 *
 * Who a row is for is the computer's `meta.visibility` ("foreground" | "background"), the contract the desktop wrote the
 * same day (agent-desktop-app docs/main-chat-audience.md; shared/sender.ts rowVisibility, inheritsTurnAudience):
 * 1. a file handed to him (a send_file step, a received file's card) is always his, and so is `meta.userFacing` true;
 * 2. `meta.visibility` "background" is never drawn, whatever the row is;
 * 3. a card (question, approval) is his; an old double-texting "branch" row and what belonged to it, a helper card, a
 *    helper's own step and an empty reply are never drawn;
 * 4. `meta.visibility` "foreground" is his; with no flag, the sender decides (Background: an old row's envelope, then
 *    meta.via.from / meta.from; main, project, helper, routine, desk, worker and system are not his);
 * 5. a reply or step with no flag of its own (an older computer, the phone's own agent) takes the audience of its turn:
 *    the newest message row above it. Cards, dividers, calls and reports never inherit.
 *
 * The same rule decides what may ring: the phone announces only what this thread shows (remote/RemoteSession.kt).
 */
object MainThread {
    const val VISIBILITY = "visibility"
    const val BACKGROUND = Background.BACKGROUND
    const val FOREGROUND = Background.FOREGROUND

    /** Is this row, on its own, his? Without the rows above it a reply cannot inherit its turn's audience. */
    fun shows(item: ChatItem): Boolean = shows(item.kind, item.text, item.meta)

    fun shows(kind: String, text: String, meta: String): Boolean = !off(kind, text, meta, meta(meta), backgroundTurn = false)

    /**
     * May this agent row ring him? A reply flagged foreground, or written for him with message_user (userFacing), may; a
     * row flagged background never does. A reply with no flag (an older computer, which flags nothing) is announced as
     * before: the caller marks it internal when its turn did not answer him, and then only real news rings (ReplyNotice).
     */
    fun rings(text: String, meta: String): Boolean {
        if (text.isBlank()) return false
        val m = meta(meta)
        if (m.optBoolean("userFacing") || m.optString(VISIBILITY) == FOREGROUND) return true
        return shows("agent", text, meta)
    }

    /** The rows of the main chat the thread leaves out, by id, reading them in order so a reply knows its turn. */
    fun hidden(items: List<ChatItem>): Set<Long> {
        val out = HashSet<Long>()
        var backgroundTurn = false
        for (item in items) {
            val m = item.json
            if (item.kind == "user") backgroundTurn = background(item.kind, item.text, item.meta, m)
            if (off(item.kind, item.text, item.meta, m, backgroundTurn)) out += item.id
        }
        return out
    }

    private fun off(kind: String, text: String, raw: String, m: JSONObject, backgroundTurn: Boolean): Boolean = when {
        isFile(kind, m) -> false
        m.optBoolean("userFacing") -> false
        m.optString(VISIBILITY) == BACKGROUND -> true
        kind == "question" || kind == "approval" -> false
        kind == "branch" -> true
        // A branch's own steps and notices went into its sheet; its answer (kind agent) was an answer to him.
        m.has("branch") && kind != "agent" -> true
        kind == "helper" -> true
        kind == "activity" && m.has("helper") -> true
        kind == "agent" && text.isBlank() -> true
        background(kind, text, raw, m) -> true
        else -> backgroundTurn && inheritsTurnAudience(kind, m)
    }

    /** A file handed to him: a received file's card, or a step that sent or brought him one. Never background. */
    private fun isFile(kind: String, m: JSONObject) = kind == "activity" && (m.optString("file").isNotEmpty() || m.optString("tool") == "send_file")

    /** The row's own place: its stored visibility, else who sent it. */
    private fun background(kind: String, text: String, raw: String, m: JSONObject): Boolean = when (m.optString(VISIBILITY)) {
        BACKGROUND -> true
        FOREGROUND -> false
        else -> Background.ofParsed(kind, text, raw, m)
    }

    /** Whether a row with no flag of its own takes its turn's audience (desktop shared/sender.ts inheritsTurnAudience). */
    fun inheritsTurnAudience(kind: String, m: JSONObject): Boolean {
        if (kind != "agent" && kind != "activity") return false
        if (m.optString(VISIBILITY) == BACKGROUND || m.optString(VISIBILITY) == FOREGROUND || m.optBoolean("userFacing")) return false
        return !(kind == "activity" && m.optString("tool") == "send_file")
    }

    private fun meta(raw: String): JSONObject = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()
}
