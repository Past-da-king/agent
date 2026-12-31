package com.past9.phoneaos.remote

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What this phone keeps for "Send to another chat": the copies (and those still waiting to go), the last chats he used, his choice for the chip. */
data class SendToState(
    val copies: List<SentCopy> = emptyList(),
    val recent: List<String> = emptyList(),
    /** What each chat runs on, as last heard, so the list still says it offline. */
    val models: Map<String, String> = emptyMap(),
    /** His projects as last seen: he can queue a message for one before the link is back. */
    val projects: List<ProjectInfo> = emptyList(),
    /** The one-tap chip under his newest message, and where it goes: "" the last chat used, "main", or a project. */
    val chip: Boolean = true,
    val pick: String = "",
) {
    fun of(source: String): List<SentCopy> = copies.filter { it.source == source }
    fun targets(main: String, from: String) = SendToChat.targets(projects, main, from, recent)
    fun direct(main: String, from: String) = SendToChat.direct(projects, main, from, recent, pick)
}

/** One small file, written whole each time, so a copy he asked for survives a restart. */
class SendToStore(private val file: File) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SendToState> = _state

    @Synchronized fun update(change: (SendToState) -> SendToState): SendToState {
        val was = _state.value
        val next = change(was).let { it.copy(copies = trim(it.copies)) }
        if (next == was) return was
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(write(next))
        if (!part.renameTo(file)) { part.copyTo(file, overwrite = true); part.delete() }
        _state.value = next
        return next
    }

    /** Settle one copy. Once a computer has it only the line is kept, never his words. */
    fun settle(id: String, state: SentCopy.State, why: String = "") = update { s ->
        s.copy(copies = s.copies.map { c ->
            if (c.id != id) c else if (state == SentCopy.State.SENT) c.copy(state = state, why = "", text = "", files = emptyList(), takeId = null) else c.copy(state = state, why = why)
        })
    }

    private fun trim(copies: List<SentCopy>): List<SentCopy> {
        var over = copies.size - SendToChat.KEPT
        return if (over <= 0) copies else copies.filterNot { it.state == SentCopy.State.SENT && over-- > 0 }
    }

    private fun write(s: SendToState): String = JSONObject()
        .put("copies", JSONArray(s.copies.map { it.toJson() })).put("recent", JSONArray(s.recent)).put("models", JSONObject(s.models))
        .put("projects", JSONArray(s.projects.map { p ->
            JSONObject().put("id", p.id).put("name", p.name).put("hidden", p.hidden).put("chats", JSONArray(p.chats))
                .put("icon", JSONObject().put("glyph", p.glyph).put("color", p.color).put("image", p.image))
        })).put("chip", s.chip).put("pick", s.pick).toString()

    private fun load(): SendToState = runCatching {
        val o = JSONObject(file.readText())
        val models = o.optJSONObject("models")
        SendToState(
            o.optJSONArray("copies")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(SentCopy::of) } }.orEmpty(),
            o.optJSONArray("recent").strings(), models?.keys()?.asSequence()?.associateWith { models.optString(it) }.orEmpty(),
            RunningList.projects(o.optJSONArray("projects")), o.optBoolean("chip", true), o.optString("pick"),
        )
    }.getOrDefault(SendToState())

    companion object {
        @Volatile private var store: SendToStore? = null
        fun of(context: Context): SendToStore = store ?: synchronized(this) {
            store ?: SendToStore(File(context.applicationContext.filesDir, "send-to/state.json")).also { store = it }
        }
    }
}
