package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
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

    @Test fun aLinkedComputerOrNoLinkGoesStraightThrough() {
        assertFalse(Pairing.replacesLink(link, offer("mesh-1", mine)))
        assertFalse(Pairing.replacesLink(null, offer("mesh-1", other)))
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
