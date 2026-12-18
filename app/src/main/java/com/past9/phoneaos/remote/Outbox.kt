package com.past9.phoneaos.remote

import com.past9.phoneaos.data.ChatItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * His messages on their way to a computer, kept in the phone's database until a computer has them (8 Dec 2026).
 *
 * A message used to live only in memory while the phone looked for a computer that would take it (up to 10 minutes,
 * SendFlow.GIVE_UP_MS). The bubble on screen (the send's echo row) said nothing about it. If Android killed the app in
 * that time, the bubble looked sent and no computer ever got the words. Now the echo row IS the outbox entry: its meta
 * carries everything needed to send it again (the words, the pictures and files, the send id), so a restart or a new
 * link sends it again with the SAME send id, and the computer ignores a send id it already has. The bubble reads the
 * entry: "Sending" while it is on its way, "Not sent" with tap-to-retry when it gave up.
 */
object Outbox {
    /** One message waiting for a computer. */
    data class Entry(
        val sendId: String,
        val sentAt: Long,
        val text: String,
        val images: List<String>,
        val files: List<String>,
        /** The dictation take uploaded beside it (instant send), if any. */
        val takeId: String?,
        /** Why the last try gave up; empty while it is still on its way. */
        val failed: String,
        /** A voice message (voice/VoiceMessage.kt): the take is his recording, shown as audio. */
        val voice: Boolean = false,
    )

    enum class State { NONE, SENDING, FAILED }

    /** A message kept for longer than this without reaching a computer is not sent by itself any more: he taps to send it. */
    const val AUTO_RESEND_MS = 24L * 3_600_000L

    /** The echo row for a message just sent: on screen at once, and kept until a computer has it. */
    fun echo(sendId: String, words: String, at: Long, images: List<String>, files: List<String>, takeId: String?, ids: RemoteIds, voice: Boolean = false): ChatItem {
        val box = JSONObject().put("sendId", sendId).put("sentAt", at).put("text", words)
            .put("images", JSONArray(images)).put("files", JSONArray(files)).put("failed", "")
        if (takeId != null) box.put("takeId", takeId)
        val meta = JSONObject().put("pending", true).put("rid", RemoteRows.sentRowId(sendId)).put("outbox", box)
        // A voice message shows as his recording at once, before the computer's own row lands on this one.
        if (voice && takeId != null) {
            box.put("voice", true)
            meta.put("voice", com.past9.phoneaos.voice.VoiceMessage.voiceMeta(takeId)).put("dictation", JSONObject().put("id", takeId).put("pending", true))
        }
        // The bubble shows his pictures and the names of his files while they are on their way.
        if (images.isNotEmpty()) meta.put("images", JSONArray(images))
        if (files.isNotEmpty()) meta.put("files", JSONArray(files.map { java.io.File(it).name }))
        return ChatItem(ids.local(RemoteRows.sentRowId(sendId), at), "user", words, meta.toString(), at)
    }

    /** The outbox entry a row carries, or null when it is not waiting for a computer. */
    fun entry(meta: String): Entry? {
        val m = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: return null
        val b = m.optJSONObject("outbox") ?: return null
        val id = b.optString("sendId")
        if (id.isBlank()) return null
        return Entry(id, b.optLong("sentAt"), b.optString("text"), b.optJSONArray("images").strings(), b.optJSONArray("files").strings(),
            b.optString("takeId").ifBlank { null }, b.optString("failed"), b.optBoolean("voice"))
    }

    fun state(meta: String): State {
        val e = entry(meta) ?: return State.NONE
        return if (e.failed.isNotBlank()) State.FAILED else State.SENDING
    }

    /** A computer has it: the row keeps its words and id (the computer's own row lands on it), the entry goes. */
    fun delivered(meta: String): String = runCatching {
        JSONObject(meta).apply { remove("outbox"); remove("pending") }.toString()
    }.getOrDefault(meta)

    /** It gave up for [why]: the bubble says "Not sent" and offers to try again. */
    fun failed(meta: String, why: String): String = runCatching {
        val m = JSONObject(meta)
        m.optJSONObject("outbox")?.put("failed", why.ifBlank { "Not sent" })
        m.toString()
    }.getOrDefault(meta)

    /** He tapped to try again: on its way once more. */
    fun retrying(meta: String): String = runCatching {
        val m = JSONObject(meta)
        m.optJSONObject("outbox")?.put("failed", "")
        m.toString()
    }.getOrDefault(meta)

    /**
     * Should this entry go again by itself (app start, a new link)? Yes while it is on its way, and also when it gave up
     * only because no computer could be reached (18 Dec 2026, his holiday on a rural signal: a message written in a dead
     * spot must leave by itself when the signal comes back, not wait for a tap). Never one a day old: he decides those.
     */
    fun resendsByItself(e: Entry, now: Long): Boolean = now - e.sentAt < AUTO_RESEND_MS && (e.failed.isBlank() || waitsForSignal(e))

    /** It gave up because nothing answered (no signal, no computer), not because a computer refused it. */
    fun waitsForSignal(e: Entry): Boolean = e.failed == SendFlow.NO_BRAIN || e.failed.startsWith(OFFLINE)

    /** The reason written when the phone had no network at all while it tried. */
    const val OFFLINE = "No signal"

}
