package com.past9.phoneaos.remote

import android.content.Context
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * "Give to a helper" (31 Dec 2026): a message he wrote starts one normal helper with his exact words and files, and that
 * helper answers him in the same chat itself. The phone sends only WHICH message and which model; the computer reads the
 * message where it keeps it (desktop runtime/give.ts). Only his tap starts one: no agent tool reaches any of this.
 */

/** One of the helper models in his settings, as the computer lists them (the last one he used first). */
data class GiveModel(val account: String, val model: String, val name: String, val ready: Boolean = true, val why: String = "",
                     /** One of his general helper models, so it can be the default; a project's own model cannot. */
                     val general: Boolean = true) {
    /** "Account · model": the model is what he picks by, the account goes under it. */
    val title: String get() = name.substringAfterLast(" · ")
    val under: String get() = if (" · " in name) name.substringBeforeLast(" · ") else ""
    fun same(other: GiveModel) = account == other.account && model == other.model

    fun toJson(): JSONObject = JSONObject().put("account", account).put("model", model).put("name", name).put("ready", ready).put("why", why).put("general", general)

    companion object {
        fun of(o: JSONObject): GiveModel? {
            val account = o.optString("account").ifBlank { return null }
            return GiveModel(account, o.optString("model"), o.optString("name").ifBlank { o.optString("model").ifBlank { account } }, o.optBoolean("ready", true), o.optString("why"), o.optBoolean("general", true))
        }
    }
}

/** [default] is null when he set none, or when the one he set cannot run any more; [lost] is then its name. */
data class GiveChoices(val models: List<GiveModel>, val default: GiveModel? = null, val lost: String = "") {
    fun toJson(): JSONObject = JSONObject().put("models", JSONArray(models.map { it.toJson() })).put("default", default?.toJson() ?: JSONObject.NULL).put("lost", lost)

    /** A project's list beside the general one: only what is in both can be the default. */
    fun beside(main: GiveChoices): GiveChoices = copy(models = models.map { m -> m.copy(general = main.models.any(m::same)) })

    companion object {
        fun of(o: JSONObject?): GiveChoices? {
            val list = o?.optJSONArray("models") ?: return null
            val models = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(GiveModel::of) }
            val wanted = o.optJSONObject("default")
            return GiveChoices(models, models.firstOrNull { wanted != null && it.account == wanted.optString("account") && it.model == wanted.optString("model") }, o.optString("lost"))
        }
    }
}

/** What he asked for that has to reach a computer: a message given to a helper, or his words back to one. */
data class Giving(
    /** The id the computer keeps it under (the helper's own row, or his reply's), so it can only ever land once. */
    val id: String,
    /** The row of his message on the computer; for a reply, the helper it goes to. */
    val source: String,
    /** What the line says: the model's name, or the helper's. */
    val name: String,
    val at: Long,
    val account: String = "", val model: String = "",
    /** His words, for a reply only. A given message's words stay in its own row. */
    val text: String = "",
    val state: State = State.WAITING,
    val why: String = "",
) {
    /** CHOOSE: that model cannot run, so he picks another. */
    enum class State { WAITING, DONE, FAILED, CHOOSE }

    val isReply: Boolean get() = id.startsWith(REPLY)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("source", source).put("name", name).put("at", at).put("account", account).put("model", model)
        .put("text", text).put("state", state.name).put("why", why)

    companion object {
        const val GIVE = "give-"
        const val REPLY = "reply-"
        fun of(o: JSONObject): Giving? {
            val id = o.optString("id").ifBlank { return null }
            return Giving(id, o.optString("source"), o.optString("name"), o.optLong("at"), o.optString("account"), o.optString("model"), o.optString("text"),
                State.entries.firstOrNull { it.name == o.optString("state") } ?: State.FAILED, o.optString("why"))
        }
    }
}

/** A helper's own message to him (meta.helperAnswer), drawn as a message from that helper. */
data class HelperAnswer(val id: String, val name: String, val model: String, val state: String)

