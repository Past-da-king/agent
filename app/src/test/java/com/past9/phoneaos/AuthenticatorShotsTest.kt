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
import com.past9.phoneaos.ui.AuthenticatorAccount
import com.past9.phoneaos.ui.AuthenticatorCallbacks
import com.past9.phoneaos.ui.AuthenticatorContent
import com.past9.phoneaos.ui.AuthenticatorSheets
import com.past9.phoneaos.ui.AuthenticatorUi
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The Authenticator screen's states and sheets at 390dp, light and dark: build/authenticator PNGs. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AuthenticatorShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val now = 1_000_000L

    private val live = AuthenticatorAccount("a1", "GitHub", "GitHub", "ayanda@example.com", "482193", 30, now + 21_000L)
    private val live2 = AuthenticatorAccount("a2", "Proton Mail", "Proton", "ayanda", "004512", 30, now + 7_000L)
    private val locked = AuthenticatorAccount("a3", "Capitec", "Capitec", "ayanda", "", 30, now)

    private fun shot(name: String, sheet: Boolean = false, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                val body = @Composable {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
                if (sheet) CompositionLocalProvider(LocalSheetPreview provides true) { body() } else body()
            }
        }
        rule.mainClock.advanceTimeBy(900)
        File("build/authenticator").mkdirs()
        rule.onRoot().captureRoboImage(File("build/authenticator/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun locked() = shot("01-locked") { AuthenticatorContent(AuthenticatorUi(accounts = null, busy = false), AuthenticatorCallbacks()) }
    @Test fun waiting() = shot("02-waiting") { AuthenticatorContent(AuthenticatorUi(accounts = null, busy = true), AuthenticatorCallbacks()) }
    @Test fun setupCode() = shot("03-setup-code") { AuthenticatorContent(AuthenticatorUi(accounts = null, busy = true, pendingSetupCode = "482 193"), AuthenticatorCallbacks()) }
    @Test fun offline() = shot("04-offline") { AuthenticatorContent(AuthenticatorUi(connected = false), AuthenticatorCallbacks()) }
    @Test fun empty() = shot("05-empty") { AuthenticatorContent(AuthenticatorUi(accounts = emptyList()), AuthenticatorCallbacks()) }
    @Test fun accounts() = shot("06-accounts") { AuthenticatorContent(AuthenticatorUi(accounts = listOf(live, live2, locked), now = now), AuthenticatorCallbacks()) }
    @Test fun noMatch() = shot("07-no-match") { AuthenticatorContent(AuthenticatorUi(accounts = listOf(live, live2, locked), query = "netflix", now = now), AuthenticatorCallbacks()) }
    @Test fun error() = shot("08-error") { AuthenticatorContent(AuthenticatorUi(accounts = listOf(live), error = ctx.getString(R.string.auth_error_unlock), now = now), AuthenticatorCallbacks()) }

    @Test fun sheetAdd() = shot("10-sheet-add", sheet = true) { AuthenticatorSheets("add", null, "", AuthenticatorCallbacks(), {}, {}, {}) }
    @Test fun sheetScan() = shot("11-sheet-scan", sheet = true) { AuthenticatorSheets("scan", null, "", AuthenticatorCallbacks(), {}, {}, {}) }
    @Test fun sheetPaste() = shot("12-sheet-paste", sheet = true) { AuthenticatorSheets("paste", null, "otpauth://totp/GitHub:ayanda?secret=JBSWY3DPEHPK3PXP", AuthenticatorCallbacks(), {}, {}, {}) }
    @Test fun sheetRename() = shot("13-sheet-rename", sheet = true) { AuthenticatorSheets("rename", live, "GitHub", AuthenticatorCallbacks(), {}, {}, {}) }
    @Test fun sheetActions() = shot("14-sheet-actions", sheet = true) { AuthenticatorSheets("actions", live, "", AuthenticatorCallbacks(), {}, {}, {}) }
    @Test fun sheetRemove() = shot("15-sheet-remove", sheet = true) { AuthenticatorSheets("remove", live, "", AuthenticatorCallbacks(), {}, {}, {}) }
}
