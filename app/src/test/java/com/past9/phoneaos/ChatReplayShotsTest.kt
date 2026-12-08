package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The chat on the night of 7 Dec 2026, replayed (his screenshot: "this is just horrible user experience so far").
 *
 * He asked two questions; the chat showed tool steps ("Ran wsl -d Ubuntu -- bash -lc ..."), "N background updates",
 * two bare "Stopped" labels and no answers, while the header said "Waiting for you" with the agent busy. The rows
 * below are his real ones; the assertions are what he asked for: the answers are there, the steps of a turn are one
 * quiet collapsed row whose title is never a command, and the header says what is happening.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ChatReplayShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private var id = 1L
    private val now = System.currentTimeMillis()

    private fun row(kind: String, text: String, meta: String = "{}") =
        ChatItem(id = id++, kind = kind, text = text, meta = meta, createdAt = now - (60 - id) * 1000)

    private fun background(from: String, name: String) =
        JSONObject().put("visibility", "background").put("via", JSONObject().put("from", from).put("name", name).put("chat", "pc1")).toString()

    /** His transcript, as the node held it at 19:51 SAST. */
    // The collapsed row's title is its newest step, so the shell step is last: it is the one that must never show raw.
    private val items = listOf(
        row("activity", "helper stop", """{"tool":"helper"}"""),
        row("activity", "project list", """{"tool":"project"}"""),
        row("activity", "Ran wsl -d Ubuntu -- bash -lc \"ssh -i ~/.ssh/strat-edge-01 stratedge@62.83.138.2 'cd /home/stratedge/sei-pilot && docker compose ps'\"", """{"tool":"shell"}"""),
        row("user", "have you find the newer android app repo??"),
        row("user", "how is everything... which agents are running"),
        // The answer to him. On 7 Dec it came back wrongly marked background; since 8 Dec the computer marks a reply to him
        // foreground (agent-desktop-app docs/main-chat-audience.md), and background means it answered another agent.
        row("agent", "The two LondaCorp agents are now running for real: one on web, one on Android. The web agent's deploy was blocked by stale records left from my rollback; I cleared them and it shipped 96c18a83.", """{"replyTo":"4","visibility":"foreground"}"""),
        // What the agent RECEIVES from its own machinery stays out of the main chat, with no "background updates" line.
        row("user", "[From project LondaCorp ERP, chat LONDACORP WEB, SOLE AGENT] 96c18a839 deployed; web and engine healthy.", background("project", "LondaCorp ERP")),
        // A card he never answered must not keep the header on "Waiting for you".
        row("question", "Which card should I charge for the Vercel plan?", """{"tool":"voucher_ask"}"""),
    )

    private fun shot(name: String, items: List<ChatItem> = this.items, status: AgentStatus = AgentStatus(true, "Working", 2)) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ChatScreen(items, status, "Hina", "Ayanda", false, "", {}, ChatActions())
                }
            }
        }
        rule.mainClock.advanceTimeBy(1_200)
        File("build/chat").mkdirs()
        rule.onRoot().captureRoboImage(File("build/chat/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun hisAnswersAreInTheChat() {
        shot("replay-answers")
        // The answer is on screen; the project's report to the agent is not, nor any folded line standing for it.
        rule.onNodeWithText("one on web, one on Android", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("96c18a839 deployed", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("background update", substring = true).assertCountEquals(0)
        // A command is never the title of a row.
        rule.onAllNodesWithText("Ran wsl -d Ubuntu", substring = true).assertCountEquals(0)
        rule.onNodeWithText("Ran a command", substring = true).assertIsDisplayed()
        // While a turn runs the header says what is happening, not "Waiting for you".
        rule.onNodeWithText("Working", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("Waiting for you").assertCountEquals(0)
    }

    @Test fun theStepsOfATurnAreOneQuietRow() {
        shot("replay-steps")
        // Three steps of the same turn are one collapsed line, not three rows of shell.
        rule.onAllNodesWithText("Ran a command", substring = true).assertCountEquals(1)
        rule.onNodeWithText("3 steps", substring = true).assertIsDisplayed()
    }
}
