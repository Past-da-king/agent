package com.past9.phoneaos.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How the agent is powered. */
enum class PowerMode { NONE, API_KEY, SUBSCRIPTION }

/** Subscriptions people already pay for that come with a coding-agent CLI we can run in-app. */
enum class SubKind(val label: String, @androidx.annotation.StringRes val plan: Int, @androidx.annotation.StringRes val line: Int, @androidx.annotation.StringRes val needsPack: Int) {
    CLAUDE("Claude", com.past9.phoneaos.R.string.data_sub_claude_plan, com.past9.phoneaos.R.string.data_sub_claude_line, com.past9.phoneaos.R.string.data_sub_claude_needs_pack),
    CODEX("ChatGPT", com.past9.phoneaos.R.string.data_sub_codex_plan, com.past9.phoneaos.R.string.data_sub_codex_line, com.past9.phoneaos.R.string.data_sub_codex_needs_pack),
    OPENCODE("OpenCode", com.past9.phoneaos.R.string.data_sub_opencode_plan, com.past9.phoneaos.R.string.data_sub_opencode_line, com.past9.phoneaos.R.string.data_sub_opencode_line),
    ANTIGRAVITY("Antigravity", com.past9.phoneaos.R.string.data_sub_antigravity_plan, com.past9.phoneaos.R.string.data_sub_antigravity_line, com.past9.phoneaos.R.string.data_sub_antigravity_line),
}

enum class Provider(val label: String, val defaultModel: String, val helperModel: String, val baseUrl: String, val keyHint: String) {
    ANTHROPIC("Anthropic", "claude-sonnet-5-5", "claude-haiku-4-5-20251001", "https://api.anthropic.com/v1", "Paste your key here"),
    OPENAI("OpenAI", "gpt-5", "gpt-5-mini", "https://api.openai.com/v1", "Paste your key here"),
    GEMINI("Google Gemini", "gemini-flash-latest", "gemini-flash-lite-latest", "https://generativelanguage.googleapis.com/v1beta/openai", "Paste your key here"),
    DEEPSEEK("DeepSeek", "deepseek-flash", "deepseek-flash", "https://api.deepseek.com/v1", "Paste your key here"),
    OPENCODE_GO("OpenCode Go", "deepseek-v4.1-flash", "deepseek-v4.1-flash", "https://opencode.ai/zen/go/v1", "Paste your key here"),
    OPENCODE_ZEN("OpenCode Zen", "claude-haiku-4-5", "claude-haiku-4-5", "https://opencode.ai/zen/v1", "Paste your key here"),
    OPENROUTER("OpenRouter", "openrouter/auto", "openrouter/auto", "https://openrouter.ai/api/v1", "Paste your key here"),
    CUSTOM("Other (OpenAI-compatible)", "", "", "", "Paste your key here"),
}

/** A model the main agent may hand work to, with what the user says it's good for. id "" = the same as the main agent's. */
data class HelperModel(val id: String, val name: String, val tags: List<String> = emptyList()) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject().put("id", id).put("name", name).put("tags", org.json.JSONArray(tags))
    companion object {
        fun listFrom(raw: String?): List<HelperModel> = runCatching {
            val a = org.json.JSONArray(raw ?: return emptyList())
            (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
                HelperModel(o.optString("id"), o.optString("name").ifBlank { o.optString("id") }, o.optJSONArray("tags")?.let { t -> (0 until t.length()).map { t.getString(it) } }.orEmpty())
            } }
        }.getOrDefault(emptyList())
        /** What helpers can be good for: offered as tags in the helper sheet. */
        val PresetTags = listOf("Quick lookups", "Web research", "Browsing sites", "Writing", "Planning", "Apps and email", "Files and data", "Coding", "Hard problems", "Cheap bulk work")
    }
}

