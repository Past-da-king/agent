package com.past9.phoneaos.vaultgate

import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * The slide-up sheet for one Vault request (never a pop-up dialog): what is asked, by whom, for which site and, for
 * a payment, merchant, amount and purpose. Yes starts BiometricPrompt (strong biometrics only) with the Keystore
 * signature as its CryptoObject; only a successful scan signs the computer's exact text. No, back, a cancelled or
 * failed scan, or the request running out: refused.
 */
class VaultGateActivity : ComponentActivity() {
    companion object { const val EXTRA_ID = "vault_gate_id" }

    private var pending: VaultGateRequests.Pending? = null
    private var code by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        pending = VaultGateRequests.waiting[intent.getIntExtra(EXTRA_ID, -1)]
        if (pending == null) { finish(); return }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val accent = prefs.getString("accent", "iris") ?: "iris"
        val mascot = prefs.getString("mascot", "scout") ?: "scout"
        setContent { AppTheme(accent = accent, mascot = mascot) { Sheet(pending!!) } }
    }

    override fun onDestroy() {
        // Leaving the sheet without a yes is a no.
        pending?.let { if (!it.answer.isCompleted && isFinishing) it.answer.complete(if (it.enrol) enrolRefused("He closed the sheet.") else VaultGateLogic.declined("He closed the sheet.")) }
        super.onDestroy()
    }

    private fun answer(text: String) {
        pending?.answer?.complete(text)
        finish()
    }

    private fun enrolRefused(reason: String) = JSONObject().put("decision", "refused").put("reason", reason).toString()

    private fun scan(p: VaultGateRequests.Pending) {
        if (Build.VERSION.SDK_INT >= 30) {
            val can = getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            if (can != BiometricManager.BIOMETRIC_SUCCESS) { error = getString(R.string.vg_no_biometric); return }
        }
        val publicKey: ByteArray? = if (p.enrol) runCatching { VaultGateKey.create() }.getOrElse { error = it.message; return } else null
        val signature = try { VaultGateKey.signer() } catch (e: KeyPermanentlyInvalidatedException) {
            VaultGateKey.delete(); answer(VaultGateLogic.refused("key-invalidated: a new fingerprint was added; set the phone up again in Settings > Vault.")); return
        } catch (e: Exception) { if (p.enrol) answer(enrolRefused(e.message ?: "No key.")) else answer(VaultGateLogic.refused(e.message ?: "No key.")); return }
        busy = true
        val prompt = BiometricPrompt.Builder(this).setTitle(getString(R.string.vg_bio_title))
            .setSubtitle(subtitle(p))
            .apply { if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG) }
            .setNegativeButton(getString(R.string.vg_bio_cancel), mainExecutor) { _, _ -> busy = false }
            .build()
        prompt.authenticate(BiometricPrompt.CryptoObject(signature), CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val s = result.cryptoObject?.signature ?: run { answer(VaultGateLogic.refused("No signature.")); return }
                val signed = runCatching { s.update(p.text.toByteArray(Charsets.UTF_8)); Base64.encodeToString(s.sign(), Base64.NO_WRAP) }.getOrElse { answer(VaultGateLogic.refused(it.message ?: "Could not sign.")); return }
                if (p.enrol) {
                    val pub = publicKey ?: VaultGateKey.publicKey() ?: ByteArray(0)
                    code = VaultGateLogic.keyCode(pub)
                    p.answer.complete(JSONObject().put("decision", "enrolled").put("publicKey", Base64.encodeToString(pub, Base64.NO_WRAP)).put("signature", signed).toString())
                    busy = false
                } else answer(VaultGateLogic.approved(p.request!!.nonce, signed))
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                busy = false
                // He cancelled or the sensor locked out: the sheet stays so he can say No or try again, until it expires.
                error = errString.toString()
            }
        })
    }

    private fun subtitle(p: VaultGateRequests.Pending): String = p.request?.let { r ->
        when {
            r.payment -> "${r.currency} ${r.amount} to ${r.merchant}"
            r.unlock -> getString(R.string.vg_title_unlock, r.itemName)
            else -> getString(R.string.vg_title_use, r.itemName)
        }
    } ?: getString(R.string.vg_title_enrol)

    @Composable
    private fun Sheet(p: VaultGateRequests.Pending) {
        val r = p.request
        var left by mutableLongStateOf(0L)
        LaunchedEffect(r) {
            while (r != null) {
                left = ((r.expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                if (left <= 0 && !p.answer.isCompleted) { answer(VaultGateLogic.expired()); break }
                delay(1_000)
            }
        }
        val shown = code
        val (icon, eyebrow, title) = when {
            shown != null -> Triple(Icons.Rounded.Fingerprint, stringResource(R.string.vg_eyebrow_enrol), stringResource(R.string.vg_code_title))
            r == null -> Triple(Icons.Rounded.Fingerprint, stringResource(R.string.vg_eyebrow_enrol), stringResource(R.string.vg_title_enrol))
            r.payment -> Triple(Icons.Rounded.Payments, stringResource(R.string.vg_eyebrow_pay), stringResource(R.string.vg_title_pay, r.currency, r.amount, r.merchant))
            r.unlock -> Triple(Icons.Rounded.LockOpen, stringResource(R.string.vg_eyebrow_unlock), stringResource(R.string.vg_title_unlock, r.itemName))
            else -> Triple(Icons.Rounded.Lock, stringResource(R.string.vg_eyebrow), stringResource(R.string.vg_title_use, r.itemName))
        }
        val primary = when {
            shown != null -> stringResource(R.string.vg_done)
            r == null -> stringResource(R.string.vg_yes_enrol)
            r.unlock -> stringResource(R.string.vg_yes_unlock)
            else -> stringResource(R.string.vg_yes)
        }
        AppSheet(
            icon = icon, eyebrow = eyebrow, title = title,
            onDismiss = { if (shown != null) finish() else answer(if (p.enrol) enrolRefused("He said no.") else VaultGateLogic.declined("He said no.")) },
            primary = primary, primaryEnabled = !busy,
            onPrimary = { if (shown != null) finish() else scan(p) },
            secondary = if (shown == null) ({
                TextButton(onClick = { answer(if (p.enrol) enrolRefused("He said no.") else VaultGateLogic.declined("He said no.")) }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(stringResource(R.string.vg_no), style = MaterialTheme.typography.titleMedium)
                }
            }) else null,
        ) {
            if (shown != null) {
                Text(stringResource(R.string.vg_code_line, shown), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(12.dp))
                Text(shown, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            } else if (r == null) {
                Text(stringResource(R.string.vg_enrol_line), style = MaterialTheme.typography.bodyLarge)
            } else {
                if (r.unlock) { Text(stringResource(R.string.vg_unlock_line), style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(12.dp)) }
                Line(stringResource(R.string.vg_item), r.itemName)
                if (!r.unlock) Line(stringResource(R.string.vg_action), r.action)
                if (r.host.isNotBlank()) Line(stringResource(R.string.vg_site), r.host)
                if (r.payment) Line(stringResource(R.string.vg_purpose), r.purpose)
                if (r.fields.isNotEmpty()) Line(stringResource(R.string.vg_fields), r.fields.joinToString(", "))
                Line(stringResource(R.string.vg_asked_by), VaultGateLogic.who(r.requester))
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.vg_expires, left.toInt()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            error?.let { Spacer(Modifier.height(8.dp)); Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
    }

    @Composable
    private fun Line(label: String, value: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
            Column { Text(value, style = MaterialTheme.typography.bodyLarge) }
        }
    }
}
