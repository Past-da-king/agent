package com.past9.phoneaos.remote

import com.past9.phoneaos.ui.VaultRef
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.system.AndroidPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The tools this phone lends to the agent on a linked computer (protocol s11): its browser, the notifications the
 * person let it read, its files, notifications and questions with buttons. They are the phone's own tools, the same
 * code the phone's agent uses. Each group can be switched off in Settings > Linked devices.
 */
object DeviceTools {
    /** group -> on by default. Shell (run_code) is never lent. */
    val GROUPS = linkedMapOf("browser" to true, "notifications" to true, "files" to true, "approval" to true, "phone" to true, "location" to true, "automation" to true,
        // The app's own log lines (phone_logs), for diagnosing a bad call without a cable. Off until he switches it on.
        "logs" to false)
    val LABELS = mapOf("browser" to com.past9.phoneaos.R.string.settings_browser, "notifications" to com.past9.phoneaos.R.string.link_group_notifications, "files" to com.past9.phoneaos.R.string.link_group_files,
        "approval" to com.past9.phoneaos.R.string.link_group_approval, "phone" to com.past9.phoneaos.R.string.link_group_phone, "location" to com.past9.phoneaos.R.string.link_group_location,
        "automation" to com.past9.phoneaos.R.string.link_group_automation, "logs" to com.past9.phoneaos.R.string.link_group_logs)

    /**
     * Every tool this phone lends to a linked computer, by name. A tool the phone has must be either here or in
     * [PHONE_ONLY] with the reason: LentToolsTest fails the build on one that is in neither, so a new tool can never
     * be left unreachable from the computer by accident. Learned tools (web_<app>_<tool>, app_<app>_<tool>) are lent too.
     */
    val LENT = setOf(
        "browser_upload", "browser_open", "site_probe", "site_catalog", "browser_read", "browser_click", "browser_type", "browser_press_key", "browser_wait_for", "browser_scroll",
        "browser_back", "browser_show_user", "browser_look", "browser_handoff", "browser_eval", "browser_network", "browser_console", "browser_call_voice", "place_whatsapp_call",
        "webapp_list", "webapp_test",
        "receive_file", "transfer_serve", "phone_file_get", "phone_files_organise", "notifications_read", "notifications_wait_code", "notification_act", "phone_files", "photos_recent", "ask_user", "request_approval", "notify_user", "phone_location", "location_live_start", "location_live_stop",
        "vault_confirm", "vault_enrol",
        "android_intent", "android_apps", "macrodroid_run", "play_media", "media_control",
        "screen_open_app", "screen_look", "screen_tap", "screen_type", "screen_swipe", "screen_key", "screen_wait", "screen_close", "screen_status",
        "screen_skill_save", "screen_skill_list", "screen_skill_run", "screen_skill_undo", "app_share",
        "phone_logs", "phone_crash_log",
    )

