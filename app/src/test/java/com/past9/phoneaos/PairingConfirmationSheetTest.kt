package com.past9.phoneaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.remote.LinkScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PairingConfirmationSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anExternalOfferShowsTheSheetAndCanBeDismissedWithoutPairing() {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-mdpi")
        val offer = "agent://pair?v=1&name=Computer&u=https://computer.test:7787&fp=${"a".repeat(43)}&c=ABCDEFGH"
        var dismissed = false
        compose.setContent {
            AppTheme(dark = false, accent = "iris", mascot = "scout", dynamicColor = false) {
                LinkScreen(onBack = { dismissed = true }, onLinked = { error("Pairing ran before confirmation") }, offerText = offer)
            }
        }
        compose.onNodeWithText("Link this phone to Computer?").assertIsDisplayed()
        compose.onNodeWithText("Link to Computer").assertIsDisplayed()
        val proof = File("build/outputs/pairing-proof/pairing-confirmation.png")
        proof.parentFile?.mkdirs()
        compose.onRoot().captureRoboImage(proof.path)
        compose.onNodeWithText("Not now").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }
}
