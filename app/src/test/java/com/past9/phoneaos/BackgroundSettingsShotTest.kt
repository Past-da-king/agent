package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** TEMPORARY: the new Settings > Chat row, to look at it at 390 in light and dark. Deleted after the look. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackgroundSettingsShotTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    @Test fun chatSection() {
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                    SettingsScreen(AgentSettings(mode = PowerMode.NONE, showBackgroundMessages = true), RuntimeInfo(false, 0, false, "not set up"), "0.15.94", SettingsActions())
                }
            }
        }
        rule.waitForIdle()
        val out = File("/tmp/background-flag-shots/settings-${if (dark) "dark" else "light"}.png").also { it.parentFile?.mkdirs() }
        rule.onRoot().captureRoboImage(out.path)
    }
}