    /** Tools that stay on the phone on purpose, each with why. */
    val PHONE_ONLY: Map<String, String> = mapOf(
        "run_code" to "A shell on the phone is never lent.",
        "selfcheck_ping" to "The phone's own start-up check.",
        "now" to "The computer has its own clock tool.", "web_fetch" to "The computer fetches pages itself.", "report" to "Writes into the phone's own chat.",
        "files_pick" to "Opens a picker for the phone's own agent; a computer reads phone files with phone_files.",
        "media_frames" to "Works on files in the phone agent's own folders.", "media_transcribe" to "Works on files in the phone agent's own folders.",
        "voice_note" to "Speaks in the phone's own chat.", "profile_create" to "Profiles belong to the agent that runs; the computer has its own.",
        "location_get" to "Replaced for computers by phone_location.",
        "notifications_allow" to "Shows a permission prompt in the phone's own chat.", "notifications_stop" to "Changes the phone's own setting.",
        "webapp_guide" to "Teaching and saving a web app is done by the agent that owns it.", "webapp_save" to "Teaching and saving a web app is done by the agent that owns it.",
        "webapp_remove" to "Removing a learned app is the person's or the phone agent's call.",
        "watcher_save" to "Watchers run in the phone's own agent.",
    ) + listOf("paypal_create_invoice", "paypal_send_invoice", "paypal_get_invoice", "paypal_list_invoices", "paypal_cancel_invoice", "paypal_create_order", "paypal_get_order", "paypal_capture_order", "paypal_refund", "paypal_list_transactions", "paypal_recent")
        .associateWith { "PayPal keys live on the phone and money moves only with an approval in the phone's own chat." } + listOf("delegate", "helpers_status", "helper_steer", "helper_push", "helper_stop", "escalation_triage", "agent_pin", "agent_unpin", "agents_pinned").associateWith { "Runs the phone's own helpers; the computer has its own." } +
        listOf("routine_create", "routine_list", "routine_update", "routine_delete", "wake_schedule", "wake_list", "wake_cancel", "quiet_hours").associateWith { "The phone agent's own routines and wake-ups; the computer has its own." } +
        listOf("memory_search", "memory_save", "memory_get", "memory_update", "skill_save", "skill_find", "goal_create", "goal_update", "goal_delete", "task_add", "task_update", "task_delete", "task_list").associateWith { "The phone agent's own memory and tasks; a linked computer is the one that holds them." } +
        listOf("card_guide", "card_save", "card_update", "card_list", "card_show", "card_pin", "card_delete").associateWith { "Cards in the phone's own chat." } +
        listOf("machine_list", "machine_run", "machine_job_start", "machine_job_status", "machine_upload", "machine_download", "send_file", "machine_handoff", "machine_handoff_status", "machine_host_setup").associateWith { "The phone agent reaching computers; a computer does not need the phone for that." } +
        listOf("apps_connected", "apps_connect", "apps_find_tools", "apps_run").associateWith { "Connected apps run on the computer's own account." } +
        listOf("person_add", "person_log", "person_list", "person_get", "person_date_add", "gift_add").associateWith { "People live in the phone's own sealed store, which a linked computer cannot open yet." }

    fun groupOf(name: String): String? = when {
        name.startsWith("browser_") || name == "site_probe" || name == "site_catalog" || name == "place_whatsapp_call" -> "browser"
        name == "webapp_list" || name == "webapp_test" || name.startsWith("web_") -> "browser"
        name == "notifications_read" || name == "notifications_wait_code" || name == "notification_act" -> "notifications"
        name == "receive_file" || name == "transfer_serve" || name == "phone_files" || name == "photos_recent" || name == "phone_file_get" || name == "phone_files_organise" -> "files"
        // Times, reasons and code lines only, so it goes with his files and not with the raw log lines ("logs", off).
        name == "phone_crash_log" -> "files"
        name == "ask_user" || name == "request_approval" || name == "vault_confirm" || name == "vault_enrol" -> "approval"
        name == "notify_user" -> "phone"
        name == "phone_location" || name == "location_live_start" || name == "location_live_stop" -> "location"
        name == "phone_logs" -> "logs"
        name == "macrodroid_run" || name == "android_intent" || name == "android_apps" || name == "play_media" || name == "media_control" -> "automation"
        name.startsWith("screen_") || name.startsWith("app_") -> "screen"
        else -> null
    }

    fun allowed(context: Context, group: String): Boolean = if (group == "screen") com.past9.phoneaos.screen.Screens.on(context) else
        App.graph(context).settings.extra("remote_share_$group")?.let { it == "1" } ?: (GROUPS[group] ?: false)

    fun setAllowed(context: Context, group: String, on: Boolean) {
        App.graph(context).settings.setExtra("remote_share_$group", if (on) "1" else "0")
        if (group == "location" && !on) { LiveLocation.session = null; com.past9.phoneaos.system.ForegroundGuard.stop(context, LiveLocationService::class.java) }
    }

