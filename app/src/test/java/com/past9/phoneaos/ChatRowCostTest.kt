package com.past9.phoneaos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatFeed
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.management.ManagementFactory

/**
 * What one new row costs the UI thread in a long chat. His phone froze on 29 Dec 2026 with the UI thread parsing row
 * metadata while drawing and waiting for memory: the memory it asks for is what makes it wait, so that is what is
 * counted here. These run on any version of the app, so they can be held against an older one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatRowCostTest {
    @get:Rule val rule = createComposeRule()
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun row(i: Int): ChatItem {
        val filler = "\"brief\":\"" + "a line of what it was asked to do\\n".repeat(90) + "\""
        return when {
            i % 10 == 0 -> ChatItem(kind = "user", text = "question $i", meta = """{"rid":"r$i",$filler}""")
            i % 10 < 4 -> ChatItem(kind = "agent", text = "answer $i", meta = """{"rid":"r$i","visibility":"foreground","model":"m",$filler}""")
            else -> ChatItem(kind = "activity", text = "step $i", meta = """{"rid":"r$i","tool":"shell","by":"main",$filler}""")
        }
    }

    private fun cost(rows: Int): Long = runBlocking {
        val db = AppDb.inMemory(ApplicationProvider.getApplicationContext())
        repeat(rows) { db.chat().insert(row(it)) }
        var feed by mutableStateOf(ChatFeed())
        val following = CoroutineScope(Dispatchers.Default + Job())
        val latest = MutableStateFlow(ChatFeed())
        following.launch { ChatFeed.follow(db.chat(), MutableStateFlow(ChatFeed.TAIL)).collect { latest.value = it } }
        feed = latest.first { it.chat.size == rows }
        rule.runOnUiThread { shown = { ChatScreen(feed.chat, AgentStatus(), "Hina", "Sam", false, { "" }, {}, ChatActions(), offThread = feed.hidden) } }
        rule.waitForIdle()
        fun add(n: Int): ChatFeed { val r = row(n * 10 + 1); return runBlocking { val id = db.chat().insert(r); latest.first { f -> f.chat.lastOrNull()?.id == id } } }
        // The first ones also load classes.
        repeat(3) { n -> val next = add(100_000 + n); rule.runOnUiThread { feed = next }; rule.waitForIdle() }
        val next = add(200_000)
        val me = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(me)
        rule.runOnUiThread { feed = next }
        rule.waitForIdle()
        val bytes = threads.getThreadAllocatedBytes(me) - before
        rule.onNodeWithText("answer 2000001").assertExists()
        following.cancel()
        bytes
    }

    private var shown by mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})

    @Test fun aNewRowInALongChatDoesNotCostTheUiThreadTheWholeChat() {
        rule.setContent { AppTheme { shown() } }
        val short = cost(60)
        val long = cost(590)
        val said = "one new row, memory the UI thread asked for: ${short / 1024} KB in a chat of 60 rows, ${long / 1024} KB in one of 590 (3 KB of meta each)"
        File("build/chat-row-cost.txt").writeText(said)
        println(said)
        assertTrue(said, long - short < 590L * 3 * 1024 / 2)
    }
}
