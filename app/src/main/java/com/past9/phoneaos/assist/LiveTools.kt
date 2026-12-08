package com.past9.phoneaos.assist

import android.content.Context
import com.past9.phoneaos.Graph
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.automation.AndroidAppsTool
import com.past9.phoneaos.automation.AndroidIntentTool
import com.past9.phoneaos.media.VoiceToolContext
import com.past9.phoneaos.tools.LocationTool
import com.past9.phoneaos.tools.NotificationsTool
import com.past9.phoneaos.tools.WebFetchTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** What Live does ITSELF, at once, with the phone's own tools. Only real work goes to the main agent. */
object LiveTools {
    const val LOOK = "look_at_screen"
    const val LOCATION = "phone_location"
    const val NOTIFICATIONS = "read_notifications"
    const val WEB = "read_web_page"
    const val OPEN = "open_on_phone"
    const val APPS = "installed_apps"

    /** The phone tools that run through [run] ([LOOK] is the session's own: it sends the picture). */
    val PHONE = setOf(LOCATION, NOTIFICATIONS, WEB, OPEN, APPS)

    private fun str(d: String) = JSONObject().put("type", "STRING").put("description", d)

    private fun fn(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>): JSONObject {
        val o = JSONObject().put("name", name).put("description", description)
        val p = JSONObject(); props.forEach { p.put(it.first, it.second) }
        val params = JSONObject().put("type", "OBJECT").put("properties", p)
        if (required.isNotEmpty()) params.put("required", JSONArray(required))
        return o.put("parameters", params)
    }

    fun declarations(): List<JSONObject> = listOf(
        fn(LOOK, "Take one fresh look at what is on their screen right now. Call it ONLY when they ask: whether you can see their screen, what is on it, about a video, page, post or photo they are watching or reading, or this, that or here about something they are looking at. Never call it on your own. Call it BEFORE you answer, and again for every new question about the screen, even if you looked a moment ago: an earlier picture is out of date. Then answer from the picture."),
        fn(LOCATION, "Where the user is right now.", listOf("reason"), "reason" to str("Why, finishing 'so I can...'")),
        fn(NOTIFICATIONS, "Read the phone's recent notifications (messages, alerts) from the apps they allowed.", emptyList(),
            "app" to str("App name to filter, e.g. WhatsApp"), "query" to str("Words to look for")),
        fn(WEB, "Read one web page by its address, to answer from it.", listOf("url"), "url" to str("http(s) address")),
        fn(OPEN, "Open a web link, a map search or an app on their screen. Only when they ask you to open something. Never for playing media.", emptyList(),
            "url" to str("Link to open, e.g. https://... or geo:0,0?q=pharmacy"), "package" to str("App package name to open, from installed_apps")),
        fn(APPS, "Find apps installed on the phone (name and package).", emptyList(), "query" to str("A word in the app's name")),
    )

    /** The intent [OPEN] means, or null when neither a link nor an app was given. */
    fun openIntent(args: JSONObject): JSONObject? {
        val url = args.optString("url").trim()
        val pkg = args.optString("package").trim()
        if (url.isEmpty() && pkg.isEmpty()) return null
        val o = JSONObject().put("kind", "activity").put("action", if (url.isEmpty()) "android.intent.action.MAIN" else "android.intent.action.VIEW")
        if (url.isNotEmpty()) o.put("data", url)
        if (pkg.isNotEmpty()) o.put("package", pkg)
        return o
    }

    suspend fun run(context: Context, g: Graph, name: String, args: JSONObject): String = withContext(Dispatchers.IO) {
        val tool: Tool
        var input = args
        when (name) {
            LOCATION -> tool = LocationTool(context)
            NOTIFICATIONS -> tool = NotificationsTool(g.db.notifications()) { g.settings.state.value.notifApps }
            WEB -> tool = WebFetchTool()
            APPS -> tool = AndroidAppsTool(context)
            OPEN -> { input = openIntent(args) ?: return@withContext "failed: say a link or an app."; tool = AndroidIntentTool(context, g.settings.intentSettings) }
            else -> return@withContext "failed: no such tool $name."
        }
        withTimeoutOrNull(20_000) { runCatching { tool.run(input, VoiceToolContext(context)) }.getOrElse { "failed: ${it.message ?: "it did not run"}" } }?.take(6_000)
            ?: "failed: it took too long."
    }
}