    private fun all(context: Context, session: RemoteSession? = null): List<Tool> {
        val g = App.graph(context)
        return com.past9.phoneaos.tools.browserTools(context) + listOf(
            com.past9.phoneaos.tools.NotificationsTool(g.db.notifications()) { g.settings.state.value.notifApps },
            com.past9.phoneaos.tools.NotificationActTool { g.settings.state.value.notifApps },
            com.past9.phoneaos.tools.PhoneFilesTool(context), ReceiveFileTool(context), TransferServeTool(context),
            // A computer's agent takes files from the phone and tidies its folders (8 Dec 2026).
            PhoneFileGetTool(context), com.past9.phoneaos.tools.PhoneFilesOrganiseTool(context),
            com.past9.phoneaos.tools.AskUserTool(), com.past9.phoneaos.tools.ApprovalTool(), com.past9.phoneaos.tools.NotifyTool(),
            com.past9.phoneaos.tools.PhoneLocationTool(context), LiveLocationStartTool(context, session), LiveLocationStopTool(context),
            // The computer's Vault lock: his fingerprint confirms each use of a locked item (vaultgate/).
            com.past9.phoneaos.vaultgate.VaultConfirmTool(context), com.past9.phoneaos.vaultgate.VaultEnrolTool(context),
            com.past9.phoneaos.tools.PhotosTool(context),
            com.past9.phoneaos.tools.PhoneLogsTool(), com.past9.phoneaos.tools.PhoneCrashLogTool(context),
            com.past9.phoneaos.tools.WaitForCodeTool(g.db, g.settings, com.past9.phoneaos.tools.NotificationsAllowTool(context, g.settings)),
            // The web apps this phone's agent taught itself, run in the phone's own signed-in browser.
            com.past9.phoneaos.connections.WebAppListTool(g.runtime.learned), com.past9.phoneaos.connections.WebAppTestTool(g.runtime.learned, g.runtime.pageRunner),
            com.past9.phoneaos.automation.AndroidIntentTool(context, g.settings.intentSettings), com.past9.phoneaos.automation.AndroidAppsTool(context),
            com.past9.phoneaos.automation.MacroDroidRunTool(context, g.settings.macroSettings),
        ) + com.past9.phoneaos.media.MediaTools.tools(context) + g.runtime.learned.apps.value.filter { !it.isScreen }.flatMap { a -> a.tools.map { com.past9.phoneaos.connections.LearnedCallTool(a.id, it, g.runtime.learned, g.runtime.pageRunner) } } +
            (if (com.past9.phoneaos.screen.Screens.on(context)) com.past9.phoneaos.tools.screenTools(context) + com.past9.phoneaos.tools.screenLearnedTools(context) else emptyList())
    }

    /** The tools this phone offers right now (only switched-on groups). */
    fun tools(context: Context, session: RemoteSession? = null): List<Pair<Tool, String>> =
        all(context, session).mapNotNull { t -> groupOf(t.spec.name)?.takeIf { allowed(context, it) }?.let { t to it } }

    private val READS = listOf("read", "look", "screenshot", "console", "catalog", "list", "search", "wait")

    /** DeviceTool[] for hello: { name, description, params, group, readOnly }. */
    fun catalogue(context: Context): JSONArray = JSONArray(tools(context).map { (t, group) ->
        JSONObject().put("name", t.spec.name).put("description", t.spec.description).put("params", t.spec.schema).put("group", group)
            .put("readOnly", group == "notifications" || (group == "location" && t.spec.name == "phone_location") || t.spec.name == "android_apps" || t.spec.name == "phone_crash_log" || t.spec.name == "screen_status" || t.spec.name == "screen_recordings" || t.spec.name == "screen_flow_list" || READS.any { t.spec.name.contains(it) })
    })

    /** Run one lent tool. Returns (ok, value or error); a value with pictures is a list of text and image parts. */
    suspend fun run(context: Context, name: String, args: JSONObject, deadlineMs: Long, session: RemoteSession? = null, command: JSONObject? = null): Pair<Boolean, Any> {
        val (tool, _) = tools(context, session).firstOrNull { it.first.spec.name == name }
            ?: return false to "This phone doesn't lend $name (it's off in its settings, or it has no such tool)."
        val out = withTimeoutOrNull(deadlineMs.coerceIn(1_000, 600_000)) { runCatching { tool.run(args, LentContext(context, session, command, name, args)) } }
            ?: return false to "The phone didn't finish $name in time."
        return out.fold({ true to shaped(name, it) }, { false to (it.message ?: it::class.java.simpleName) })
    }

    /**
     * What goes back over the wire. receive_file answers as an object ({ status, bytes, nextIndex | path }): the
     * computer's file relay reads it as one and refused the JSON text this used to send, so every chunk of every file
     * sent to the phone failed with "Invalid phone response" (8 Dec 2026, desktop devices/sync.ts). Everything else is
     * text, with pictures as parts.
     */
    internal fun shaped(name: String, value: String): Any =
        if (name == "receive_file" || name == "transfer_serve") runCatching { JSONObject(value) }.getOrElse { withImages(value) } else withImages(value)