/** The rules, the same ones the iPhone has (ios/Sources/AgentProtocol/Give.swift). */
object Give {
    private const val KEPT = 200
    /** A second tap this soon after a give is a double tap, not a second wish. */
    private const val DOUBLE_TAP_MS = 5_000L

    private fun json(meta: String) = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()

    /** The computer's id of his message; it has one from the moment he sends it (Outbox.echo). */
    fun source(item: ChatItem): String = json(item.meta).optString("rid")

    /** His own words, whole: never a row an agent, a call or the app wrote, nor one still being written down. */
    fun mayGive(item: ChatItem): Boolean = source(item).isNotBlank() && SendToChat.payload(item) != null

    fun answerOf(meta: String): HelperAnswer? {
        if ("helperAnswer" !in meta) return null
        val o = json(meta).optJSONObject("helperAnswer") ?: return null
        val id = o.optString("id").ifBlank { return null }
        return HelperAnswer(id, o.optString("name").ifBlank { "Helper" }, o.optString("model"), o.optString("state").ifBlank { "done" })
    }

    /** Who his own reply went to: (helper id, its name). */
    fun replyTo(meta: String): Pair<String, String>? {
        if ("toHelper" !in meta) return null
        val o = json(meta).optJSONObject("toHelper") ?: return null
        return o.optString("id").ifBlank { return null } to o.optString("name").ifBlank { "Helper" }
    }

    /** A helper he started from a message of his: that message's row on the computer, or "". */
    fun givenFrom(item: ChatItem): String = if (item.kind == "helper" && "\"given\"" in item.meta) json(item.meta).optString("given") else ""

    fun mayStart(all: List<Giving>, source: String, model: GiveModel, now: Long): Boolean = all.none {
        !it.isReply && it.source == source && (it.state == Giving.State.WAITING ||
            (it.state == Giving.State.DONE && it.account == model.account && it.model == model.model && now - it.at < DOUBLE_TAP_MS))
    }

    /** Everything still to go is kept; the oldest finished ones make room. */
    fun trim(all: List<Giving>): List<Giving> {
        var over = all.size - KEPT
        return if (over <= 0) all else all.filterNot { it.state == Giving.State.DONE && over-- > 0 }
    }
}

/** [choices] null: the computer that answers cannot do this (an older version), or has not said yet, so nothing of it shows. */
data class GiveState(val choices: GiveChoices? = null, val all: List<Giving> = emptyList()) {
    fun of(source: String): List<Giving> = all.filter { !it.isReply && it.source == source }
    fun replies(helper: String): List<Giving> = all.filter { it.isReply && it.source == helper && it.state != Giving.State.DONE }
}

/** One small file, written whole each time: a tap is on disk before anything goes out, so it survives the app being stopped. */
class GiveStore(private val file: File) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<GiveState> = _state

    @Synchronized fun update(change: (GiveState) -> GiveState): GiveState {
        val was = _state.value
        val next = change(was).let { it.copy(all = Give.trim(it.all)) }
        if (next == was) return was
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(JSONObject().put("all", JSONArray(next.all.map { it.toJson() })).apply { next.choices?.let { put("choices", it.toJson()) } }.toString())
        if (!part.renameTo(file)) { part.copyTo(file, overwrite = true); part.delete() }
        _state.value = next
        return next
    }

    fun settle(id: String, state: Giving.State, why: String = "") = update { s ->
        s.copy(all = s.all.map { if (it.id != id) it else it.copy(state = state, why = why, text = if (state == Giving.State.DONE) "" else it.text) })
    }

    private fun load(): GiveState = runCatching {
        val o = JSONObject(file.readText())
        GiveState(GiveChoices.of(o.optJSONObject("choices")), o.optJSONArray("all")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Giving::of) } }.orEmpty())
    }.getOrDefault(GiveState())

    companion object {
        @Volatile private var store: GiveStore? = null
        fun of(context: Context): GiveStore = store ?: synchronized(this) {
            store ?: GiveStore(File(context.applicationContext.filesDir, "give/state.json")).also { store = it }
        }
    }
}
