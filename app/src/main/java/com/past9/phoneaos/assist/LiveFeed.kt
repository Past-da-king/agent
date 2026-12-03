package com.past9.phoneaos.assist

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.LiveCard
import org.json.JSONObject

enum class FeedState { RUNNING, DONE, FAILED, NEEDS_YOU }

/** One line of the live action feed. [who] is the helper it belongs to, "" for the main agent. */
data class FeedItem(val key: String, val text: String, val state: FeedState, val who: String = "")

/** A job Live handed off in this call. [sent] null while it is on its way. */
data class FeedJob(val request: String, val sent: Boolean? = null)

/** What the overlay shows while he is in another app. */
data class Feed(val job: FeedJob? = null, val items: List<FeedItem> = emptyList(), val result: String = "", val working: Boolean = false) {
    val empty get() = job == null && items.isEmpty() && result.isEmpty()

    /** The one line the floating bubble shows, or "" when there is nothing to report. */
    val headline: String get() {
        items.lastOrNull { it.state == FeedState.NEEDS_YOU }?.let { return it.text }
        if (working) {
            items.lastOrNull { it.state == FeedState.RUNNING }?.let { return it.text }
            items.lastOrNull()?.let { return it.text }
        }
        if (result.isNotEmpty()) return result
        job?.let { return it.request }
        return ""
    }

    companion object {
        const val MAX_ITEMS = 30

        /**
         * The feed from what the phone already receives: the main chat's rows after [after] (the call's start) and the
         * helper cards whose row is not in [oldCards] (started during this call, or still working).
         */
        fun build(job: FeedJob?, rows: List<ChatItem>, cards: List<LiveCard>, after: Long, oldCards: Set<String>, working: Boolean): Feed {
            val out = ArrayList<FeedItem>()
            var result = ""
            for (r in rows) {
                if (r.id <= after) continue
                val m = AssistCore.meta(r)
                if (m.optBoolean("call") || m.optBoolean("live")) continue
                val status = m.optString("status")
                when (r.kind) {
                    "activity", "helper" -> out += FeedItem("r" + r.id, AssistCore.stepLabel(r), stateOf(status.ifBlank { m.optString("state") }))
                    "question", "approval" -> if (AssistCore.waits(r)) out += FeedItem("r" + r.id, "Needs you: " + first(r.text), FeedState.NEEDS_YOU)
                    "agent" -> if (r.text.isNotBlank()) result = first(r.text)
                    "notice" -> if (m.optBoolean("error")) out += FeedItem("r" + r.id, first(r.text), FeedState.FAILED)
                }
            }
            val mine = cards.filter { it.row !in oldCards }
            for (c in mine) {
                val head = c.label
                if (c.working) {
                    c.steps.takeLast(3).forEachIndexed { i, s -> out += FeedItem("c${c.row}-${s.at}-$i", first(s.text), stateOf(s.status), head) }
                    out += FeedItem("c" + c.row, first(c.line.ifBlank { "Working" }), FeedState.RUNNING, head)
                } else out += FeedItem("c" + c.row, first(c.done.ifBlank { c.result.ifBlank { "Finished" } }), if (c.state == "failed" || c.state == "error") FeedState.FAILED else FeedState.DONE, head)
            }
            return Feed(job, out.takeLast(MAX_ITEMS), result, working || mine.any { it.working } || (job != null && job.sent == null))
        }

        private fun first(text: String) = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().replace(Regex("[*#`_]"), "").trim().take(160)

        private fun stateOf(s: String) = when (s) {
            "running", "working" -> FeedState.RUNNING
            "error", "failed" -> FeedState.FAILED
            else -> FeedState.DONE
        }
    }
}
