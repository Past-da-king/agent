package com.past9.phoneaos.ui

import android.content.*
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.*
import android.util.Base64
import com.past9.phoneaos.vaultgate.VaultGateKey
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.coroutines.resume

internal class EnrolPhone : Exception()

internal suspend fun phoneField(call: VaultCall, item: VaultItem, field: String, action: String,
                                sign: suspend (String, String) -> String): String {
    val args = listOf(item.id, field, action)
    suspend fun request(params: List<String>) = withTimeout(12_000) {
        call.call("vault.phoneField", params) as JSONObject
    }
    val first = request(args)
    if (first.optBoolean("needsEnrolment")) throw EnrolPhone()
    if (!first.has("challenge")) return first.getString("value")
    val payload = first.getString("challenge")
    val challenge = VaultGateLogic.parse(payload, System.currentTimeMillis()).getOrThrow()
    require(challenge.kind == "use" && challenge.itemId == item.id && challenge.itemName == item.name &&
        challenge.action == action && challenge.host == "Android" && challenge.fields.size == 1 &&
        (field.isEmpty() || challenge.fields.single() == field))
    val signature = sign(payload, "${item.name} · ${challenge.fields.single()}")
    return request(args + listOf(challenge.nonce, signature)).getString("value")
}

internal suspend fun Context.signField(payload: String, label: String, action: String): String {
    if (!VaultGateKey.exists()) throw EnrolPhone()
    val signature = VaultGateKey.signer()
    val result = suspendCancellableCoroutine<String?> { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        val prompt = BiometricPrompt.Builder(this).setTitle(when {
                action == "copy" -> "Copy from Vault"
                action == "passwords-reveal" -> "Use password"
                action == "authenticator-remove" -> "Remove authenticator account"
                action == "authenticator-rename" -> "Rename authenticator account"
                action.startsWith("authenticator") -> "Unlock Authenticator"
                else -> "Show from Vault"
            })
            .setSubtitle(label)
            .apply { if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG) }
            .setNegativeButton("Cancel", mainExecutor) { _, _ -> if (cont.isActive) cont.resume(null) }.build()
        prompt.authenticate(BiometricPrompt.CryptoObject(signature), signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (!cont.isActive) return
                cont.resume(runCatching {
                    val signer = requireNotNull(result.cryptoObject?.signature)
                    signer.update(payload.toByteArray(Charsets.UTF_8))
                    Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
                }.getOrNull())
            }
            override fun onAuthenticationError(code: Int, message: CharSequence) { if (cont.isActive) cont.resume(null) }
        })
    }
    return requireNotNull(result)
}

internal fun Context.copyField(value: String) {
    val clipboard = getSystemService(ClipboardManager::class.java)
    val marker = java.util.UUID.randomUUID().toString()
    val clip = ClipData.newPlainText("Vault", value)
    clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
        putString("vault.clip", marker)
    }
    clipboard.setPrimaryClip(clip)
    Handler(Looper.getMainLooper()).postDelayed({
        runCatching {
            if (clipboard.primaryClipDescription?.extras?.getString("vault.clip") == marker) clipboard.clearPrimaryClip()
        }
    }, 30_000)
}
