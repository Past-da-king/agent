package com.past9.phoneaos

import com.past9.phoneaos.remote.DeviceTools
import com.past9.phoneaos.vaultgate.VaultGateLogic
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The phone half of the Vault lock: what it accepts to show and sign (desktop docs/vault-card-gate.md). */
@RunWith(RobolectricTestRunner::class)
class VaultGateLogicTest {
    private val now = 1_800_000_000_000L

    private fun payload(kind: String = "use", issued: Long = now, expires: Long = now + 120_000, extra: JSONObject.() -> Unit = {}): String {
        val o = JSONObject().put("v", 1).put("kind", kind).put("itemId", "v_abc123").put("itemName", "Test card").put("fields", JSONArray(listOf("number")))
            .put("action", "vault_use_card").put("host", "shop.example").put("merchant", "").put("amount", "").put("currency", "").put("purpose", "")
            .put("requester", "helper:h1").put("nonce", "n0nce-n0nce-n0nce-22").put("issuedAt", issued).put("expiresAt", expires)
        o.extra()
        return VaultGateLogic.PREFIX + o.toString()
    }

    @Test fun acceptsALiveUseAndShowsWhatItIs() {
        val r = VaultGateLogic.parse(payload(), now).getOrThrow()
        assertEquals("Test card", r.itemName)
        assertEquals("shop.example", r.host)
        assertTrue(VaultGateLogic.who(r.requester).startsWith("A helper"))
    }

    @Test fun aPaymentMustSayMerchantAmountAndPurpose() {
        assertTrue(VaultGateLogic.parse(payload("payment"), now).isFailure)
        val ok = payload("payment") { put("merchant", "Example Store").put("amount", "149.00").put("currency", "ZAR").put("purpose", "Domain renewal") }
        val r = VaultGateLogic.parse(ok, now).getOrThrow()
        assertTrue(r.payment)
        assertEquals("149.00", r.amount)
    }

    @Test fun refusesExpiredTooLongForeignAndUnknownKinds() {
        assertTrue(VaultGateLogic.parse(payload(), now + 200_000).isFailure)
        assertTrue(VaultGateLogic.parse(payload(expires = now + 600_000), now).isFailure)
        assertTrue(VaultGateLogic.parse("hello " + payload(), now).isFailure)
        assertTrue(VaultGateLogic.parse(payload("transfer-everything"), now).isFailure)
        assertTrue(VaultGateLogic.parse(payload { put("nonce", "short") }, now).isFailure)
    }

    @Test fun anUnlockIsItsOwnKind() {
        val r = VaultGateLogic.parse(payload("unlock"), now).getOrThrow()
        assertTrue(r.unlock)
        assertTrue(!r.payment)
    }

    @Test fun theKeyCodeMatchesTheComputers() {
        // Same bytes through the desktop's keyCode() gives "018 321".
        assertEquals("018 321", VaultGateLogic.keyCode("0123456789abcdef".toByteArray()))
    }

    @Test fun answersAreTheShapeTheComputerReads() {
        val a = JSONObject(VaultGateLogic.approved("n1", "c2ln"))
        assertEquals("approved", a.getString("decision")); assertEquals("n1", a.getString("nonce")); assertEquals("c2ln", a.getString("signature"))
        assertEquals("declined", JSONObject(VaultGateLogic.declined("no")).getString("decision"))
        assertEquals("expired", JSONObject(VaultGateLogic.expired()).getString("decision"))
    }

    @Test fun bothToolsAreLentInTheApprovalGroup() {
        assertTrue(DeviceTools.LENT.contains("vault_confirm") && DeviceTools.LENT.contains("vault_enrol"))
        assertEquals("approval", DeviceTools.groupOf("vault_confirm"))
        assertEquals("approval", DeviceTools.groupOf("vault_enrol"))
    }
}
