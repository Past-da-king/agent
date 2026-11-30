package com.past9.phoneaos

import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.vaultgate.VaultConfirmTool
import com.past9.phoneaos.vaultgate.VaultEnrolTool
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * The Vault lock on a real Android (emulator): real Keystore key, real BiometricPrompt, real sheet. Needs a PIN and an
 * enrolled fingerprint; the host taps the sheet's buttons and presses the emulator's finger (`adb emu finger touch 1`),
 * then verifies every signature logged here (tag VAULTGATE_PROOF) with the desktop's own verifier.
 *   ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.past9.phoneaos.VaultGateDeviceTest
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class VaultGateDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val ctx = object : ToolContext {
        override val agentLabel = "linked computer"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private fun log(step: String, text: String, answer: String) =
        Log.i("VAULTGATE_PROOF", "$step|${Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP)}|$answer")

    private fun request(kind: String, item: String, extra: JSONObject.() -> Unit = {}): String {
        val now = System.currentTimeMillis()
        val o = JSONObject().put("v", 1).put("kind", kind).put("itemId", "v_test01").put("itemName", item).put("fields", JSONArray(listOf("number", "cvv")))
            .put("action", "vault_use_card").put("host", "shop.example").put("merchant", "").put("amount", "").put("currency", "").put("purpose", "")
            .put("requester", "helper:proof").put("nonce", "nonce-" + System.nanoTime() + "-proof").put("issuedAt", now).put("expiresAt", now + 120_000)
        o.extra()
        return VaultGateLogic.PREFIX + o.toString()
    }

    @Test fun a_enrol() = runBlocking {
        val challenge = VaultGateLogic.ENROL_PREFIX + JSONObject().put("v", 1).put("deviceId", "emulator-proof").put("nonce", "enrol-nonce-" + System.nanoTime()).put("issuedAt", System.currentTimeMillis()).toString()
        val answer = VaultEnrolTool(context).run(JSONObject().put("challenge", challenge), ctx)
        log("enrol", challenge, answer)
        assertEquals("enrolled", JSONObject(answer).getString("decision"))
    }

    @Test fun b_paymentApproved() = runBlocking {
        val payload = request("payment", "Test card") { put("merchant", "Example Store").put("amount", "149.00").put("currency", "ZAR").put("purpose", "Domain renewal") }
        val answer = VaultConfirmTool(context).run(JSONObject().put("payload", payload), ctx)
        log("payment", payload, answer)
        assertEquals("approved", JSONObject(answer).getString("decision"))
    }

    @Test fun c_useDeclined() = runBlocking {
        val payload = request("use", "Decline me")
        val answer = VaultConfirmTool(context).run(JSONObject().put("payload", payload), ctx)
        log("declined", payload, answer)
        assertEquals("declined", JSONObject(answer).getString("decision"))
    }

    @Test fun d_unlockApproved() = runBlocking {
        val payload = request("unlock", "Locked API key") { put("action", "remove-lock").put("fields", JSONArray()) }
        val answer = VaultConfirmTool(context).run(JSONObject().put("payload", payload), ctx)
        log("unlock", payload, answer)
        assertEquals("approved", JSONObject(answer).getString("decision"))
    }

    @Test fun e_expiredRefusedWithoutAsking() = runBlocking {
        val old = System.currentTimeMillis() - 600_000
        val payload = request("use", "Old") { put("issuedAt", old).put("expiresAt", old + 120_000) }
        val answer = VaultConfirmTool(context).run(JSONObject().put("payload", payload), ctx)
        assertEquals("refused", JSONObject(answer).getString("decision"))
    }
}
