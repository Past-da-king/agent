package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.MessageActionSheet
import com.past9.phoneaos.ui.ReplyTarget
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The message actions, at 390 wide, light and dark: the slide-up menu a long press opens (Copy text, Reply, Select
 * text), and a reply quoting what it answers. PNGs land in app/build/design/actions-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MessageActionsShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private val message = ChatItem(id = 7, kind = "agent",
        text = "The release is ready. Install Agent-0.15.116.apk and tell me what the chat looks like.",
        meta = JSONObject().put("visibility", "foreground").toString(), createdAt = 1_700_000_000_000L)

    @Test fun theActionSheet() {
        var picked = ""
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        MessageActionSheet(message, canSelect = true, onAction = { picked = it }, onDismiss = {})
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
        rule.onRoot().captureRoboImage(File("build/design/actions-${if (dark) "dark" else "light"}.png").path)
        rule.onNodeWithTag("action-reply").performClick()
        rule.mainClock.advanceTimeBy(200)
        assertEquals("reply", picked)
    }

    @Test fun theReplyBar() {
        val target = ReplyTarget.Target(id = 7, preview = "The release is ready. Install Agent-0.15.116.apk")
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    androidx.compose.foundation.layout.Column { com.past9.phoneaos.ui.ReplyBar(target, onCancel = {}) }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File("build/design/reply-bar-${if (dark) "dark" else "light"}.png").path)
    }
}
