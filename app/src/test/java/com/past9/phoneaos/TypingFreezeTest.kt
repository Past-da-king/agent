package com.past9.phoneaos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.past9.phoneaos.ui.ComposerBox
import com.past9.phoneaos.ui.composerActionsFor
import com.past9.phoneaos.ui.screens.MessageComposer
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * "The agent app keeps crashing when I'm typing" (30 Dec 2026): the app froze because every row that arrived read the
 * whole stored chat again. These hold on any version of the app, so they can be run against the one that froze.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class TypingFreezeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun nothingInTheAppReadsTheWholeChat() {
        val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val whole = main.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if (Regex("""chat\(\)\s*\.all\(\)""").containsMatchIn(l)) "${f.name}:${i + 1}" else null }
        }.toList()
        assertEquals("these follow or read every row of the chat; use tail, latest or a query of their own", emptyList<String>(), whole)
    }

    @Test fun aTapOnAnyLineOfTheHintOpensTheBox() {
        val acts = composerActionsFor(ComposerBox(mutableStateOf("")), null, false, CoroutineScope(Dispatchers.Unconfined), send = { _, _, _ -> })
        rule.setContent { AppTheme { MessageComposer("", {}, false, acts, emptyList(), emptyList(), placeholder = "a hint that takes more than one line of the box when the text is large, as he has it") } }
        val hint = rule.onNodeWithText("a hint that takes", substring = true, useUnmergedTree = true)
        hint.performTouchInput { click(androidx.compose.ui.geometry.Offset(centerX, bottom - 4f)) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test fun aLateEchoOfHisOwnWordsNeverSwallowsALetter() {
        var draft by mutableStateOf("")
        val sent = ArrayDeque<String>()
        val acts = composerActionsFor(ComposerBox(mutableStateOf("")), null, false, CoroutineScope(Dispatchers.Unconfined), send = { _, _, _ -> })
        rule.setContent { AppTheme { MessageComposer(draft, { sent.addLast(it) }, false, acts, emptyList(), emptyList()) } }
        val box = rule.onNode(hasSetTextAction())
        box.performTextInput("a"); rule.waitForIdle()
        box.performTextInput("b"); rule.waitForIdle()
        assertEquals(listOf("a", "ab"), sent.toList())
        // The screen was busy: only now does the first letter come back round.
        draft = sent.removeFirst(); rule.waitForIdle()
        box.assertTextEquals("ab", includeEditableText = true)
        draft = sent.removeFirst(); rule.waitForIdle()
        box.assertTextEquals("ab", includeEditableText = true)
        // A change from outside (a dictation, a send) still lands, at once.
        draft = "said out loud"; rule.waitForIdle()
        box.assertTextEquals("said out loud", includeEditableText = true)
        draft = ""; rule.waitForIdle()
        box.performTextReplacement("next"); rule.waitForIdle()
        assertEquals("next", sent.last())
    }
}
