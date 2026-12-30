@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)
package com.past9.phoneaos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What one letter in the message box redraws. The chat behind it must not be part of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class TypingRedrawTest {
    @get:Rule val rule = createComposeRule()
    @After fun off() { Composer.setTracer(object : CompositionTracer { override fun isTraceInProgress() = false; override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {}; override fun traceEventEnd() {} }) }

    private val items = (1L..40L).map { ChatItem(it, if (it % 2 == 0L) "user" else "agent", "message $it with **some** words\n\n| a | b |\n|---|---|\n| 1 | 2 |") }

    @Test fun aLetterRedrawsTheMessageBoxAndNotTheChat() {
        val draft = mutableStateOf("")
        val actions = ChatActions()
        rule.setContent { AppTheme { chatWithDraft(items, draft, actions) } }
        val box = rule.onNode(hasSetTextAction())
        box.performTextInput("h"); rule.waitForIdle()
        val seen = ArrayList<String>()
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress() = true
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { seen += info }
            override fun traceEventEnd() {}
        })
        "ello there".forEach { box.performTextInput(it.toString()); rule.waitForIdle() }
        val ours = seen.filter { "com.past9" in it }.groupingBy { it.substringBefore(" (") }.eachCount().toList().sortedByDescending { it.second }
        val said = "10 letters: ${seen.size} composables redrawn (${seen.size / 10} a letter), ours: $ours"
        File("build/typing-redraws.txt").writeText(said)
        println(said)
        assertTrue("the tracer saw nothing", seen.isNotEmpty())
        val chat = ours.filter { it.first.substringAfterLast('.') in setOf("ChatScreen", "Message", "Markdown") || "ChatScreen.<anonymous>" in it.first }
        assertTrue("a letter redraws the chat: $chat", chat.isEmpty())
    }
}