    private val IMAGE = Regex("""\[\[image:([^\]]+)]]""")
    /** A whole file handed back to the computer that asked (phone_file_get): see [withImages]. */
    private val FILE = Regex("""\[\[file:([^\]]+)]]""")

    /** The most a file part carries inline (the desktop's device-file contract, 8 Dec 2026: about 1.1 MB). */
    const val MAX_INLINE_FILE = 1_100_000L

    /**
     * The phone's tools hand pictures over as [[image:/path]] lines and whole files as [[file:/path]] lines. Over the
     * wire they travel as parts (protocol s11): { type: "text", text }, { type: "image", mime, data (base64) } and
     * { type: "file", name, mime, size, data (base64) }; the computer that asked saves a file part in its
     * attachments/from-devices and gives its agent the path.
     */
    fun withImages(text: String): Any {
        val paths = IMAGE.findAll(text).map { it.groupValues[1] }.toList()
        val files = FILE.findAll(text).map { it.groupValues[1] }.toList()
        if (paths.isEmpty() && files.isEmpty()) return text
        val parts = JSONArray().put(JSONObject().put("type", "text").put("text", FILE.replace(IMAGE.replace(text, ""), "").trim()))
        for (p in paths) {
            val f = File(p)
            if (!f.isFile) continue
            val mime = if (p.endsWith(".png", true)) "image/png" else if (p.endsWith(".webp", true)) "image/webp" else "image/jpeg"
            parts.put(JSONObject().put("type", "image").put("mime", mime).put("data", java.util.Base64.getEncoder().encodeToString(f.readBytes())))
        }
        for (p in files) {
            val f = File(p)
            if (!f.isFile || f.length() > MAX_INLINE_FILE) continue
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
            parts.put(JSONObject().put("type", "file").put("name", f.name).put("mime", mime).put("size", f.length())
                .put("data", java.util.Base64.getEncoder().encodeToString(f.readBytes())))
        }
        return parts
    }

    /** A lent tool returns questions to its originating brain; unavailable older brains use the phone sheet. */
    private class LentContext(private val context: Context, private val session: RemoteSession?, command: JSONObject?, name: String, args: JSONObject) : ToolContext {
        private var verifiedRequest: JSONObject? = null
        private val questions = CommandQuestions(command?.optString("id").orEmpty(), JSONObject().put("tool", name).put("input", args),
            call = { method, values, timeout ->
                val connected = session ?: throw RpcException("Not connected to a computer right now.")
                connected.inFlight.during { connected.call(method, values, timeout) }
            },
            fallback = { question, options -> RemoteAsk.ask(context, question, options, session = session, request = verifiedRequest) },
            verifiedFallbackRequest = { verifiedRequest = it })
        override val agentLabel = "linked computer"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = questions.ask(question, options)
        override suspend fun askWithOrigin(question: String, options: List<String>, origin: JSONObject): String? = questions.ask(question, options, origin)
        override suspend fun notify(title: String, body: String) = App.graph(context).phone.notify(title, body)
    }
}

/** A question from the agent on another device: a notification with buttons, and the app's own question card in the chat. */
object RemoteAsk {
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    /** Chat row id -> notification id, for questions shown in the chat. */
    private val rows = ConcurrentHashMap<Long, Int>()
    private val next = AtomicInteger(7_100)

    fun itemIds(): Set<Long> = rows.keys.toSet()

    /** Answered by tapping the card in the chat. False when the row isn't one of these questions. */
    fun answerItem(itemId: Long, option: String): Boolean {
        val id = rows[itemId] ?: return false
        answer(id, option); return true
    }

