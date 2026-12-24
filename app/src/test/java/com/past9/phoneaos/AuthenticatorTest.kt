package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.AuthenticatorAccount
import com.past9.phoneaos.ui.AuthenticatorCallbacks
import com.past9.phoneaos.ui.AuthenticatorContent
import com.past9.phoneaos.ui.AuthenticatorSheets
import com.past9.phoneaos.ui.AuthenticatorUi
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Authenticator screen's states and sheets: locked, waiting for the fingerprint (with the setup code), the
 * empty first-run state, the account list with live and locked codes, search with no match, and every sheet's
 * actions. No network: AuthenticatorContent and AuthenticatorSheets are stateless.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AuthenticatorTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val now = 1_000_000L

    private fun account(ref: String = "a1", name: String = "GitHub", issuer: String = "GitHub", account: String = "ayanda@example.com",
                        code: String = "482193", period: Int = 30, expiresAt: Long = now + 21_000L) =
        AuthenticatorAccount(ref, name, issuer, account, code, period, expiresAt)

    private fun screen(ui: AuthenticatorUi, cb: AuthenticatorCallbacks = AuthenticatorCallbacks()) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { AuthenticatorContent(ui, cb) }
            }
        }
    }

    private fun sheet(sheet: String, account: AuthenticatorAccount? = account(), value: String = "",
                      cb: AuthenticatorCallbacks = AuthenticatorCallbacks(), onValue: (String) -> Unit = {}, onCamera: () -> Unit = {}, onScan: (String) -> Unit = {}) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AuthenticatorSheets(sheet, account, value, cb, onValue, onCamera, onScan)
                    }
                }
            }
        }
    }

    private fun s(id: Int) = ctx.getString(id)

    @Test fun lockedStateOffersUnlock() {
        var unlocked = 0
        screen(AuthenticatorUi(connected = true, accounts = null, busy = false), AuthenticatorCallbacks(onUnlock = { unlocked++ }))
        rule.onNodeWithText(s(R.string.auth_locked_title)).assertExists()
        rule.onNodeWithText(s(R.string.auth_unlock)).performClick()
        rule.waitForIdle()
        assertEquals(1, unlocked)
    }

    @Test fun waitingStateShowsTheSetupCodeInGroups() {
        screen(AuthenticatorUi(accounts = null, busy = true, pendingSetupCode = "482 193"))
        rule.onNodeWithText(s(R.string.auth_setup_title)).assertExists()
        rule.onNodeWithText("482 193").assertExists()
        rule.onNodeWithText(s(R.string.auth_setup_line)).assertExists()
    }

    @Test fun emptyStateOffersAddAccount() {
        var added = 0
        screen(AuthenticatorUi(accounts = emptyList()), AuthenticatorCallbacks(onAdd = { added++ }))
        rule.onNodeWithText(s(R.string.auth_empty_title)).assertExists()
        rule.onNodeWithText(s(R.string.auth_empty_line)).assertExists()
        // The big primary button at the thumb (the top bar's + also exists).
        rule.onAllNodesWithText(s(R.string.auth_add_account))[0].performClick()
        rule.waitForIdle()
        assertEquals(1, added)
    }

    @Test fun listShowsCodeLockedRowAndEmptySearch() {
        val live = account()
        val locked = account(ref = "a2", name = "Bank", issuer = "Bank", account = "ayanda", code = "")
        var copied = ""
        var acted = ""
        val cb = AuthenticatorCallbacks(onCopy = { copied = it.ref }, onActions = { acted = it.ref })
        screen(AuthenticatorUi(accounts = listOf(live, locked), now = now), cb)
        rule.onNodeWithText("482 193").assertExists()
        rule.onNodeWithText(s(R.string.auth_unlock_code)).assertExists()
        rule.onNodeWithText("482 193").performClick()
        rule.waitForIdle()
        assertEquals("a1", copied)
        // Long press opens the account actions, same as the more button.
        rule.onNodeWithText(s(R.string.auth_unlock_code)).performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals("a2", acted)
        rule.onAllNodesWithContentDescription(s(R.string.auth_account_actions))[0].performClick()
        rule.waitForIdle()
        assertEquals("a1", acted)
    }

    @Test fun searchWithNoMatchSaysSo() {
        screen(AuthenticatorUi(accounts = listOf(account()), query = "nothing-like-this", now = now))
        rule.onNodeWithText(s(R.string.auth_no_match_title)).assertExists()
        rule.onNodeWithText("482 193").assertDoesNotExist()
    }

    @Test fun addSheetOffersScanAndPaste() {
        var scanned = 0
        var pasted = 0
        sheet("add", cb = AuthenticatorCallbacks(onStartScan = { scanned++ }, onPasteLink = { pasted++ }))
        rule.onNodeWithText(s(R.string.auth_scan_qr)).assertExists()
        rule.onNodeWithText(s(R.string.auth_paste_link)).performClick()
        rule.waitForIdle()
        assertEquals(1, pasted)
    }

    @Test fun scanSheetShowsPreviewFrameTorchAndCancel() {
        var dismissed = 0
        sheet("scan", cb = AuthenticatorCallbacks(onDismissSheet = { dismissed++ }))
        rule.onNodeWithText(s(R.string.auth_scan_title)).assertExists()
        rule.onNodeWithContentDescription(s(R.string.auth_torch_on)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.auth_torch_off)).assertExists()
        rule.onNodeWithText(s(R.string.auth_cancel)).performClick()
        rule.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test fun pasteSheetAddsTheLinkOnlyWhenThereIsOne() {
        var addedUri = ""
        var value = ""
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AuthenticatorSheets("paste", account(), value, AuthenticatorCallbacks(onAddUri = { addedUri = it }), { value = it }, {}, {})
                    }
                }
            }
        }
        rule.onNodeWithText(s(R.string.auth_add_account)).assertIsNotEnabled()
    }

    @Test fun removeSheetConfirmsAndCancelDoesNothing() {
        var removed = ""
        var dismissed = 0
        val target = account()
        sheet("remove", account = target, cb = AuthenticatorCallbacks(onRemove = { removed = it.ref }, onDismissSheet = { dismissed++ }))
        rule.onNodeWithText(s(R.string.auth_remove_title)).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.auth_remove_line, target.name)).assertExists()
        rule.onNodeWithText(s(R.string.auth_cancel)).performClick()
        rule.waitForIdle()
        assertTrue(removed.isEmpty())
        assertEquals(1, dismissed)
    }

    @Test fun actionsSheetRenamesAndRemovesThroughCallbacks() {
        var renamed = ""
        var asked = ""
        val target = account()
        sheet("actions", account = target, cb = AuthenticatorCallbacks(onRename = { renamed = it.ref }, onAskRemove = { asked = it.ref }))
        rule.onNodeWithText(s(R.string.auth_remove)).performClick()
        rule.waitForIdle()
        assertEquals("a1", asked)
        rule.onNodeWithText(s(R.string.auth_rename)).performClick()
        rule.waitForIdle()
        assertEquals("a1", renamed)
    }

    @Test fun renameSheetSavesTheTypedName() {
        var saved: Pair<String, String>? = null
        val target = account()
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AuthenticatorSheets("rename", target, "Work GitHub", AuthenticatorCallbacks(onRenameValue = { a, name -> saved = a.ref to name }), {}, {}, {})
                    }
                }
            }
        }
        rule.onNodeWithText(s(R.string.auth_save_name)).performClick()
        rule.waitForIdle()
        assertEquals("a1" to "Work GitHub", saved)
    }
}
