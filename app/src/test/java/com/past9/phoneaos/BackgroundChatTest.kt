package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * What his chat draws when the agent's own machinery has been talking to it (Ayanda, 5 Dec 2026): the folded line, the tap
 * that opens it, and the Settings switch that keeps them inline. 390dp wide, light and dark.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackgroundChatTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))

        // The exact words the chat must not draw until he opens them.
        const val PROJECT = "The LondaCorp demo build is green and the two blocker views are pushed"
        const val HELPER = "Re-render the Mnambithi quote with the new stamp"
        const val ROUTINE = "Morning brief ran and nothing needed you"
    }

    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()
    private var nextId = 1L
    private fun item(kind: String, text: String, meta: JSONObject = JSONObject()) =
        ChatItem(id = nextId++, kind = kind, text = text, meta = meta.toString(), createdAt = now + nextId)

    private fun via(from: String, name: String, chat: String = "main") =
        JSONObject().put("via", JSONObject().put("from", from).put("name", name).put("chat", chat))

    /** The thread as it really arrives: his words, then the agent's own traffic, then the agent's answer to him. */
    private val thread get() = listOf(
        item("user", "How is the demo looking?", JSONObject().put("own", true)),
        item("user", PROJECT, via("project", "LondaCorp")),
        item("user", HELPER, via("helper", "Quote re-render")),
        item("user", "[Helpers finished: all 3 ended] one packed answer", JSONObject()),
        item("user", ROUTINE, via("routine", "Morning brief")),
        item("agent", "Two blocker views are pushed and the quote has the new stamp. Nothing needs you today."),
    )

    private fun start(showBackground: Boolean) {
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                    ChatScreen(thread, AgentStatus(), "Hina", "Ayanda", false, "", {}, ChatActions(), showBackground = showBackground)
                }
            }
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        val out = File("/tmp/background-flag-shots/${if (dark) "dark" else "light"}-$name.png").also { it.parentFile?.mkdirs() }
        rule.onRoot().captureRoboImage(out.path)
    }

    @Test
    fun backgroundRowsAreFoldedIntoOneQuietLineAndOpenOnTap() {
        start(showBackground = false)
        // Not drawn: three background rows and the helper envelope.
        rule.onNodeWithText(PROJECT, substring = true).assertDoesNotExist()
        rule.onNodeWithText(HELPER, substring = true).assertDoesNotExist()
        rule.onNodeWithText(ROUTINE, substring = true).assertDoesNotExist()
        rule.onNodeWithText("[Helpers finished", substring = true).assertDoesNotExist()
        // One quiet line in their place (one run, because they arrive together), and the conversation around it untouched.
        rule.onAllNodesWithTag("background-line").assertCountEquals(1)
        rule.onNodeWithText("4 background updates").assertIsDisplayed()
        rule.onNodeWithText("How is the demo looking?").assertIsDisplayed()
        rule.onNodeWithText("Two blocker views are pushed", substring = true).assertIsDisplayed()
        shot("folded")

        // A tap opens that run in place.
        rule.onNodeWithText("4 background updates").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(PROJECT, substring = true).assertIsDisplayed()
        rule.onNodeWithText(HELPER, substring = true).assertIsDisplayed()
        rule.onNodeWithText(ROUTINE, substring = true).assertIsDisplayed()
        rule.onNodeWithText("Hide background updates").assertIsDisplayed()
        shot("opened")

        // And the line folds them away again.
        rule.onNodeWithText("Hide background updates").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(PROJECT, substring = true).assertDoesNotExist()
    }

    @Test
    fun theSettingsSwitchKeepsThemInlineMuted() {
        start(showBackground = true)
        rule.onAllNodesWithTag("background-line").assertCountEquals(0)
        rule.onNodeWithText(PROJECT, substring = true).assertIsDisplayed()
        rule.onNodeWithText(HELPER, substring = true).assertIsDisplayed()
        rule.onNodeWithText(ROUTINE, substring = true).assertIsDisplayed()
        shot("switch-on")
    }
}