data class AgentSettings(
    val mode: PowerMode = PowerMode.NONE,
    val provider: Provider = Provider.ANTHROPIC,
    val model: String = Provider.ANTHROPIC.defaultModel,
    val helperModel: String = Provider.ANTHROPIC.helperModel,
    val hasKey: Boolean = false,
    val userName: String = "",
    val agentName: String = "Your agent",
    val speakReplies: Boolean = false,
    val composioEnabled: Boolean = false,
    val onboarded: Boolean = false,
    val baseUrl: String = "",
    /** The user opted in to plain http:// for their custom (self-hosted) server. Off by default. */
    val allowHttp: Boolean = false,
    val accent: String = "iris",
    val mascot: String = "scout",
    val subKind: SubKind = SubKind.CLAUDE,
    val whatsappBridge: Boolean = false,
    /** Apps whose notifications the agent may read (package names). Empty = none. */
    val notifApps: Set<String> = emptySet(),
    /** Browser profiles: separate cookie jars so work and personal accounts both stay signed in. */
    val browserProfiles: List<String> = listOf("Personal"),
    /** Model for the subscription path ("" = the CLI's default). */
    val subModel: String = "",
    /** Model the subscription's helpers run on ("" = the same as subModel). */
    val subHelperModel: String = "",
    /** The models helpers can run on for the current power (API provider or subscription), each tagged with what it's good for. Empty = just the one helper model. */
    val helperRoster: List<HelperModel> = emptyList(),
    /** Voice: who speaks the agent's replies and voice notes (system | gemini | openai | elevenlabs). */
    val ttsProvider: String = "system",
    val ttsVoice: String = "",
    /** Live voice calls with the agent (needs a provider with a realtime model, e.g. Gemini Live). */
    val liveEnabled: Boolean = false,
    /** Agent voice notes play by themselves when they arrive (music dips under them). On unless he turns it off. */
    val autoPlayEarphones: Boolean = true,
    /**
     * The reader (the voice that reads a reply out loud) speaks even with nothing plugged in. Off: it only speaks with
     * earphones or a headset connected, or another private route, so it never talks to a room. On by default: that is
     * how it behaved until 11 Dec 2026, when Ayanda asked for the switch.
     */
    val speakWithoutEarphones: Boolean = true,
    /** Which account and model each kind of turn runs on (issue #64). A kind with no entry runs on the default above. */
    val routes: Map<ModelRoute, RouteChoice> = emptyMap(),
    /**
     * Settings > Chat > "Show background agent messages" (Ayanda, 5 Dec 2026). Off: what the agent's own project chats,
     * helpers, routines and desks sent it folds into one quiet line in the chat. The key is this phone's own, named as
     * the desktop's, so the same switch means the same thing on both.
     */
    val showBackgroundMessages: Boolean = false,
    /** Material You: blend Android 12+ wallpaper tonal surfaces with the user's chosen accent. */
    val dynamicColor: Boolean = true,
) {
    val ready: Boolean get() = when (mode) {
        PowerMode.API_KEY -> hasKey
        PowerMode.SUBSCRIPTION -> true
        PowerMode.NONE -> false
    }
}

