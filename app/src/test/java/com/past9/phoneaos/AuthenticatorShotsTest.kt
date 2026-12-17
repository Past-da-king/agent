package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.AuthManualSheet
import com.past9.phoneaos.ui.AuthScanner
import com.past9.phoneaos.ui.AuthenticatorScreen
import com.past9.phoneaos.ui.LocalScanPreview
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.ScanPreview
import com.past9.phoneaos.ui.ScanVerdict
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import com.past9.phoneaos.agent.AgentStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The Authenticator's screenshot pass (0.15.130), light and dark, at the A35's size. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AuthenticatorShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
        private val out = System.getProperty("auth.shots.dir") ?: "build/auth-shots"
    }
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, mode: String? = null, content: @Composable () -> Unit) {
        val files = ApplicationProvider.getApplicationContext<android.content.Context>().filesDir
        File(files, "auth-shots").apply { if (mode == null) delete() else writeText(mode) }
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark, dynamicColor = false) { CompositionLocalProvider(LocalSheetPreview provides true) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } } }
        rule.mainClock.advanceTimeBy(1500)
        rule.onRoot().captureRoboImage(File(out, "${if (dark) "dark" else "light"}-$name.png").path)
    }

    @Test fun home() = shot("01-home") { HomeScreen(HomeState(userName = "Ayanda", status = AgentStatus(), now = System.currentTimeMillis()), HomeActions()) }
    @Test fun list() = shot("02-list", "demo list") { AuthenticatorScreen(null) {} }
    @Test fun add() = shot("03-add-sheet", "demo add") { AuthenticatorScreen(null) {} }
    @Test fun scanner() = shot("04-scanner") { CompositionLocalProvider(LocalScanPreview provides ScanPreview()) { AuthScanner(false, {}, {}) { ScanVerdict.Done } } }
    @Test fun scannerError() = shot("05-scanner-not-2fa") {
        CompositionLocalProvider(LocalScanPreview provides ScanPreview(ScanVerdict.Problem(Icons.Rounded.QrCode2, "That’s not a 2FA code", "Look for the QR code on the site’s two-step or authenticator setup page."))) {
            AuthScanner(false, {}, {}) { ScanVerdict.Done }
        }
    }
    @Test fun cameraAsk() = shot("06-camera-permission") { AuthScanner(false, {}, {}) { ScanVerdict.Done } }
    @Test fun manual() = shot("07-manual-form") {
        AuthManualSheet(System.currentTimeMillis(), false, {}, {}, {}, initial = "otpauth://totp/GitHub:ayanda%40past9.dev?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=GitHub")
    }
    @Test fun empty() = shot("08-empty", "empty list") { AuthenticatorScreen(null) {} }
    @Test fun settings() = shot("09-settings-sheet", "demo settings") { AuthenticatorScreen(null) {} }
    @Test fun account() = shot("10-account-sheet", "demo account") { AuthenticatorScreen(null) {} }
    @Test fun passwords() = shot("11-passwords", "demo passwords") { AuthenticatorScreen(null) {} }
    @Test fun loginSheet() = shot("12-login-sheet", "demo login") { AuthenticatorScreen(null) {} }
    @Test fun loginShown() = shot("13-login-shown", "demo login shown") { AuthenticatorScreen(null) {} }
    @Test fun passwordsEmpty() = shot("14-passwords-empty", "empty passwords") { AuthenticatorScreen(null) {} }
}
