package com.past9.phoneaos

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.*
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class VaultChipTest(private val dark: Boolean, private val width: Int) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0} width={1}")
        fun params() = listOf(390, 1440).flatMap { listOf(arrayOf<Any>(false, it), arrayOf<Any>(true, it)) }
    }

    @org.junit.Before fun size() { org.robolectric.RuntimeEnvironment.setQualifiers("+w${width}dp-h844dp-mdpi") }

    @get:Rule val rule = createComposeRule()

    @Test fun revealOnceAndCopyOnlyFromVault() {
        val operations = mutableListOf<String>()
        val fake = VaultCall { method, args ->
            if (method == "vault.list") JSONArray("""[{"id":"id1","ref":"sample","name":"Demo account","kind":"login","fields":["password","otp"]}]""")
            else {
                assertEquals(listOf("id1", "otp"), args.take(2))
                assertEquals("vault.phoneField", method)
                operations.add(args.last())
                org.json.JSONObject().put("value", "fixture")
            }
        }
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalVaultCall provides fake) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Markdown("Use [vault:sample.password] to sign in.")
                            Markdown("Your code is `{{vault:sample.otp}}`")
                            Markdown("```text\n[vault:sample]\n```")
                            AgentText("```[vault:sample]```")
                            Markdown("- [vault:sample]\n> [vault:sample]")
                            Markdown("~~~\n[vault:sample]\n~~~")
                            Markdown("[vault:demo-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx]")
                        }
                    }
                }
            }
        }
        rule.onAllNodesWithText("Demo account").assertCountEquals(6)
        rule.onNodeWithTag("code-block").assertDoesNotExist()
        rule.onRoot().captureRoboImage("build/design/vault-$width-$dark.png")
        assertEquals(emptyList<String>(), operations)
        rule.onNodeWithText("Demo account - otp").performClick()
        repeat(2) { rule.onNodeWithText("Copy").performClick() }
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithText("Copy").assertDoesNotExist()
        assertEquals(listOf("reveal", "copy", "copy"), operations)
    }

    @Test fun tapResolvesLoginThatSyncedAfterTheMessageRendered() {
        var listCalls = 0
        val fake = VaultCall { method, args ->
            when (method) {
                "vault.list" -> if (++listCalls == 1) JSONArray() else
                    JSONArray("""[{"id":"id1","ref":"sample","name":"Demo account","kind":"login","fields":["password"]}]""")
                "vault.phoneField" -> {
                    assertEquals(listOf("id1", "password", "reveal"), args)
                    org.json.JSONObject().put("value", "fixture")
                }
                else -> error("Unexpected call")
            }
        }
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalVaultCall provides fake) {
                    Markdown("- **Password:** {{vault:sample.password}}")
                }
            }
        }
        rule.onNodeWithText("sample - password").performClick()
        rule.onNodeWithContentDescription("Vault value").assertExists()
        assertEquals(2, listCalls)
    }

    @Test fun rejectedRevealDoesNotDisplayRemoteErrorOrAllowCopy() {
        val calls = mutableListOf<String>()
        val fake = VaultCall { method, _ ->
            calls.add(method)
            if (method == "vault.list") JSONArray("""[{"id":"id1","ref":"sample","name":"Demo account","kind":"login","fields":["password"]}]""")
            else error("untrusted response")
        }
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalVaultCall provides fake) {
                    Markdown("Password: [vault:sample]")
                }
            }
        }
        rule.onNodeWithText("Demo account").performClick()
        rule.onNodeWithText("Open the Vault on your computer", substring = true).assertExists()
        rule.onNodeWithText("untrusted response", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Copy").assertDoesNotExist()
        assertEquals(listOf("vault.list", "vault.list", "vault.phoneField"), calls)
    }
}
