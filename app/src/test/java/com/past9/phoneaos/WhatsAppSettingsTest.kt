package com.past9.phoneaos

import android.app.Notification
import android.app.Person
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.system.WhatsAppMessage
import com.past9.phoneaos.ui.screens.NotificationsActions
import com.past9.phoneaos.ui.screens.NotificationsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WhatsAppSettingsTest(private val width: Int, private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dp, dark={1}")
        fun params() = listOf(390, 1440).flatMap { width ->
            listOf(false, true).map { dark -> arrayOf<Any>(width, dark) }
        }
    }

    @get:Rule val rule = createComposeRule()

    @Test fun switchShowsAndChangesForwardingState() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h844dp-mdpi")
        var enabled by mutableStateOf(true)
        rule.setContent {
            AppTheme(dark = dark, accent = "lime", mascot = "ghost", dynamicColor = false) {
                Surface {
                    NotificationsScreen(true, emptyList(), emptySet(), emptyList(),
                        NotificationsActions(whatsappBridge = enabled, onWhatsAppBridge = { enabled = it }))
                }
            }
        }
        val on = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        val off = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)
        val dir = File("build/outputs/whatsapp-settings-proof").apply { mkdirs() }
        rule.onRoot().captureRoboImage(File(dir, "notifications-$width-${if (dark) "dark" else "light"}.png").path)
        rule.onNode(on).performClick()
        rule.onNode(off).assertExists()
    }

    @Suppress("DEPRECATION")
    @Test fun extractsAndroidMessagingStyleAndIgnoresSummariesAndOtherApps() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val user = Person.Builder().setName("Owner").build()
        val sender = Person.Builder().setName("Sam").build()
        val style = Notification.MessagingStyle(user).setConversationTitle("Family").setGroupConversation(true)
            .addMessage("Earlier preview", 123L, sender).addMessage("📷 Caption", 456L, sender)
        val n = Notification.Builder(ctx, "stub").setSmallIcon(android.R.drawable.ic_dialog_email).setStyle(style).build()
        fun posted(pkg: String) = StatusBarNotification(pkg, pkg, 1, null, 0, 0, 0, n, Process.myUserHandle(), 789L)
        val message = WhatsAppMessage.read(posted("com.whatsapp.w4b"))
        assertEquals("Sam", message?.sender)
        assertEquals("Family", message?.chat)
        assertEquals("[photo]", message?.text)
        assertEquals(456L, message?.time)
        assertEquals(true, message?.group)
        assertNull(WhatsAppMessage.read(posted("com.example.other")))
        n.flags = n.flags or Notification.FLAG_GROUP_SUMMARY
        assertNull(WhatsAppMessage.read(posted("com.whatsapp")))
    }
}
