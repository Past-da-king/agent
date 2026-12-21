package com.past9.phoneaos.agent

import android.content.Context
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SubKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

data class ModelInfo(val id: String, val name: String, val vision: Boolean, val released: String, val note: String = "")

/**
 * Which models the user can pick, always current: we ask the provider itself what the key can use
 * (its /models list), and enrich that from models.dev (names, image support, release dates) so the
 * newest sit on top. Nothing is hard-coded except the Claude subscription aliases, which Claude
 * Code always maps to the newest Opus/Sonnet/Haiku.
 */
object ModelCatalog {
    private val devIds = mapOf(
        Provider.ANTHROPIC to "anthropic", Provider.OPENAI to "openai", Provider.GEMINI to "google", Provider.DEEPSEEK to "deepseek",
        Provider.OPENROUTER to "openrouter", Provider.OPENCODE_GO to "opencode-go", Provider.OPENCODE_ZEN to "opencode",
    )
    private val notChat = Regex("(?i)embed|tts|whisper|transcri|dall-e|image-gen|imagen|moderation|realtime|audio|veo|aqa|search-preview|babbage|davinci|computer-use")

    /** models.dev, cached for a day: the public, community-kept catalogue of every provider's models. */
    private suspend fun catalogue(context: Context): JSONObject? = withContext(Dispatchers.IO) {
        val f = File(context.cacheDir, "models-dev.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 86_400_000L) return@withContext runCatching { JSONObject(f.readText()) }.getOrNull()
        runCatching {
            sharedHttp.newCall(Request.Builder().url("https://models.dev/api.json").build()).execute().use { r ->
                val t = r.body!!.string(); if (r.isSuccessful) { f.writeText(t); JSONObject(t) } else null
            }
        }.getOrNull() ?: runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    private fun info(id: String, meta: JSONObject?): ModelInfo {
        val inputs = meta?.optJSONObject("modalities")?.optJSONArray("input")
        val vision = meta?.optBoolean("attachment") == true || (inputs != null && (0 until inputs.length()).any { inputs.getString(it) == "image" })
        return ModelInfo(id, meta?.optString("name")?.takeIf { it.isNotBlank() } ?: id, vision, meta?.optString("release_date").orEmpty())
    }

    /** Models this key can actually use, newest first. */
    suspend fun forKey(context: Context, p: Provider, key: String, baseUrl: String, allowHttp: Boolean = false): List<ModelInfo> = withContext(Dispatchers.IO) {
        val base = baseUrl.ifBlank { p.baseUrl }.trimEnd('/')
        HttpPolicy.check(base, allowHttp)
        val dev = catalogue(context)?.optJSONObject(devIds[p] ?: "")?.optJSONObject("models")
        val req = Request.Builder().url("$base/models").apply {
            header("User-Agent", USER_AGENT)
            if (p == Provider.ANTHROPIC) { header("x-api-key", key); header("anthropic-version", "2023-06-01") } else header("Authorization", "Bearer $key")
            if (p == Provider.OPENCODE_GO || p == Provider.OPENCODE_ZEN) header("x-opencode-session", "models-" + java.util.UUID.randomUUID())
        }.build()
        val ids = runCatching {
            sharedHttp.newCall(req).execute().use { r ->
                val arr = JSONObject(r.body!!.string()).optJSONArray("data") ?: org.json.JSONArray()
                (0 until arr.length()).map { arr.getJSONObject(it).optString("id").removePrefix("models/") }
            }
        }.getOrDefault(emptyList()).ifEmpty { dev?.keys()?.asSequence()?.toList().orEmpty() }
        // Google still LISTS Gemini 2.5 but refuses it for new keys ("no longer available to new users"),
        // so picking it from the list failed the key check. Offer the always-current aliases instead.
        val usable = if (p == Provider.GEMINI) listOf("gemini-flash-latest", "gemini-flash-lite-latest", "gemini-pro-latest") + ids.filter { !it.startsWith("gemini-2.") && !it.startsWith("gemini-1.") } else ids
        usable.filter { it.isNotBlank() && !notChat.containsMatchIn(it) }.distinct()
            .map { info(it, dev?.optJSONObject(it)) }
            .sortedWith(compareByDescending<ModelInfo> { it.released }.thenBy { it.id })
    }

    /**
     * Every Claude model the user's own subscription can use, straight from Anthropic, with the
     * OAuth token Claude Code saved when they signed in (the same way A.O.S fills its picker).
     */
    private suspend fun claudeLive(context: Context): List<ModelInfo>? = withContext(Dispatchers.IO) {
        val home = File(context.filesDir, "runtime/home")
        val token = runCatching { JSONObject(File(home, ".claude/.credentials.json").readText()).getJSONObject("claudeAiOauth").getString("accessToken") }.getOrNull()
            ?: runCatching { File(context.filesDir, "runtime/.token-claude").readText().trim().takeIf { it.startsWith("sk-ant-") } }.getOrNull()
            ?: return@withContext null
        runCatching {
            val req = Request.Builder().url("https://api.anthropic.com/v1/models?limit=50").header("Authorization", "Bearer $token")
                .header("anthropic-version", "2023-06-01").header("anthropic-beta", "oauth-2025-04-20").build()
            sharedHttp.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val arr = JSONObject(r.body!!.string()).optJSONArray("data") ?: return@use null
                listOf(ModelInfo("", "Default", true, "", "Whatever Claude Code picks for your plan")) + (0 until arr.length()).map { i ->
                    val m = arr.getJSONObject(i)
                    ModelInfo(m.optString("id"), m.optString("display_name").ifBlank { m.optString("id") }, true, m.optString("created_at").take(10))
                }
            }
        }.getOrNull()
    }

    /** Subscriptions: Claude Code takes aliases that always point at the newest model of each tier. */
    suspend fun forSubscription(context: Context, kind: SubKind): List<ModelInfo> = when (kind) {
        SubKind.CLAUDE -> claudeLive(context) ?: listOf(
            ModelInfo("", "Default", true, "", "Whatever Claude Code picks for your plan"),
            ModelInfo("opus", "Opus (latest)", true, "", "Most capable. Uses your limits fastest"),
            ModelInfo("sonnet", "Sonnet (latest)", true, "", "The everyday choice: smart and quick"),
            ModelInfo("fable", "Fable (latest)", true, "", ""),
            ModelInfo("haiku", "Haiku (latest)", true, "", "Fastest and lightest on your limits"),
        )
        SubKind.CODEX -> {
            // The user's own ChatGPT plan can run more (and newer) models than the public models.dev
            // catalogue knows about (gpt-6.x, gpt-5.6 luna, ...). Codex CLI keeps the authoritative,
            // plan-specific list in its own cache, so read that first; fall back to models.dev only
            // when the cache isn't there yet (fresh install, before Codex has run once).
            val cache = runCatching {
                val f = File(context.filesDir, "runtime/home/.codex/models_cache.json")
                if (!f.exists()) null else JSONObject(f.readText())
            }.getOrNull()
            val cached = cache?.optJSONArray("models")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.optJSONObject(i) ?: return@mapNotNull null
                    val slug = m.optString("slug").ifBlank { m.optString("model") }
                    if (slug.isBlank()) return@mapNotNull null
                    if (m.optBoolean("hidden")) return@mapNotNull null
                    if (notChat.containsMatchIn(slug)) return@mapNotNull null
                    ModelInfo(slug, m.optString("display_name").ifBlank { slug }, true, "")
                }
            }?.distinctBy { it.id }?.sortedBy { it.id }
            if (!cached.isNullOrEmpty()) cached
            else {
                val dev = catalogue(context)?.optJSONObject("openai")?.optJSONObject("models")
                val ids = dev?.keys()?.asSequence()?.filter { it.startsWith("gpt-5") && !notChat.containsMatchIn(it) }?.toList().orEmpty()
                listOf(ModelInfo("", "Codex default", true, "", "Whatever Codex recommends for your plan")) +
                    ids.map { info(it, dev?.optJSONObject(it)) }.sortedByDescending { it.released }.take(8)
            }
        }
        SubKind.OPENCODE -> emptyList()
        SubKind.ANTIGRAVITY -> listOf(
            ModelInfo("", "Antigravity default", true, "", "Whatever Antigravity picks for your account"),
            ModelInfo("gemini-3.8-flash-high", "Gemini 3.8 Flash (High)", true, "", "Deep reasoning"),
            ModelInfo("gemini-3.8-flash-medium", "Gemini 3.8 Flash (Medium)", true, "", "Balanced"),
            ModelInfo("gemini-3.8-flash-low", "Gemini 3.8 Flash (Low)", true, "", "Fastest"),
            ModelInfo("claude-sonnet-4-6", "Claude Sonnet 4.6", true, "", "Anthropic model via Antigravity"),
        )
    }
}
