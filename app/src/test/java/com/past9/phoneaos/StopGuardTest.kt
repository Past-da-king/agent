package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.LiveCard
import com.past9.phoneaos.remote.LiveSwipeCard
import com.past9.phoneaos.ui.HelperSheet
import com.past9.phoneaos.ui.HelperView
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Nothing stops a running helper on one tap or one swipe: the helper sheet's Stop button, a working card's swipe
 * and the chat's Stop (which ends the main turn and every helper) each open the confirmation bottom sheet first,
 * and only its destructive button stops anything. Cancel stops nothing and leaves the work running.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StopGuardTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()

    private fun helper(id: Long = 501L, working: Boolean = true): HelperView = HelperView(
        ChatItem(id = id, kind = "helper", text = "Check airline prices for Friday", meta = JSONObject()
            .put("label", "Researcher").put("state", if (working) "working" else "done").put("rid", "h-$id").put("startedAt", now - 60_000)
            .toString(), createdAt = now - 60_000), emptyList())

    private fun card(id: String, state: String) = LiveCard(
        id = id, row = id, chat = "main", label = "Researcher", state = state, queued = false, line = "Reading the file",
        done = "", depth = 0, projectChat = "", ownerKind = "main", ownerName = "", ownerGlyph = "", ownerColor = "iris",
        ownerImage = "", model = "", startedAt = now - 60_000, endedAt = if (state == "working") 0L else now - 10_000,
        brief = "", result = "", steps = emptyList(), activityAt = now - 1_000)

    private fun sheet(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
    }

    @Test fun helperSheetStopAsksFirstAndCancelKeepsItRunning() {
        var stopped = emptyList<Long>()
        var dismissed = 0
        sheet { HelperSheet(helper(), onStop = { stopped = stopped + it }, onDismiss = { dismissed++ }) }
        rule.onNodeWithText(ctx.getString(R.string.ui_stop_this_helper)).performClick()
        rule.waitForIdle()
        assertTrue("the Stop button must not stop on one tap", stopped.isEmpty())
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_helper_title)).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_keep_working)).performClick()
        rule.waitForIdle()
        assertTrue("Keep working stops nothing", stopped.isEmpty())
        assertEquals("Keep working leaves the helper sheet open", 0, dismissed)
        rule.onNodeWithText(ctx.getString(R.string.ui_stop_this_helper)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_stop_helper)).performClick()
        rule.waitForIdle()
        assertEquals(listOf(501L), stopped)
        assertEquals(1, dismissed)
    }

    @Test fun swipingAWorkingCardAsksFirst() {
        var swiped = 0
        sheet {
            Surface(Modifier.fillMaxWidth().padding(16.dp)) { LiveSwipeCard(card("h1", "working"), onSwiped = { swiped++ }, modifier = Modifier.fillMaxWidth().height(72.dp).testTag("card")) { Text("card body") } }
        }
        rule.onNodeWithTag("card").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals("a swipe over a working card must not stop it", 0, swiped)
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_card_title, "Researcher")).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_keep_working)).performClick()
        rule.waitForIdle()
        assertEquals(0, swiped)
        rule.onNodeWithTag("card").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_stop_agent)).performClick()
        rule.waitForIdle()
        assertEquals(1, swiped)
    }

    @Test fun swipingAFinishedCardStillClosesItInOneSwipe() {
        var swiped = 0
        sheet {
            Surface(Modifier.fillMaxWidth().padding(16.dp)) { LiveSwipeCard(card("h2", "done"), onSwiped = { swiped++ }, modifier = Modifier.fillMaxWidth().height(72.dp).testTag("card")) { Text("done body") } }
        }
        rule.onNodeWithTag("card").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals("a finished card is only closed, never stopped, so it needs no question", 1, swiped)
    }

    @Test fun chatStopWithHelpersRunningAsksBeforeStoppingEverything() {
        var stopped = 0
        val items = listOf(helper().item)
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ChatScreen(items, AgentStatus(working = true, label = "Working", helpers = 1), "Nova", "Sam", false, "", {},
                        ChatActions(onStop = { stopped++ }))
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.chat_stop)).performClick()
        rule.waitForIdle()
        assertEquals("Stop while a helper runs must ask first", 0, stopped)
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_all_title)).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_stop_all)).performClick()
        rule.waitForIdle()
        assertEquals(1, stopped)
    }

    @Test fun chatStopWithNoHelperRunningStopsTheMainTurnImmediately() {
        var stopped = 0
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ChatScreen(emptyList(), AgentStatus(working = true, label = "Working"), "Nova", "Sam", false, "", {},
                        ChatActions(onStop = { stopped++ }))
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.chat_stop)).performClick()
        rule.waitForIdle()
        assertEquals(1, stopped)
        rule.onNodeWithText(ctx.getString(R.string.stop_guard_all_title)).assertDoesNotExist()
    }
}
