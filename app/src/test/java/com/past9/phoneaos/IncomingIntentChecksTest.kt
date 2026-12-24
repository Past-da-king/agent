package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.WebNotifications
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.remote.LinkStep
import com.past9.phoneaos.remote.incomingPairingStep
import org.junit.Assert.assertEquals
import com.past9.phoneaos.remote.BrainRef
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.PairOffer
import com.past9.phoneaos.remote.Pairing
import com.past9.phoneaos.share.ShareStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncomingIntentChecksTest {
    private val mine = "a".repeat(43)
    private val other = "b".repeat(43)
    private val link = Link("mesh-1", "phone", "pass", "Computer", listOf(BrainRef("n", "Computer", listOf("https://computer.test:7787"), mine, 0)), 1L)
    private fun offer(mesh: String, fp: String?) = PairOffer(mesh, "n", "Computer", listOf("https://computer.test:7787"), fp, "code")

    @Test fun aNewCertificateAsksFirstWhateverTheLinkSaysItIs() {
        assertTrue(Pairing.replacesLink(link, offer("mesh-1", other)))
        assertTrue(Pairing.replacesLink(link, offer("mesh-2", other)))
        assertTrue(Pairing.replacesLink(link, offer("mesh-1", null)))
    }

    @Test fun everyExternalPairingLinkStartsAtConfirmation() {
        fun url(fp: String) = "agent://pair?v=1&mesh=mesh-1&name=Computer&u=https://computer.test:7787&fp=$fp&c=ABCDEFGH"
        listOf(
            null to other,
            link to mine,
            link to other,
        ).forEach { (current, fp) ->
            assertTrue(incomingPairingStep(url(fp), current, "Invalid") is LinkStep.Confirm)
        }
        assertTrue(incomingPairingStep("agent://pair", null, "Invalid") is LinkStep.Failed)
    }

    @Test fun notificationsUseTheBrowserAttributedTopLevelOrigin() {
        val origin = android.net.Uri.parse("https://sender.example:8443")
        assertEquals("sender.example:8443", WebNotifications.sourceHost(origin, true))
        assertNull(WebNotifications.sourceHost(origin, false))
        assertNull(WebNotifications.sourceHost(android.net.Uri.parse("file:///data/example"), true))
    }

    @Test fun onlyNewInstallationsDefaultToDisabledWhatsAppForwarding() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = ctx.getSharedPreferences("settings", 0)
        prefs.edit().clear().commit()
        assertFalse(SettingsStore(ctx).state.value.whatsappBridge)
        prefs.edit().putBoolean("onboarded", true).commit()
        assertFalse(SettingsStore(ctx).state.value.whatsappBridge)
        prefs.edit().clear().putBoolean("onboarded", true).commit()
        assertTrue(SettingsStore(ctx).state.value.whatsappBridge)
        prefs.edit().putBoolean("whatsappBridge", false).commit()
        assertFalse(SettingsStore(ctx).state.value.whatsappBridge)
    }

    @Test fun addressHooksAreForDebugBuildsOnly() {
        assertTrue(debugHook("browser", "browser", debug = true))
        assertFalse(debugHook("browser", "browser", debug = false))
        assertFalse(debugHook("probe", "probe", debug = false))
    }

    @Test fun theAppsOwnPrivateFilesAreNotImportedAsShares() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val secret = File(ctx.dataDir, "shared_prefs/settings.xml").apply { parentFile?.mkdirs(); writeText("private") }
        assertNull(ShareStore.import(ctx, "file://" + secret.absolutePath, 0, 1L))
        val dotted = File(ctx.filesDir, "../shared_prefs/settings.xml")
        assertNull(ShareStore.import(ctx, "file://" + dotted.path, 0, 1L))
    }
}
