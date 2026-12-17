package com.past9.phoneaos.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.past9.phoneaos.remote.RemoteSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * An account that lives in the computer's Vault (vault.totp.list [{paired:true}]). The phone never holds its key: it
 * shows [code], then [nextCode] once [expiresAt] (wall clock) passes, and asks again when that cycle ends.
 * [locked] rows need the signed proof (AuthenticatorClient.account) to see a code.
 */
data class VaultRow(
    val id: String, val ref: String, val name: String, val issuer: String, val account: String,
    val code: String, val nextCode: String, val period: Int, val digits: Int, val expiresAt: Long,
) {
    val locked get() = code.isEmpty() && nextCode.isEmpty()
    val title get() = name.ifBlank { issuer.ifBlank { account } }

    /** The code to show at [now], or "" once both known codes are spent. */
    fun codeAt(now: Long): String = when {
        now < expiresAt -> code
        now < expiresAt + period * 1000L -> nextCode
        else -> ""
    }
    fun expiresAt(now: Long): Long = if (now < expiresAt) expiresAt else expiresAt + period * 1000L

    fun json(): JSONObject = JSONObject().put("id", id).put("ref", ref).put("name", name).put("issuer", issuer).put("account", account)
        .put("code", code).put("next_code", nextCode).put("period", period).put("digits", digits).put("expires_at", expiresAt)

    companion object {
        fun parse(rows: JSONArray, now: Long): List<VaultRow> = (0 until rows.length()).mapNotNull { i ->
            val r = rows.optJSONObject(i) ?: return@mapNotNull null
            val period = r.optInt("period", 30).coerceAtLeast(1)
            VaultRow(r.optString("id", r.optString("ref")), r.optString("ref", r.optString("id")), r.optString("name"), r.optString("issuer"),
                r.optString("account"), r.optString("code"), r.optString("next_code"), period, r.optInt("digits", 6),
                if (r.has("expires_at")) r.getLong("expires_at") else now + r.optInt("remaining_s", period) * 1000L)
        }
    }
}

data class AuthState(
    val loaded: Boolean = false,
    val local: List<OtpAccount> = emptyList(),
    val vault: List<VaultRow> = emptyList(),
    /** The computer answered with a challenge (an older node): its accounts need the signed unlock. */
    val vaultNeedsUnlock: Boolean = false,
    val lockOn: Boolean = false,
    val demo: Boolean = false,
) {
    /** Vault rows that are not already a phone account (a phone account is sent to the Vault too). */
    val vaultOnly: List<VaultRow> get() = vault.filter { v -> local.none { it.sameAs(v.issuer, v.account) } }
    val pending get() = local.count { !it.synced }
    val count get() = local.size + vaultOnly.size
}

/**
 * The phone's Authenticator: keys encrypted at rest with an AES-GCM key that never leaves the Android Keystore
 * (authenticator.bin = 12-byte IV + ciphertext; nothing in plain text on disk), the last Vault list as a cache so the
 * screen opens at once, and a queue of accounts still to send to the computer.
 */
object AuthVault {
    private const val ALIAS = "phoneaos.authenticator.v1"
    private const val FILE = "authenticator.bin"
    private val _state = MutableStateFlow(AuthState())
    val state: StateFlow<AuthState> = _state
    private val mutex = Mutex()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("authenticator", Context.MODE_PRIVATE)

    /** Read the file once per process (a few ms); every later open is instant. */
    suspend fun warm(ctx: Context) {
        if (_state.value.loaded) return
        mutex.withLock {
            if (_state.value.loaded) return
            val app = ctx.applicationContext
            val lockOn = prefs(app).getBoolean("lock", false)
            val loaded = withContext(Dispatchers.IO) { runCatching { read(app) }.getOrNull() }
            _state.value = (loaded ?: AuthState()).copy(loaded = true, lockOn = lockOn)
        }
    }

    fun setLock(ctx: Context, on: Boolean) {
        prefs(ctx.applicationContext).edit().putBoolean("lock", on).apply()
        _state.update { it.copy(lockOn = on) }
    }

    /** Debug screenshots only: sample accounts in memory, nothing written. */
    fun demo(accounts: List<OtpAccount>, vault: List<VaultRow>) {
        _state.value = AuthState(loaded = true, local = accounts, vault = vault, demo = true)
    }

    sealed interface Added {
        data class Ok(val accounts: List<OtpAccount>) : Added
        data object Duplicate : Added
    }

    suspend fun add(ctx: Context, accounts: List<OtpAccount>): Added {
        warm(ctx)
        val fresh = mutex.withLock {
            val s = _state.value
            val fresh = accounts.filter { a -> s.local.none { it.secret.contentEquals(a.secret) || it.sameAs(a.issuer, a.account) } }
            if (fresh.isEmpty()) return Added.Duplicate
            save(ctx, s.copy(local = s.local + fresh))
            fresh
        }
        return Added.Ok(fresh)
    }

