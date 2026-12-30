package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.BuildConfig
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * phone_crash_log: why the app closed (agent/Crashes.kt), for the linked computer. The log is in the app's own shared
 * folder, which Android lets no file tool open, so the app reads it out itself (31 Dec 2026).
 *
 * Lent with the phone's files, unlike phone_logs: it holds times, reasons and code lines only. [Crashes.read] lets
 * nothing else through, whatever is in the file. It changes nothing.
 */
class PhoneCrashLogTool(private val context: Context) : Tool {
    override val spec = ToolSpec("phone_crash_log",
        "Why the Agent phone app closed: each crash, freeze (ANR), out of memory or system kill, with its time, app version, memory and the code lines it was in. Newest last. Read only; never holds words from a chat.",
        schema(emptyList(), "last" to int("How many of the newest closings to return (default 20, at most 200)")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String = withContext(Dispatchers.IO) {
        val all = Crashes.read(context)
        val app = "Agent phone app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        if (all.isEmpty()) return@withContext "$app: it has not closed since it started keeping this log."
        val picked = all.takeLast(input.optInt("last", 20).coerceIn(1, 200))
        "$app, ${picked.size} of ${all.size} closing(s), newest last:\n" + picked.joinToString("\n\n").takeLast(60_000)
    }
}