/**
 * Plain settings in SharedPreferences; secrets (API keys, OAuth tokens) in an
 * EncryptedSharedPreferences file keyed by the Android Keystore. Nothing leaves the phone.
 */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secrets: SharedPreferences = try {
        EncryptedSharedPreferences.create(
            context, "secrets",
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Throwable) {
        // Robolectric and a few broken keystores: fall back to private prefs rather than crash.
        context.getSharedPreferences("secrets_fallback", Context.MODE_PRIVATE)
    }

    private val whatsappBridgeDefault = run {
        if (prefs.contains("whatsappBridge")) return@run false
        @Suppress("DEPRECATION")
        val upgraded = context.packageManager.getPackageInfo(context.packageName, 0).let {
            it.lastUpdateTime > it.firstInstallTime
        }
        val legacy = upgraded || prefs.all.isNotEmpty()
        // Record only the new default, so filling in other preferences cannot switch it on next time.
        if (!legacy) prefs.edit().putBoolean("whatsappBridge", false).apply()
        legacy
    }

    private val _state = MutableStateFlow(read())
    val state: StateFlow<AgentSettings> = _state

    private fun read(): AgentSettings {
        val provider = runCatching { Provider.valueOf(prefs.getString("provider", Provider.ANTHROPIC.name)!!) }.getOrDefault(Provider.ANTHROPIC)
        return AgentSettings(
            mode = runCatching { PowerMode.valueOf(prefs.getString("mode", PowerMode.NONE.name)!!) }.getOrDefault(PowerMode.NONE),
            provider = provider,
            model = prefs.getString("model", null) ?: provider.defaultModel,
            helperModel = prefs.getString("helperModel", null) ?: provider.helperModel,
            hasKey = !secrets.getString("key_${provider.name}", null).isNullOrBlank(),
            userName = prefs.getString("userName", "") ?: "",
            agentName = prefs.getString("agentName", null)?.takeIf { it.isNotBlank() } ?: "Your agent",
            speakReplies = prefs.getBoolean("speakReplies", false),
            composioEnabled = !secrets.getString("composio", null).isNullOrBlank(),
            onboarded = prefs.getBoolean("onboarded", false),
            baseUrl = prefs.getString("baseUrl", null) ?: provider.baseUrl,
            allowHttp = prefs.getBoolean("allowHttp", false),
            accent = prefs.getString("accent", "iris") ?: "iris",
            mascot = prefs.getString("mascot", "scout") ?: "scout",
            subModel = prefs.getString("subModel_" + (prefs.getString("subKind", "CLAUDE") ?: "CLAUDE"), null) ?: "",
            subHelperModel = prefs.getString("subHelperModel_" + (prefs.getString("subKind", "CLAUDE") ?: "CLAUDE"), null) ?: "",
            ttsProvider = prefs.getString("ttsProvider", "system") ?: "system",
            ttsVoice = prefs.getString("ttsVoice", "") ?: "",
            liveEnabled = prefs.getBoolean("liveEnabled", false),
            autoPlayEarphones = prefs.getBoolean("autoPlayVoiceNotes", true),
            speakWithoutEarphones = prefs.getBoolean("speakWithoutEarphones", true),
            whatsappBridge = prefs.getBoolean("whatsappBridge", whatsappBridgeDefault),
            notifApps = prefs.getStringSet("notifApps", emptySet()) ?: emptySet(),
            browserProfiles = (prefs.getString("browserProfiles", null) ?: "Personal").split("\n").filter { it.isNotBlank() }.ifEmpty { listOf("Personal") },
            subKind = runCatching { SubKind.valueOf(prefs.getString("subKind", "CLAUDE")!!) }.getOrDefault(SubKind.CLAUDE),
            helperRoster = HelperModel.listFrom(prefs.getString(rosterKey(), null)),
            routes = ModelRoute.entries.mapNotNull { r -> RouteChoice.fromJson(prefs.getString("x_route_${r.name}", null))?.let { r to it } }.toMap(),
            showBackgroundMessages = prefs.getBoolean(com.past9.phoneaos.remote.Background.SETTING, false),
            dynamicColor = prefs.getBoolean("dynamicColor", true),
        )
    }

    /** One roster per API provider and per subscription, so switching back keeps what the user set up. */
    private fun rosterKey(): String = if (prefs.getString("mode", null) == PowerMode.SUBSCRIPTION.name) "roster_sub_" + (prefs.getString("subKind", "CLAUDE") ?: "CLAUDE")
        else "roster_api_" + (prefs.getString("provider", Provider.ANTHROPIC.name) ?: Provider.ANTHROPIC.name)

    fun setHelperRoster(list: List<HelperModel>) = edit {
        putString(rosterKey(), org.json.JSONArray(list.map { it.toJson() }).toString())
        // The first one is also the default helper model (older paths read this).
        // Cleared: helpers run on the agent's own model.
        val first = list.firstOrNull()?.id ?: if (prefs.getString("mode", null) == PowerMode.SUBSCRIPTION.name) "" else _state.value.model
        if (prefs.getString("mode", null) == PowerMode.SUBSCRIPTION.name) putString("subHelperModel_" + (prefs.getString("subKind", "CLAUDE") ?: "CLAUDE"), first) else putString("helperModel", first)
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) { prefs.edit().apply(block).apply(); _state.value = read() }

    fun setMode(mode: PowerMode) = edit { putString("mode", mode.name) }
    /** Another provider starts clean. Picking the same one again (Continue after Check key) keeps its server address and model. */
    fun setProvider(p: Provider) = edit {
        val same = prefs.getString("provider", null) == p.name
        putString("provider", p.name)
        if (!same) { remove("model"); remove("helperModel"); remove("baseUrl"); remove("allowHttp") }
    }
    fun setBaseUrl(url: String) = edit { putString("baseUrl", url.trim().trimEnd('/')) }
    fun setAllowHttp(on: Boolean) = edit { putBoolean("allowHttp", on) }
    fun setWhatsAppBridge(on: Boolean) = edit {
        putBoolean("whatsappBridge", on)
        if (!on) putLong("whatsappBridgeEpoch", whatsappBridgeEpoch() + 1)
    }
    internal fun whatsappBridgeEpoch(): Long = prefs.getLong("whatsappBridgeEpoch", 0)
    internal fun readWhatsAppQueue(): String? = secrets.getString("whatsapp_bridge_queue", null)
    internal fun writeWhatsAppQueue(value: String?) {
        check(secrets.edit().putString("whatsapp_bridge_queue", value).commit()) { "Couldn't save the WhatsApp queue." }
    }

    fun setNotifApp(pkg: String, on: Boolean) = edit { putStringSet("notifApps", (_state.value.notifApps.toMutableSet().apply { if (on) add(pkg) else remove(pkg) })) }
    fun addBrowserProfile(name: String) = edit { putString("browserProfiles", (_state.value.browserProfiles + name.trim()).distinct().joinToString("\n")) }
    fun removeBrowserProfile(name: String) = edit { putString("browserProfiles", _state.value.browserProfiles.filter { it != name }.ifEmpty { listOf("Personal") }.joinToString("\n")) }
    fun setSubModel(m: String) = edit { putString("subModel_" + _state.value.subKind.name, m) }
    fun setSubHelperModel(m: String) = edit { putString("subHelperModel_" + _state.value.subKind.name, m) }
    fun setTts(provider: String, voice: String) = edit { putString("ttsProvider", provider); putString("ttsVoice", voice) }
    fun setAutoPlayEarphones(on: Boolean) = edit { putBoolean("autoPlayVoiceNotes", on) }
    /**
     * Run this kind of turn on [provider]'s [model] (issue #64). Written to disk before it returns, and kept when the main
     * power source changes: a route is its own choice. A blank model clears the route.
     */
    fun setRoute(route: ModelRoute, provider: Provider, model: String) {
        if (model.isBlank()) return clearRoute(route)
        prefs.edit().putString("x_route_${route.name}", RouteChoice(provider, model.trim()).toJson()).commit(); _state.value = read()
    }
    /** Back to the default power source for this kind of turn. */
    fun clearRoute(route: ModelRoute) { prefs.edit().remove("x_route_${route.name}").commit(); _state.value = read() }
    /** The providers the user has saved a key for: the accounts a route can pick from. */
    fun accounts(): List<Provider> = Provider.entries.filter { !secrets.getString("key_${it.name}", null).isNullOrBlank() }
    fun setLive(on: Boolean) = edit { putBoolean("liveEnabled", on) }
    /** A voice key: its own, or the user's main API key when it's the same provider. */
    fun voiceKey(provider: String): String? = secrets.getString("voice_$provider", null)?.takeIf { it.isNotBlank() } ?: when (provider) {
        "gemini" -> apiKey(Provider.GEMINI); "openai" -> apiKey(Provider.OPENAI); else -> null
    }
    fun setVoiceKey(provider: String, key: String?) { secrets.edit().apply { if (key.isNullOrBlank()) remove("voice_$provider") else putString("voice_$provider", key.trim()) }.apply(); _state.value = read() }
    fun setSubKind(k: SubKind) = edit { putString("subKind", k.name) }
    fun setAccent(a: String) = edit { putString("accent", a) }
    fun setMascot(m: String) = edit { putString("mascot", m) }
    fun setDynamicColor(on: Boolean) = edit { putBoolean("dynamicColor", on) }
    fun setModel(model: String) = edit { putString("model", model.trim()) }
    fun setHelperModel(model: String) = edit { putString("helperModel", model.trim()) }
    fun setUserName(name: String) = edit { putString("userName", name.trim()) }
    fun setAgentName(name: String) = edit { putString("agentName", name.trim()) }
    fun setSpeakReplies(on: Boolean) = edit { putBoolean("speakReplies", on) }
    /** Settings > Voice: "Speak even when earphones are not connected". */
    fun setSpeakWithoutEarphones(on: Boolean) = edit { putBoolean("speakWithoutEarphones", on) }
    /** Settings > Chat: draw the agent's own background rows inline, muted (off: folded into one quiet line). */
    fun setShowBackgroundMessages(on: Boolean) = edit { putBoolean(com.past9.phoneaos.remote.Background.SETTING, on) }

    fun apiKey(p: Provider = _state.value.provider): String? = secrets.getString("key_${p.name}", null)
    fun setApiKey(p: Provider, key: String) { secrets.edit().putString("key_${p.name}", key.trim()).apply(); _state.value = read() }
    fun clearApiKey(p: Provider) { secrets.edit().remove("key_${p.name}").apply(); _state.value = read() }

    fun composioKey(): String? = secrets.getString("composio", null)
    fun setComposioKey(key: String?) {
        // Another key is another account: the apps learned for the old one aren't its apps.
        if (key?.trim() != composioKey()) prefs.edit().remove("composio_apps").remove("composio_app_tools").apply()
        secrets.edit().apply { if (key.isNullOrBlank()) remove("composio") else putString("composio", key.trim()) }.apply(); _state.value = read()
    }

    /** Apps this Composio account has connected that aren't in the popular list (slug -> description), learned as they turn up. */
    fun composioApps(): Map<String, String> = runCatching {
        org.json.JSONObject(prefs.getString("composio_apps", null) ?: "{}").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
    }.getOrDefault(emptyMap())
    /** The tools seen for the account's own apps (slug -> tool slugs, at most 15 each): they say what each app is for. */
    fun composioAppTools(): Map<String, List<String>> = runCatching {
        org.json.JSONObject(prefs.getString("composio_app_tools", null) ?: "{}").let { o ->
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } } }
        }
    }.getOrDefault(emptyMap())
    @Synchronized fun rememberComposioAppTools(tools: Map<String, List<String>>) {
        val all = composioAppTools().toMutableMap()
        tools.forEach { (slug, t) -> all[slug] = (all[slug].orEmpty() + t).distinct().take(15) }
        prefs.edit().putString("composio_app_tools", org.json.JSONObject(all.mapValues { org.json.JSONArray(it.value) } as Map<*, *>).toString()).apply()
    }

    @Synchronized fun rememberComposioApps(apps: Map<String, String>) {
        val all = composioApps().toMutableMap()
        apps.forEach { (slug, about) -> if (about.isNotBlank() || slug !in all) all[slug] = about }
        prefs.edit().putString("composio_apps", org.json.JSONObject(all as Map<*, *>).toString()).apply()
    }

    /** The user's own PayPal REST app (client ID and secret). Sandbox only for now: live mode isn't offered in the app yet. */
    fun paypal(): com.past9.phoneaos.paypal.PayPalCreds? {
        val id = secrets.getString("paypal_id", null)?.takeIf { it.isNotBlank() } ?: return null
        val secret = secrets.getString("paypal_secret", null)?.takeIf { it.isNotBlank() } ?: return null
        return com.past9.phoneaos.paypal.PayPalCreds(id, secret, live = false)
    }
    fun setPayPal(clientId: String?, secret: String?) {
        secrets.edit().apply {
            if (clientId.isNullOrBlank() || secret.isNullOrBlank()) { remove("paypal_id"); remove("paypal_secret") }
            else { putString("paypal_id", clientId.trim()); putString("paypal_secret", secret.trim()) }
        }.apply(); _state.value = read()
    }

    /** Stable per-install id: our Composio user id, so connections survive restarts. */
    fun installId(): String = prefs.getString("install_id", null) ?: ("phone-" + java.util.UUID.randomUUID().toString().take(12)).also {
        prefs.edit().putString("install_id", it).apply()
    }

    fun onboarded(): Boolean = prefs.getBoolean("onboarded", false)
    fun setOnboarded(v: Boolean) = edit { putBoolean("onboarded", v) }

    /** A per-install secret the localhost APIs require, so other apps on the phone cannot drive us. */
    fun localToken(): String = secrets.getString("local_token", null) ?: java.util.UUID.randomUUID().toString().also {
        secrets.edit().putString("local_token", it).apply()
    }

    // ---- automation from other apps (MacroDroid, Tasker: GitHub issue #18) ------------------------------------------

    private fun freshAutomationToken() = java.util.UUID.randomUUID().toString().replace("-", "").also {
        secrets.edit().putString("automation_token", it).apply()
    }

    /**
     * The token an automation app sends as `Authorization: Bearer <token>`. Made on first read (32 hex characters) and
     * never sent anywhere by us. Backed by encrypted preferences, so this is safe to call from a background thread.
     */
    fun automationToken(): String = secrets.getString("automation_token", null) ?: freshAutomationToken()

    /** Replace the token with a fresh one and return it: every macro holding the old one stops working at once. */
    fun rotateAutomationToken(): String = freshAutomationToken()

    /** Whether apps outside this one may fire routines and send instructions. Off until the user turns it on. */
    fun automationAllowed(): Boolean = extra("automation_allowed") == "true"

    fun setAutomationAllowed(on: Boolean) = setExtra("automation_allowed", if (on) "true" else null)

    /** The port the endpoint listens on; the next free one is used when something else holds it. */
    fun automationPort(): Int = extra("automation_port")?.toIntOrNull()?.takeIf { it in 1024..65535 }
        ?: com.past9.phoneaos.automation.AutomationServer.PORT

    fun setAutomationPort(port: Int) = setExtra("automation_port", port.toString())

    // ---- the agent runs MacroDroid and Tasker macros (the other direction of issue #18) ---------------------------------

    /** Macros the agent may run without asking, one per line, as the user typed them. Empty: every macro asks. */
    fun macroAllowlistText(): String = extra("macro_allowlist").orEmpty()
    fun setMacroAllowlistText(text: String) = setExtra("macro_allowlist", text.trim().ifEmpty { null })
    fun macroAllowlist(): List<String> = com.past9.phoneaos.automation.MacroRules.parseAllowlist(macroAllowlistText())

    /** MacroDroid's cloud webhook, for when the agent is on another device. Off until the user turns it on. */
    fun macroWebhookOn(): Boolean = extra("macro_webhook_on") == "true"
    fun setMacroWebhookOn(on: Boolean) = setExtra("macro_webhook_on", if (on) "true" else null)
    /** The device id from MacroDroid's webhook address (https://trigger.macrodroid.com/<id>/...). Kept encrypted. */
    fun macroWebhookId(): String = secrets.getString("macro_webhook_id", null).orEmpty()
    fun setMacroWebhookId(id: String) { secrets.edit().apply { val v = id.trim(); if (v.isEmpty()) remove("macro_webhook_id") else putString("macro_webhook_id", v) }.apply() }

    /** Settings > Media apps: the app the user picked to play music, and the one for video. Null is automatic. */
    fun mediaDefault(video: Boolean): String? = extra(if (video) "media_default_video" else "media_default_music")?.takeIf { it.isNotBlank() }
    fun setMediaDefault(video: Boolean, pkg: String) = setExtra(if (video) "media_default_video" else "media_default_music", pkg.ifBlank { null })

    /** Intents the agent may send without asking: one "action | package" per line, "*" for any app. */
    fun intentAllowlistText(): String = extra("intent_allowlist").orEmpty()
    fun setIntentAllowlistText(text: String) = setExtra("intent_allowlist", text.trim().ifEmpty { null })
    val intentSettings: com.past9.phoneaos.automation.IntentSettings get() = object : com.past9.phoneaos.automation.IntentSettings {
        override fun intentAllowlist() = com.past9.phoneaos.automation.IntentRules.parseAllowlist(intentAllowlistText())
    }

    /** The same, in the shape the macrodroid_run tool reads. */
    val macroSettings: com.past9.phoneaos.automation.MacroSettings get() = object : com.past9.phoneaos.automation.MacroSettings {
        override fun macroAllowlist() = this@SettingsStore.macroAllowlist()
        override fun macroWebhookOn() = this@SettingsStore.macroWebhookOn()
        override fun macroWebhookId() = this@SettingsStore.macroWebhookId()
    }

    /** Encrypted storage for other secrets (machine passwords and keys). */
    fun secret(key: String): String? = secrets.getString("s_$key", null)
    fun setSecret(key: String, value: String?) { secrets.edit().apply { if (value.isNullOrEmpty()) remove("s_$key") else putString("s_$key", value) }.apply() }

    // ---- browser: sites that need advanced browser features, and the agent's voice in WhatsApp calls --------------------

    /** Sites the browser lets use shared memory (SharedArrayBuffer). Starts as [com.past9.phoneaos.browser.IsolatedOrigins.DEFAULT]; an emptied list stays empty. */
    // These are written to disk before the call returns (commit, not apply): a switch the user just turned on must
    // not be lost when the app is killed a moment later, as an update over adb does. Keys, all in the "settings"
    // preferences file and unchanged since they were added: x_isolated_origins and x_call_bridge_on (0.15.33),
    // x_call_test_on and x_call_test_numbers (0.15.34). SettingsCarryOverTest pins them.
    fun isolatedOrigins(): List<String> = com.past9.phoneaos.browser.IsolatedOrigins.parse(extra("isolated_origins"))
    /** Adds what the user typed. Returns why not, or null when it was added. */
    fun addIsolatedOrigin(input: String): String? {
        val (list, error) = com.past9.phoneaos.browser.IsolatedOrigins.add(isolatedOrigins(), input)
        if (error == null) setExtraNow("isolated_origins", com.past9.phoneaos.browser.IsolatedOrigins.encode(list))
        return error
    }
    fun removeIsolatedOrigin(origin: String) =
        setExtraNow("isolated_origins", com.past9.phoneaos.browser.IsolatedOrigins.encode(com.past9.phoneaos.browser.IsolatedOrigins.remove(isolatedOrigins(), origin)))

    /** Let the agent speak in WhatsApp Web calls (the call audio bridge). Off until the user turns it on. */
    fun callBridgeOn(): Boolean = extra("call_bridge_on") == "true"
    fun setCallBridgeOn(on: Boolean) = setExtraNow("call_bridge_on", if (on) "true" else null)

    /**
     * Calling switched on for a test account (see [com.past9.phoneaos.browser.CallTestAccounts]). Off until the user
     * turns it on, and never on without a number: the numbers are the user's own, typed in Settings > Browser.
     */
    fun callTestNumbers(): List<String> = com.past9.phoneaos.browser.CallTestAccounts.parse(extra("call_test_numbers"))
    fun callTestOn(): Boolean = extra("call_test_on") == "true" && callTestNumbers().isNotEmpty()
    /** Turning it on needs a marked number. True when the switch now stands as asked. */
    fun setCallTestOn(on: Boolean): Boolean {
        if (on && callTestNumbers().isEmpty()) return false
        setExtraNow("call_test_on", if (on) "true" else null); return true
    }
    /** Adds what the user typed. Returns why not, or null when it was added. */
    fun addCallTestNumber(input: String): String? {
        val (list, error) = com.past9.phoneaos.browser.CallTestAccounts.add(callTestNumbers(), input)
        if (error == null) setExtraNow("call_test_numbers", com.past9.phoneaos.browser.CallTestAccounts.encode(list))
        return error
    }
    /** Removing the last number turns the switch off with it. */
    fun removeCallTestNumber(number: String) {
        val left = com.past9.phoneaos.browser.CallTestAccounts.remove(callTestNumbers(), number)
        setExtraNow("call_test_numbers", if (left.isEmpty()) null else com.past9.phoneaos.browser.CallTestAccounts.encode(left))
        if (left.isEmpty()) setExtraNow("call_test_on", null)
    }

    fun extra(key: String): String? = prefs.getString("x_$key", null)
    fun setExtra(key: String, value: String?) { prefs.edit().apply { if (value == null) remove("x_$key") else putString("x_$key", value) }.apply() }

    /** The same store as [setExtra], but on disk before it returns. For the few switches that must survive the app being killed right after. */
    fun setExtraNow(key: String, value: String?) { prefs.edit().apply { if (value == null) remove("x_$key") else putString("x_$key", value) }.commit() }

    fun resetAll() { prefs.edit().clear().apply(); secrets.edit().clear().apply(); _state.value = read() }
}
