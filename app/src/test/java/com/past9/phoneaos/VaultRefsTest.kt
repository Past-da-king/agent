package com.past9.phoneaos

import com.past9.phoneaos.system.ReplyNotice
import com.past9.phoneaos.ui.VaultItem
import com.past9.phoneaos.ui.VaultRef
import com.past9.phoneaos.ui.VaultRef.Run.*
import org.junit.Assert.*
import org.junit.Test

class VaultRefsTest {
    @Test fun splitBareQuotedAndAdjacent() {
        assertEquals(listOf(Plain("Try "), Key(VaultRef("Alpha")), Plain(" or "), Key(VaultRef("b_2.otp")),
            Key(VaultRef("C")), Plain(".")),
            VaultRef.split("Try [VAULT:Alpha] or `{{vault:b_2.otp}}`[vault:C]."))
        assertEquals(listOf(Key(VaultRef("abc"))), VaultRef.split("```[vault:abc]```"))
    }

    @Test fun validationAndFieldsMatchDesktop() {
        for (invalid in listOf("", "_a", "a/b", "a b", "a".repeat(98))) {
            assertFalse(VaultRef.contains("[vault:$invalid]"))
        }
        assertTrue(VaultRef.contains("{{vault:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa}}"))
        assertNull(VaultRef("key.2").field)
        assertNull(VaultRef("key." + "a".repeat(33)).field)
        assertEquals("a.b", VaultRef("a.b.field").ref)
        assertEquals("field", VaultRef("a.b.field").field)
    }

    @Test fun exactLookupAndAmbiguity() {
        val a = VaultItem("1", "demo", "Demo account", "login", true)
        val items = listOf(a, a.copy(id = "2", ref = "demo-alt", name = "Other"))
        assertEquals(a, VaultRef("DEMO.password").find(items))
        assertEquals("Demo account", VaultRef("demo.password").label(a))
        assertEquals("Demo account - otp", VaultRef("demo.otp").label(a))
        assertEquals("demo - otp", VaultRef("demo.otp").label(null))
        assertNull(VaultRef("dem").find(items))
        assertEquals(a, VaultRef("account").find(items))
    }

    @Test fun notificationDoesNotExposeRefOrDiscardFencedReply() {
        for (body in listOf("```text\n[vault:demo]\n```", "Use `{{VAULT:demo}}`", "[vault:demo]")) {
            assertEquals("Vault item · Open chat to view", ReplyNotice.text(body, false, "fallback"))
        }
        assertEquals("Hello", VaultRef.notice("Hello"))
    }
}
