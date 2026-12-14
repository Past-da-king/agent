package com.past9.phoneaos

import com.past9.phoneaos.ui.*
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneFieldTest {
    private val item = VaultItem("v_abcd", "demo", "Demo", "api_key", true)
    private val now = System.currentTimeMillis()
    private val payload = VaultGateLogic.PREFIX + """{"v":1,"kind":"use","fields":["key"],"itemName":"Demo","itemId":"v_abcd","action":"copy","host":"Android","nonce":"0123456789abcdef","issuedAt":$now,"expiresAt":${now+120000}}"""

    @Test fun copySignsExactChallengeAndOnlySendsProof() = runBlocking {
        var requests = 0
        val call = VaultCall { method, args ->
            assertEquals("vault.phoneField", method)
            val expected = listOf("v_abcd","key","copy")
            if (++requests == 1) {
                assertEquals(expected, args)
                JSONObject().put("challenge",payload)
            } else {
                assertEquals(expected + listOf("0123456789abcdef","signed"), args)
                JSONObject().put("value","fixture")
            }
        }
        assertEquals("fixture",phoneField(call,item,"key","copy") { text, _ -> assertEquals(payload,text); "signed" })
        assertEquals(2,requests)
    }

    @Test fun neverSignsDifferentOperationOrMissingEnrolment() = runBlocking {
        for (response in listOf(JSONObject().put("challenge", payload), JSONObject().put("needsEnrolment",true))) {
            var signed = false
            val result = runCatching { phoneField(VaultCall { _, _ -> response },item,"key","reveal") { _, _ -> signed = true; "" } }
            assertTrue(result.isFailure)
            assertFalse(signed)
        }
    }
}