    suspend fun ask(context: Context, question: String, options: List<String>, timeoutMs: Long = 600_000, session: RemoteSession? = null, request: JSONObject? = null): String? {
        val id = next.incrementAndGet()
        val d = CompletableDeferred<String>()
        waiting[id] = d
        val opts = options.ifEmpty { listOf("Yes", "No") }.take(3)
        // The same question as a card in the chat (the question and approval cards the app already draws).
        var row: Long? = null
        if (session != null) runCatching {
            val now = System.currentTimeMillis()
            val item = com.past9.phoneaos.data.ChatItem(session.ids.local("lent-ask-$id-$now", now), "question", question,
                JSONObject().put("options", JSONArray(opts)).put("whyBy", "Your agent").apply {
                    if (request != null && request.optString("id").isNotBlank() && request.optLong("at") > 0 && request.optString("text").isNotBlank()) put("request", JSONObject(request.toString()))
                }.toString(), now)
            session.db.chat().insert(item); row = item.id; rows[item.id] = id
        }
        // request_approval asks "APPROVAL|<action>|<details>".
        val parts = question.split('|', limit = 3)
        val approval = parts.size == 3 && parts[0] == "APPROVAL"
        val title = if (approval) context.getString(com.past9.phoneaos.R.string.link_ask_approve, parts[1]) else context.getString(com.past9.phoneaos.R.string.link_ask_title)
        val text = VaultRef.notice(if (approval) parts[2] else question)
        val b = NotificationCompat.Builder(context, AndroidPhone.CH_MESSAGES).setSmallIcon(com.past9.phoneaos.system.Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
            .setContentTitle(VaultRef.notice(title)).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setAutoCancel(true)
        if (VaultRef.contains(question)) {
            val chat = Intent(context, com.past9.phoneaos.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open", "chat")
            row?.let { chat.putExtra("item", it) }
            b.setContentIntent(PendingIntent.getActivity(context, id, chat,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        opts.forEachIndexed { i, o ->
            val pi = PendingIntent.getBroadcast(context, id * 10 + i, Intent(context, RemoteAnswerReceiver::class.java).putExtra("id", id).putExtra("option", o),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (!VaultRef.contains(o)) b.addAction(0, o, pi)
        }
        runCatching { NotificationManagerCompat.from(context).notify(id, b.build()) }
        val answer = try { withTimeoutOrNull(timeoutMs) { d.await() } } finally { waiting.remove(id) }
        row?.let { r ->
            rows.remove(r)
            runCatching { session!!.db.chat().get(r)?.let { session.db.chat().update(it.copy(meta = JSONObject(it.meta).put("answer", answer ?: "No answer").toString())) } }
        }
        runCatching { NotificationManagerCompat.from(context).cancel(id) }
        return answer
    }

    fun answer(id: Int, option: String) { waiting.remove(id)?.complete(option) }
}

class RemoteAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        RemoteAsk.answer(id, intent.getStringExtra("option") ?: return)
        NotificationManagerCompat.from(context).cancel(id)
    }
}

/** Device commands (protocol s5.2): things the agent on a computer does on this phone. Each is acked. */
class DeviceCommands(private val context: Context, private val session: RemoteSession) {
    /** Every command id seen: a repeat after a drop never runs twice (11 Nov 2026). */
    internal val ledger = CommandLedger()

    suspend fun handle(c: JSONObject) {
        val id = c.optString("id")
        if (id.isBlank()) return
        when (ledger.begin(id)) {
            CommandLedger.Verdict.RUNNING -> return
            CommandLedger.Verdict.DONE -> { deliver(id); return }
            CommandLedger.Verdict.RUN -> {}
        }
        // While it runs the link is kept up and the Wi-Fi and wake locks are held.
        val lease = session.jobStarted()
        try {
            val kind = c.optString("kind")
            if (kind == "tool") {
                val (ok, value) = DeviceTools.run(context, c.optString("tool"), c.optJSONObject("args") ?: JSONObject(), c.optLong("deadlineMs", 120_000), session, c)
                ledger.finish(id, "tool", ok, value)
            } else {
                val (ok, note) = runCatching { act(c) }.getOrElse { false to (it.message ?: "failed") }
                ledger.finish(id, kind.ifBlank { "command" }, ok, note)
            }
            deliver(id)
        } finally { session.jobEnded(lease) }
    }

    /** Give the computer the answer; if the link is down it waits in the ledger and goes with the next link. */
    private suspend fun deliver(id: String) {
        val r = ledger.get(id)?.takeIf { it.done } ?: return
        val ok = runCatching { session.call(if (r.kind == "tool") "device.result" else "device.ack", listOf(id, r.ok, r.value)) }.isSuccess
        if (ok) ledger.delivered(id)
    }

    /** A link came back: send every answer the computer has not had. */
    suspend fun resendUndelivered() { for ((id, _) in ledger.undelivered()) deliver(id) }

    private suspend fun act(c: JSONObject): Pair<Boolean, String> = when (c.optString("kind")) {
        "open_url" -> {
            val url = c.optString("url")
            val app = com.past9.phoneaos.miniapps.MiniAppRules.idFromLink(url)
            if (app != null) {
                // The computer's miniapp_open: bring the app up with that mini-app open.
                com.past9.phoneaos.miniapps.MiniAppsHub.pendingOpen.value = app
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)); true to "opened"
            } else if (com.past9.phoneaos.media.MediaIntentGuard.refusalForLink(url, com.past9.phoneaos.media.AndroidMediaTargets(context)) != null) false to com.past9.phoneaos.media.MediaIntentGuard.REASON
            else if (url.startsWith("/v1/")) receive(c.put("path", url), open = true)
            else if (url.startsWith("https://") || url.startsWith("http://")) {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true to "opened"
            } else false to "Not a web address."
        }
        "send_file" -> receive(c, open = false)
        "show_image" -> receive(c, open = true)
        "notify" -> { App.graph(context).phone.notify(c.optString("title").ifBlank { "Your agent" }, c.optString("body")); true to "shown" }
        else -> false to "This phone doesn't know ${c.optString("kind")}."
    }

    /**
     * Download the file with this phone's pass, into Downloads and into the chat: a card he can open or save
     * (7 Dec 2026). A file that only appeared in Downloads was a file he never saw, so the chat gets the copy and a
     * row the chat draws as that card.
     */
    private suspend fun receive(c: JSONObject, open: Boolean): Pair<Boolean, String> {
        val (api, url) = session.downloader() ?: return false to "Not connected."
        val src = c.optString("url").takeIf { it.startsWith("/v1/") } ?: c.optString("path").ifBlank { c.optString("url") }
        if (src.isBlank()) return false to "No file named."
        val name = c.optString("name").ifBlank { Uri.decode(src.substringAfterLast('/').substringAfterLast("path=")).substringAfterLast('/').substringAfterLast('\\') }.ifBlank { "file" }
        var saved: Uri? = null
        var mime = "application/octet-stream"
        var kept: java.io.File? = null
        api.download(url, src, session.pass) { input, type ->
            mime = type?.substringBefore(';')?.takeIf { it.isNotBlank() } ?: mimeOf(name)
            // One copy inside the app for the chat card, and one in Downloads as before.
            val temp = java.io.File(context.cacheDir, "incoming/" + name.replace(Regex("[\\\\/]"), "_")).apply { parentFile?.mkdirs() }
            temp.outputStream().use { out -> input.copyTo(out) }
            kept = runCatching { FileCards.copy(context, name, temp) }.getOrNull()
            saved = save(name, mime, temp.inputStream())
            runCatching { temp.delete() }
        }
        val uri = saved ?: return false to "Couldn't save it."
        kept?.let { file -> runCatching { FileCards.added(session.db, file, name, mime, session.brainName()) } }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (open) runCatching { context.startActivity(view) }
        val pi = PendingIntent.getActivity(context, name.hashCode(), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, AndroidPhone.CH_MESSAGES).setSmallIcon(com.past9.phoneaos.system.Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
            .setContentTitle(name).setContentText(context.getString(com.past9.phoneaos.R.string.link_saved_downloads)).setContentIntent(pi).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(context).notify(name.hashCode(), n) }
        return true to "saved to Downloads as $name"
    }

    private fun save(name: String, mime: String, input: java.io.InputStream): Uri {
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = context.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime); put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("Downloads is not available.")
            cr.openOutputStream(uri)!!.use { input.copyTo(it) }
            cr.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        }
        // Android 9: the app's own folder, opened through its file provider (no storage permission needed).
        val f = File(context.filesDir, "downloads/linked/$name").apply { parentFile?.mkdirs() }
        f.outputStream().use { input.copyTo(it) }
        return FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    }

    private fun mimeOf(name: String): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
}
