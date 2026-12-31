package com.past9.phoneaos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.*
import com.past9.phoneaos.ui.*
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.screens.GiveRows
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** "Give to a helper" as he sees it, 390 wide, light, dark and at the largest text. PNGs land in app/build/design/give-*.png. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class GiveShotsTest(private val dark: Boolean, private val scale: Float) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0} text={1}")
        fun params() = listOf(arrayOf<Any>(false, 1f), arrayOf<Any>(true, 1f), arrayOf<Any>(false, 2f))
    }
    @get:Rule val rule = createComposeRule()

    private val a = GiveModel("a1", "Alpha 2", "Work account · Alpha 2"); private val b = GiveModel("b2", "Beta mini", "Home account · Beta mini")
    private val off = GiveModel("c3", "Gamma", "Old account · Gamma", ready = false, why = "Signed out on your computer")
    private val none = GiveChoices(listOf(b, a, off)); private val set = none.copy(default = a)
    private fun his(id: Long, text: String) = ChatItem(id, "user", text, RemoteRows.withRid("{}", "send-m$id"), 1_700_000_000_000L + id)
    private fun row(id: Long, kind: String, text: String, meta: String = "{}", rid: String = "r$id") = ChatItem(id, kind, text, RemoteRows.withRid(meta, rid), 1_700_000_000_000L + id)
    private val chat = listOf(his(1, "Check the totals in this quote."), row(2, "agent", "The totals add up."), his(3, "Add up the February invoices and tell me what is still owed."), row(4, "agent", "On it."))
    private val answered = chat + row(5, "helper", "Add up", """{"given":"send-m3","label":"Add up the February invoices","modelName":"Work account · Alpha 2","state":"done"}""", "give-1") +
        row(6, "notice", "Four invoices, **R 18,400** in total. Two are still owed: R 6,150.", """{"visibility":"foreground","helperAnswer":{"id":"give-1","name":"Add up the February invoices","model":"Work account · Alpha 2","state":"done"}}""") +
        row(7, "notice", "Now do the same for March", """{"visibility":"foreground","toHelper":{"id":"give-1","name":"Add up the February invoices"}}""")
    private val gave = ArrayList<Pair<String, String>>(); private val chose = ArrayList<String>(); private val retried = ArrayList<String>()

    private fun ui(choices: GiveChoices = none, all: List<Giving> = emptyList(), offline: Boolean = false, chip: Boolean = true) =
        SendToUi("main", "Nova", SendToState(chip = chip), offline, { _, _ -> }, {}, { _, _ -> }, {},
            GiveUi(choices, GiveState(choices, all), offline, { i, m -> gave += i.text to m.model }, { retried += it }, { chose += it.text }))
    private fun show(content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { CompositionLocalProvider(LocalSheetPreview provides true, LocalDensity provides Density(LocalDensity.current.density, scale)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } } }
        rule.mainClock.advanceTimeBy(1500)
    }
    private fun cap(name: String) = rule.onRoot().captureRoboImage(File("build/design/give-$name-${if (dark) "dark" else "light"}${if (scale > 1f) "-large" else ""}.png").path)
    private fun screen(ui: SendToUi, rows: List<ChatItem> = chat) = show { ChatScreen(rows, AgentStatus(false, "", 0), "Nova", "Sam", false, { "" }, {}, actions = ChatActions(), sendToPreview = ui) }
    private fun down() {
        if (scale == 1f) return
        repeat(8) { rule.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp(startY = bottom * 0.7f, endY = top + 40f, durationMillis = 300) }; rule.mainClock.advanceTimeBy(700) }
    }

    @Test fun withNoDefaultTheChipOpensTheList() {
        screen(ui()); down(); cap("chip")
        rule.onAllNodesWithTag("give-chip").assertCountEquals(1); rule.onNodeWithTag("give-change").assertDoesNotExist()
        rule.onNodeWithTag("give-chip").performClick()
        assertEquals(1, chose.size); assertTrue(gave.isEmpty())
    }
    @Test fun withADefaultTheChipSendsAndTheListIsOneStepAway() {
        screen(ui(set)); down(); cap("chip-default")
        rule.onNodeWithTag("give-chip").performClick()
        assertEquals(listOf(chat[2].text to "Alpha 2"), gave)
        rule.onNodeWithTag("give-change").performClick(); assertEquals(1, chose.size)
    }
    @Test fun noChipWhenHeTurnedItOffOrHisComputerCannot() {
        screen(ui(chip = false)); rule.onAllNodesWithTag("give-chip").assertCountEquals(0)
    }
    @Test fun anOlderComputerHidesTheItem() {
        show { MessageActionSheet(chat[2], canSelect = false, onAction = {}, onDismiss = {}, sendTo = SendToUi("main", "Nova", SendToState(), false, { _, _ -> }, {}, { _, _ -> }, {})) }
        rule.onNodeWithTag("action-give").assertDoesNotExist(); rule.onNodeWithTag("action-send-to").assertExists()
    }
    @Test fun theLongPressSheetHasItAboveSendToAnotherChat() {
        show { MessageActionSheet(chat[2], canSelect = false, onAction = {}, onDismiss = {}, sendTo = ui(set)) }
        cap("menu")
        assertTrue(rule.onNodeWithTag("action-give").getBoundsInRoot().top < rule.onNodeWithTag("action-send-to").getBoundsInRoot().top)
        rule.onNodeWithTag("action-give-more").performClick(); assertEquals(1, chose.size); assertTrue(gave.isEmpty())
        rule.onNodeWithTag("action-give").performClick(); assertEquals("Alpha 2", gave.single().second)
    }
    @Test fun theListHasEveryModelAndKeepsADefault() {
        val picked = ArrayList<String>(); val kept = ArrayList<String?>()
        show { GiveSheet(chat[2], set, false, false, { picked += it.model }, { kept += it?.model }, {}) }
        cap("list")
        rule.onNodeWithTag("give-Beta mini").performClick(); assertEquals(listOf("Beta mini"), picked)
        rule.onNodeWithTag("default-Beta mini", useUnmergedTree = true).performClick(); rule.onNodeWithTag("default-Alpha 2", useUnmergedTree = true).performClick()
        assertEquals(listOf("Beta mini", null), kept)
        rule.onNodeWithTag("give-Gamma").assertIsNotEnabled()
    }
    @Test fun aProjectsOwnModelGivesButHasNoDefaultButtonAndARefusalIsSaid() {
        val picked = ArrayList<String>(); val own = GiveModel("p9", "Omega", "Project account · Omega", general = false)
        show { GiveSheet(chat[2], GiveChoices(listOf(own, a)), false, true, { picked += it.model }, {}, {}, refused = "That is not one of your helper models.") }
        cap("list-project")
        rule.onNodeWithTag("default-Omega", useUnmergedTree = true).assertDoesNotExist(); rule.onNodeWithTag("default-Alpha 2", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("That is not one of your helper models.").assertExists()
        rule.onNodeWithTag("give-Omega").performClick(); assertEquals(listOf("Omega"), picked)
    }
    @Test fun aLostDefaultIsSaidInTheList() {
        show { GiveSheet(chat[2], none.copy(lost = "Work account · Alpha 2"), false, false, {}, {}, {}) }
        cap("list-lost"); rule.onNodeWithText("Your default, Work account · Alpha 2, cannot run now. Pick another.").assertExists()
    }
    @Test fun theAnswerIsAMessageFromTheHelper() {
        screen(ui(set), answered); down(); cap("answer")
        rule.onNodeWithTag("helper-answer").assertExists(); rule.onNodeWithText("To Add up the February invoices").assertExists()
        rule.onAllNodesWithTag("give-chip").assertCountEquals(0)
    }
    @Test fun aHelperHeStartedShowsHisWordsAsHis() {
        show { HelperSheet(HelperView(answered[4], emptyList()), onStop = {}, onDismiss = {}) }
        cap("work"); rule.onNodeWithText("Your message").assertExists(); rule.onNodeWithText("What your agent asked it to do").assertDoesNotExist()
    }
    @Test fun oneItsAgentStartedStillSaysSo() {
        show { HelperSheet(HelperView(answered[4].copy(meta = """{"label":"Add up","state":"done"}"""), emptyList()), onStop = {}, onDismiss = {}) }
        rule.onNodeWithText("What your agent asked it to do").assertExists(); rule.onNodeWithText("Your message").assertDoesNotExist()
    }
    @Test fun whatDidNotGoIsSaid() {
        screen(ui(all = listOf(Giving("give-1", "send-m1", "Alpha 2", 1, state = Giving.State.CHOOSE), Giving("give-3", "send-m3", "Beta mini", 1))
            , offline = true)); cap("offline")
        rule.onNodeWithText("Alpha 2 cannot run now. Tap to pick another.").performClick(); assertEquals(1, chose.size)
        down(); rule.onNodeWithText("Waiting to give it to Beta mini").assertExists()
    }
    @Test fun settings() {
        var chip = true; val kept = ArrayList<String?>()
        show { Column { GiveRows(chip, set, false, { chip = it }) { kept += it?.model } } }
        cap("settings"); rule.onNodeWithTag("give-chip-switch").performClick(); assertFalse(chip)
        rule.onNodeWithTag("give-default-row").performClick(); rule.waitForIdle(); repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() }; cap("settings-pick")
        rule.onNodeWithText("Ask each time").performClick(); assertEquals(listOf<String?>(null), kept)
    }
}