    suspend fun rename(ctx: Context, id: String, label: String) = edit(ctx) { s ->
        s.copy(local = s.local.map { if (it.id == id) it.copy(label = label.trim()) else it })
    }

    suspend fun remove(ctx: Context, id: String) = edit(ctx) { s -> s.copy(local = s.local.filterNot { it.id == id }) }

    /** Drop one Vault row from the cache (after a signed remove). */
    suspend fun forgetVault(ctx: Context, ref: String) = edit(ctx) { s -> s.copy(vault = s.vault.filterNot { it.ref == ref }) }

    private suspend fun edit(ctx: Context, change: (AuthState) -> AuthState) {
        warm(ctx)
        mutex.withLock { save(ctx, change(_state.value)) }
    }

    /**
     * Ask the computer for its list (no challenge for unlocked items) and send anything queued. Never throws: offline
     * just keeps the cache. Returns false when the computer could not be reached.
     */
    suspend fun refresh(ctx: Context, remote: RemoteSession?): Boolean {
        warm(ctx)
        if (remote == null || _state.value.demo) return false
        syncPending(ctx, remote)
        val reply = runCatching { remote.call("vault.totp.list", listOf(JSONObject().put("paired", true)), 15_000) }.getOrElse { return false }
        val now = System.currentTimeMillis()
        val rows = when (reply) {
            is JSONArray -> reply
            is JSONObject -> reply.optJSONArray("rows") ?: reply.optJSONArray("accounts")
            else -> null
        }
        if (rows == null) {
            val challenged = reply is JSONObject && (reply.has("challenge") || reply.optBoolean("needsEnrolment"))
            _state.update { it.copy(vaultNeedsUnlock = challenged) }
            return true
        }
        setVault(ctx, VaultRow.parse(rows, now), needsUnlock = false)
        return true
    }

    suspend fun setVault(ctx: Context, rows: List<VaultRow>, needsUnlock: Boolean = _state.value.vaultNeedsUnlock) =
        edit(ctx) { it.copy(vault = rows, vaultNeedsUnlock = needsUnlock) }

    /** vault.totp.add [{paired:true, uri}] for each account not yet sent; stops at the first failure (offline). */
    suspend fun syncPending(ctx: Context, remote: RemoteSession) {
        for (a in _state.value.local.filter { !it.synced }) {
            val ok = runCatching { remote.call("vault.totp.add", listOf(JSONObject().put("paired", true).put("uri", a.uri())), 20_000); true }
                .getOrElse { e -> e.message.orEmpty().let { m -> m.contains("exist", true) || m.contains("duplicate", true) } }
            if (!ok) return
            edit(ctx) { s -> s.copy(local = s.local.map { if (it.id == a.id) it.copy(synced = true) else it }) }
        }
    }

    // ---- disk ------------------------------------------------------------------------------------

    private suspend fun save(ctx: Context, s: AuthState) {
        _state.value = s
        if (s.demo) return
        withContext(Dispatchers.IO) { runCatching { write(ctx.applicationContext, s) } }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    private fun write(ctx: Context, s: AuthState) {
        val json = JSONObject().put("v", 1)
            .put("local", JSONArray(s.local.map { a ->
                JSONObject().put("id", a.id).put("issuer", a.issuer).put("account", a.account).put("secret", Base32.encode(a.secret))
                    .put("algorithm", a.algorithm.name).put("digits", a.digits).put("period", a.period).put("label", a.label)
                    .put("addedAt", a.addedAt).put("synced", a.synced)
            }))
            .put("vault", JSONArray(s.vault.map { it.json() }))
        val plain = json.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(plain)
        plain.fill(0)
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeBytes(sealed)
        if (!tmp.renameTo(File(ctx.filesDir, FILE))) { File(ctx.filesDir, FILE).delete(); tmp.renameTo(File(ctx.filesDir, FILE)) }
    }

    private fun read(ctx: Context): AuthState? {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return null
        val sealed = f.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)) }
        val json = JSONObject(String(cipher.doFinal(sealed, 12, sealed.size - 12), Charsets.UTF_8))
        val local = json.optJSONArray("local") ?: JSONArray()
        return AuthState(
            local = (0 until local.length()).mapNotNull { i ->
                val o = local.getJSONObject(i)
                OtpAccount(o.getString("id"), o.optString("issuer"), o.optString("account"), Base32.decode(o.getString("secret")) ?: return@mapNotNull null,
                    OtpAlgorithm.of(o.optString("algorithm")) ?: OtpAlgorithm.SHA1, o.optInt("digits", 6), o.optInt("period", 30),
                    o.optString("label"), o.optLong("addedAt"), o.optBoolean("synced"))
            },
            vault = VaultRow.parse(json.optJSONArray("vault") ?: JSONArray(), System.currentTimeMillis()),
        )
    }
}
