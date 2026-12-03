package com.past9.phoneaos.assist

import android.content.Context
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.media.VoiceToolContext
import com.past9.phoneaos.screen.Screens
import com.past9.phoneaos.tools.screenTools
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live drives the phone itself with the same screen tools the agents use: on the BACKGROUND screen, never his own.
 * Every gate is ScreenSession's (money apps, protected windows, approval before a send, payment or delete; with nobody
 * to approve in the voice, those are simply not done). Live never types a password. After each action it gets the list
 * of what is there with tap points, and a picture. After [MAX_FAILS] failed tries in a row it hands the job over.
 */
object LiveScreen {
    const val MAX_FAILS = 3
    val NAMES = listOf("screen_open_app", "screen_look", "screen_tap", "screen_type", "screen_swipe", "screen_key", "screen_wait", "screen_close")

    private fun s(d: String) = JSONObject().put("type", "STRING").put("description", d)
    private fun i(d: String) = JSONObject().put("type", "INTEGER").put("description", d)
    private fun b(d: String) = JSONObject().put("type", "BOOLEAN").put("description", d)
    private fun fn(name: String, description: String, required: List<String>, vararg props: Pair<String, JSONObject>): JSONObject {
        val p = JSONObject(); props.forEach { p.put(it.first, it.second) }
        val params = JSONObject().put("type", "OBJECT").put("properties", p)
        if (required.isNotEmpty()) params.put("required", JSONArray(required))
        return JSONObject().put("name", name).put("description", description).put("parameters", params)
    }

    fun declarations(): List<JSONObject> = listOf(
        fn("screen_open_app", "Open an app on the phone's background screen (their own screen is not touched) so you can use it for them. Returns a numbered list of what is on it, and a picture.", listOf("app"),
            "app" to s("App name or package"), "link" to s("Optional deep link to open inside it")),
        fn("screen_look", "Look at the background screen again: numbered list with tap points, and a picture.", emptyList()),
        fn("screen_tap", "Press something on the background screen, by element number (best), its words, or x and y.", emptyList(),
            "element" to i("Number from the last list"), "text" to s("Or its words"), "x" to i("Or x"), "y" to i("y"), "long" to b("Press and hold")),
        fn("screen_type", "Type into a field on the background screen. Never a password, PIN or card number.", listOf("text"),
            "text" to s("What to type"), "element" to i("The field's number"), "field" to s("Or its hint"), "submit" to b("Press Search/Go/Send after")),
        fn("screen_swipe", "Swipe on the background screen. 'up' shows what is further down.", listOf("direction"), "direction" to s("up, down, left or right"), "element" to i("Inside this element")),
        fn("screen_key", "Press a key on the background screen.", listOf("key"), "key" to s("back, enter, delete, search, tab")),
        fn("screen_wait", "Wait until words appear on the background screen.", emptyList(), "text" to s("Words to wait for"), "seconds" to i("At most, default 10")),
        fn("screen_close", "Close the background screen when the job is done.", emptyList()),
    )

    /** Whether an answer of a screen tool says the step did not happen. A good one lists the screen. */
    fun failed(name: String, out: String): Boolean = when (name) {
        "screen_close", "screen_wait" -> out.startsWith("failed")
        else -> !Regex("(?m)^\\s*\\[\\d+]").containsMatchIn(out) && !out.contains("[[image:")
    }

    /** Counts failed tries in a row. */
    class Strikes {
        var count = 0
            private set
        private val tried = ArrayList<String>()
        fun note(step: String, ok: Boolean): Boolean {
            tried += step + if (ok) "" else " (failed)"
            while (tried.size > 12) tried.removeAt(0)
            count = if (ok) 0 else count + 1
            return count >= MAX_FAILS
        }
        fun summary(): String = tried.joinToString("; ")
        fun clear() { count = 0; tried.clear() }
    }

    fun step(name: String, args: JSONObject): String = when (name) {
        "screen_open_app" -> "Opening ${args.optString("app")}"
        "screen_tap" -> "Pressing " + args.optString("text").ifBlank { if (args.has("element")) "item ${args.optInt("element")}" else "the screen" }
        "screen_type" -> "Typing \"${args.optString("text").take(40)}\""
        "screen_swipe" -> "Scrolling"
        "screen_key" -> "Pressing ${args.optString("key")}"
        "screen_wait" -> "Waiting for the app"
        "screen_close" -> "Closing the app"
        else -> "Looking at the app"
    }

    private val IMAGE = Regex("\\[\\[image:([^\\]]+)]]")

    data class Result(val text: String, val picture: String?)

    /** Runs one screen tool, then takes a fresh picture of the background screen. */
    suspend fun run(context: Context, name: String, args: JSONObject): Result {
        if (!Screens.on(context)) return Result("failed: the background screen is switched off in Settings.", null)
        val session = Screens.session(context)
        if (name == "screen_type" && (args.optBoolean("secret") || session.passwordField(if (args.has("element")) args.optInt("element") else null, args.optString("field"))))
            return Result("failed: that is a password field. You never type passwords: ask them to do that part.", null)
        val tool: Tool = screenTools(context).firstOrNull { it.spec.name == name && name in NAMES } ?: return Result("failed: no such tool $name.", null)
        val input = JSONObject(args.toString())
        if (name == "screen_open_app") input.put("owner", "Live")
        val ctx = VoiceToolContext(context)
        val out = runCatching { tool.run(input, ctx) }.getOrElse { "failed: ${it.message ?: "it did not run"}" }
        val shot = if (name == "screen_close" || failed(name, out)) null
            else IMAGE.find(out)?.groupValues?.get(1) ?: runCatching { IMAGE.find(session.look(ctx, "image", ""))?.groupValues?.get(1) }.getOrNull()
        return Result(IMAGE.replace(out, "(picture sent)").take(7_000), shot)
    }
}
