package com.past9.phoneaos.vaultgate

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * What is waiting for his fingerprint: one entry per request from the computer. The sheet (VaultGateActivity) reads
 * it and completes it; the tool waits on it until the request's own expiry.
 */
object VaultGateRequests {
    class Pending(val id: Int, val enrol: Boolean, val text: String, val request: VaultGateLogic.Request?, val answer: CompletableDeferred<String> = CompletableDeferred())

    val waiting = ConcurrentHashMap<Int, Pending>()
    private val next = AtomicInteger(9_600)

    fun open(enrol: Boolean, text: String, request: VaultGateLogic.Request?): Pending = Pending(next.incrementAndGet(), enrol, text, request).also { waiting[it.id] = it }

    /** The sheet for this request, over whatever is on screen (a full-screen notification when the phone is locked or the app is in the background). */
    fun show(context: Context, p: Pending) {
        val intent = Intent(context, VaultGateActivity::class.java).putExtra(VaultGateActivity.EXTRA_ID, p.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val pi = PendingIntent.getActivity(context, p.id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = context.getString(com.past9.phoneaos.R.string.vg_note_title)
        val body = p.request?.let { r -> if (r.payment) "${r.currency} ${r.amount} to ${r.merchant}" else r.itemName } ?: context.getString(com.past9.phoneaos.R.string.vg_title_enrol)
        val b = NotificationCompat.Builder(context, com.past9.phoneaos.system.AndroidPhone.CH_MESSAGES)
            .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle(title).setContentText(body)
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setFullScreenIntent(pi, true).setContentIntent(pi)
        runCatching { NotificationManagerCompat.from(context).notify(p.id, b.build()) }
        runCatching { context.startActivity(intent) }
    }

    fun close(context: Context, p: Pending) {
        waiting.remove(p.id)
        runCatching { NotificationManagerCompat.from(context).cancel(p.id) }
    }
}

/** vault_confirm: the computer asks him to confirm one Vault use (or a lock removal) with his fingerprint. */
class VaultConfirmTool(private val context: Context, private val now: () -> Long = System::currentTimeMillis) : Tool {
    override val spec = ToolSpec("vault_confirm",
        "The computer's Vault asks Ayanda to confirm one use of a locked item (or a payment, or removing a lock) with his fingerprint. Shows a slide-up sheet with exactly what is asked; only his strong biometric signs it. Agents never call this themselves.",
        schema(listOf("payload"), "payload" to str("The exact request text from the computer's Vault")),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val payload = input.optString("payload")
        val request = VaultGateLogic.parse(payload, now()).getOrElse { return VaultGateLogic.refused(it.message ?: "Bad request.") }
        if (!VaultGateKey.exists()) return VaultGateLogic.refused("This phone is not set up to confirm. Set it up in Settings > Vault on the computer.")
        val p = VaultGateRequests.open(false, payload, request)
        VaultGateRequests.show(context, p)
        val wait = (request.expiresAt + VaultGateLogic.SKEW_MS - now()).coerceIn(1_000, VaultGateLogic.MAX_TTL_MS + VaultGateLogic.SKEW_MS)
        return try { withTimeoutOrNull(wait) { p.answer.await() } ?: VaultGateLogic.expired() } finally { VaultGateRequests.close(context, p) }
    }
}

/** vault_enrol: the computer's Settings > Vault sets this phone up; a new key, made and proven with his fingerprint. */
class VaultEnrolTool(private val context: Context) : Tool {
    override val spec = ToolSpec("vault_enrol",
        "Set this phone up to confirm locked Vault uses: makes a new Keystore key and signs the computer's challenge after his fingerprint. Started only from the computer's Settings > Vault.",
        schema(listOf("challenge"), "challenge" to str("The set-up challenge text from the computer")),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val challenge = input.optString("challenge")
        VaultGateLogic.parseEnrol(challenge).getOrElse { return JSONObject().put("decision", "refused").put("reason", it.message).toString() }
        val p = VaultGateRequests.open(true, challenge, null)
        VaultGateRequests.show(context, p)
        return try { withTimeoutOrNull(300_000) { p.answer.await() } ?: JSONObject().put("decision", "refused").put("reason", "He did not set it up in time.").toString() } finally { VaultGateRequests.close(context, p) }
    }
}
