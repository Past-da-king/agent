package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.StopConfirmSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The confirmation bottom sheets that guard every helper stop, 390dp wide, light and dark: build/stops PNGs. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StopGuardShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun shot(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
        File("build/stops").mkdirs()
        rule.onRoot().captureRoboImage(File("build/stops/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun stopHelperAsks() = shot("stop-helper") {
        StopConfirmSheet(ctx.getString(R.string.ui_helper_eyebrow), ctx.getString(R.string.stop_guard_helper_title),
            ctx.getString(R.string.stop_guard_helper_line, "Researcher"), ctx.getString(R.string.stop_guard_stop_helper),
            ctx.getString(R.string.stop_guard_keep_working), {}, {})
    }

    @Test fun stopCardAsks() = shot("stop-card") {
        StopConfirmSheet(ctx.getString(R.string.ui_helper_eyebrow), ctx.getString(R.string.stop_guard_card_title, "Researcher"),
            ctx.getString(R.string.stop_guard_card_line, "Researcher"), ctx.getString(R.string.stop_guard_stop_agent),
            ctx.getString(R.string.stop_guard_keep_working), {}, {})
    }

    @Test fun stopEverythingAsks() = shot("stop-everything") {
        StopConfirmSheet(ctx.getString(R.string.stop_guard_chat_eyebrow), ctx.getString(R.string.stop_guard_all_title),
            ctx.resources.getQuantityString(R.plurals.stop_guard_all_line, 2, 2), ctx.getString(R.string.stop_guard_stop_all),
            ctx.getString(R.string.stop_guard_keep_going), {}, {})
    }

    @Test fun stopProjectAsks() = shot("stop-project") {
        StopConfirmSheet(ctx.getString(R.string.ui_project_eyebrow), ctx.getString(R.string.stop_guard_project_title),
            ctx.getString(R.string.stop_guard_project_line, "Garden"), ctx.getString(R.string.stop_guard_stop_agents),
            ctx.getString(R.string.stop_guard_keep_going), {}, {})
    }
}
