package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.*
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.MessageActionSheet
import com.past9.phoneaos.ui.SendToSheet
import com.past9.phoneaos.ui.SendToUi
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.screens.SendChipRows
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** "Send to another chat" as he sees it, 390 wide, light, dark and at the largest text. PNGs land in app/build/design/send-*.png. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SendToShotsTest(private val dark: Boolean, private val scale: Float) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0} text={1}")
        fun params() = listOf(arrayOf<Any>(false, 1f), arrayOf<Any>(true, 1f), arrayOf<Any>(false, 2f))
    }
    @get:Rule val rule = createComposeRule()

    private val projects = listOf(
        ProjectInfo("p", "Studio launch", "palette", "violet", chats = listOf("pc123", "pc124")),
        ProjectInfo("s", "Summer trip", "globe", "ocean", chats = listOf("pc456")),
        ProjectInfo("r", "RANDOM", "bolt", "ember", chats = listOf("pcr")), ProjectInfo("n", "Tax return", "doc", "teal"))
    private val models = mapOf("pc124" to "gpt-6.1-terra", "pc456" to "gemini-3-neon", "pcr" to "deepseek-v4.1-flash")
    private val base = SendToState(recent = listOf("r:pcr"), models = models, projects = projects)
    private fun copy(source: String, state: SentCopy.State, why: String = "", name: String = "RANDOM") = SentCopy("c-$source-$name", source, "pc-$name", "r", name, 1, state, why, ready = true)
    private fun his(id: Long, text: String, meta: String = "{}") = ChatItem(id, "user", text, RemoteRows.withRid(meta, "send-m$id"), 1_700_000_000_000L + id)
    private fun reply(id: Long, text: String) = ChatItem(id, "agent", text, "{}", 1_700_000_000_000L + id)
    private val chat = listOf(
        his(1, "Book the hall for the fourteenth.", """{"voice":{"file":"take-1.wav"},"dictation":{"id":"1","pending":false}}"""), reply(2, "The hall is free on the 14th."),
        his(3, "Check the totals in this quote.", """{"files":["Venue quote.pdf"]}"""), reply(4, "The totals add up."),
        his(5, "Compare three phone plans under R400 and put them in a table."), reply(6, "Here are three plans that fit."))
    private val sent = ArrayList<Pair<String, String>>(); private val opened = ArrayList<String>(); private val chose = ArrayList<String>(); private val retried = ArrayList<String>()

    private fun ui(state: SendToState, offline: Boolean = false) = SendToUi("main", "Nova", state, offline, { i, t -> sent += i.text to t.name }, { retried += it }, { _, n -> opened += n }, { chose += it.text })
    private fun show(content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { CompositionLocalProvider(LocalSheetPreview provides true, LocalDensity provides Density(LocalDensity.current.density, scale)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } } }
        rule.mainClock.advanceTimeBy(1500)
    }
    private fun cap(name: String) = rule.onRoot().captureRoboImage(File("build/design/send-$name-${if (dark) "dark" else "light"}${if (scale > 1f) "-large" else ""}.png").path)
    private fun screen(state: SendToState, offline: Boolean = false, working: Boolean = false) = show {
        ChatScreen(chat, AgentStatus(working, "", 0), "Nova", "Sam", false, { "" }, {}, actions = ChatActions(), sendToPreview = ui(state, offline))
    }
    /** At the largest text the thread is longer than the screen: his newest message is brought into view. */
    private fun down() {
        if (scale == 1f) return
        repeat(8) {
            rule.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp(startY = bottom * 0.7f, endY = top + 40f, durationMillis = 300) }
            rule.mainClock.advanceTimeBy(700)
        }
    }

    @Test fun theChipUnderHisNewestMessageIsOneTap() {
        screen(base); down()
        cap("chip")
        rule.onAllNodesWithTag("send-to-chip").assertCountEquals(1)
        rule.onNodeWithTag("send-to-chip").performClick()
        assertEquals(listOf("Compare three phone plans under R400 and put them in a table." to "RANDOM"), sent)
    }
    @Test fun noChipWhileTheTurnRunsOrWhenHeTurnedItOff() {
        screen(base.copy(chip = false))
        rule.onAllNodesWithTag("send-to-chip").assertCountEquals(0)
    }
    @Test fun withNoChatUsedYetTheChipOpensTheList() {
        screen(base.copy(recent = emptyList())); down()
        rule.onNodeWithText("Send to another chat").performClick()
        assertEquals(1, chose.size); assertTrue(sent.isEmpty())
    }
    @Test fun theLineUnderASentMessageOpensThatChat() {
        screen(base.copy(copies = listOf(copy("m1", SentCopy.State.SENT, name = "Studio launch"), copy("m3", SentCopy.State.FAILED, "That chat was deleted."), copy("m5", SentCopy.State.SENT).copy(chat = "pcr"))))
        cap("result")
        rule.onNodeWithText("Not sent to RANDOM. That chat was deleted. Tap to choose a chat.").performClick()
        assertEquals(1, chose.size)
        down()
        rule.onAllNodesWithTag("send-to-chip").assertCountEquals(0)
        rule.onNodeWithText("Sent to RANDOM").performClick()
        assertEquals(listOf("RANDOM"), opened)
    }
    @Test fun offlineItSaysItIsWaiting() {
        screen(base.copy(copies = listOf(copy("m5", SentCopy.State.WAITING).copy(chat = "pcr"))), offline = true); down()
        cap("offline")
        rule.onNodeWithText("Waiting to send to RANDOM").assertExists()
    }
    @Test fun theLongPressSheetHasBoth() {
        show { MessageActionSheet(chat[4], canSelect = false, onAction = {}, onDismiss = {}, sendTo = ui(base)) }
        cap("menu")
        rule.onNodeWithTag("action-send-direct").performClick()
        assertEquals("RANDOM", sent.single().second)
    }
    @Test fun whileItIsBeingWrittenDownItCannotGo() {
        show { MessageActionSheet(his(9, "live words", """{"voice":{"file":"take-9.wav"},"dictation":{"id":"9","pending":true}}"""), canSelect = false, onAction = {}, onDismiss = {}, sendTo = ui(base)) }
        rule.onNodeWithTag("action-send-to").assertIsNotEnabled()
        rule.onNodeWithTag("action-send-direct").assertDoesNotExist()
    }
    @Test fun thePickerListsTheLastOneFirstWithItsModel() {
        val picked = ArrayList<String>()
        show { SendToSheet(chat[4], base.targets("Nova", "main"), models, false, emptyMap(), {}, { picked += it.chat }, {}) }
        cap("sheet")
        rule.onNodeWithText("DeepSeek V4.1 Flash", useUnmergedTree = true).assertExists()
        assertTrue(rule.onNodeWithTag("send-to-RANDOM").getBoundsInRoot().top < rule.onNodeWithTag("send-to-Studio launch").getBoundsInRoot().top)
        rule.onNodeWithTag("send-to-RANDOM").performClick()
        assertEquals(listOf("pcr"), picked)
    }
    @Test fun settingsTurnTheChipOffOrPickTheChat() {
        var state = base
        show { Column { SendChipRows(state, "Nova", { state = state.copy(chip = it) }, { state = state.copy(pick = it) }) } }
        cap("settings")
        rule.onNodeWithTag("send-chip-switch").performClick()
        assertFalse(state.chip)
    }
}
