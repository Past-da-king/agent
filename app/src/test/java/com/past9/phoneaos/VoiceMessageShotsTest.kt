package com.past9.phoneaos

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.VoiceRecordBar
import com.past9.phoneaos.ui.screens.UserBubble
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.voice.VoiceMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The voice message's recording bar and his voice message bubble, at 390 wide, light and dark. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w390dp-h844dp-xxhdpi")
class VoiceMessageShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private fun file(name: String) = File("build/voice-message/390/$name-${if (dark) "dark" else "light"}.png").also { it.parentFile?.mkdirs() }.path

    @Test fun theRecordingBarHasATimerLevelsDeleteAndSend() {
        var deleted = 0; var sent = 0
        val levels = FloatArray(40) { i -> listOf(0.002f, 0.02f, 0.06f, 0.15f, 0.04f, 0.01f)[i % 6] }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)) {
                        VoiceRecordBar(1_000L, onDelete = { deleted++ }, onSend = { sent++ }, levels = { n -> levels.copyOfRange(levels.size - n, levels.size) },
                            now = { 1_000L + 67_300L }, live = false)
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("voice-record-bar").assertIsDisplayed()
        rule.onNodeWithText("1:07").assertIsDisplayed()
        rule.onRoot().captureRoboImage(file("recording-bar"))
        rule.onNodeWithTag("voice-delete").performClick()
        rule.onNodeWithTag("voice-send").performClick()
        assertEquals(1, deleted); assertEquals(1, sent)
    }

    @Test fun hisVoiceMessageIsAPlayerOnHisSide() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val take = "20261209-101530"
        File(app.filesDir, "dictation/$take.wav").apply { parentFile!!.mkdirs(); writeBytes(VoiceMessage.wav(ByteArray(32_000 * 4))) }
        val meta = JSONObject().put("own", true).put("voice", VoiceMessage.voiceMeta(take))
            .put("dictation", JSONObject().put("id", take).put("pending", false).put("final", true)).toString()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.align(Alignment.TopCenter).padding(16.dp, 120.dp, 16.dp, 0.dp)) {
                        UserBubble(ChatItem(id = 7_001, kind = "user", text = "Book the table for Friday at seven.", meta = meta))
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("own-voice-message").assertIsDisplayed()
        rule.onNodeWithText("Read it").assertIsDisplayed()
        rule.onRoot().captureRoboImage(file("bubble"))
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText("Read it").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(file("bubble-read"))
        rule.onNodeWithText("Book the table for Friday at seven.").assertIsDisplayed()
    }
}
