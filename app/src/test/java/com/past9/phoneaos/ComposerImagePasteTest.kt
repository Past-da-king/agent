package com.past9.phoneaos

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputContentInfo
import androidx.activity.ComponentActivity
import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.ComposerBox
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.composerActionsFor
import com.past9.phoneaos.ui.imageUri
import com.past9.phoneaos.ui.screens.MessageComposer
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposerImagePasteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val screenshot = Uri.parse("content://screenshots/capture.png")
    private lateinit var photoPath: String
    private val box = ComposerBox(mutableStateOf(""))
    private val sent = mutableListOf<Pair<String, List<String>>>()

    private fun show(
        dark: Boolean = false,
        choices: MutableList<String> = mutableListOf(),
        toolbar: TextContextMenuProvider? = null,
        sheetPreview: Boolean = false,
        inputInterceptor: PlatformTextInputInterceptor? = null,
    ) {
        photoPath = File(rule.activity.cacheDir, "composer-screenshot.jpg").apply {
            val bitmap = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.rgb(68, 109, 167))
            outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bitmap.recycle()
        }.path
        val actions = composerActionsFor(box, null, false, CoroutineScope(Dispatchers.Unconfined),
            send = { text, images, _ -> sent += text to images }).copy(
            onPasteImages = { uris, _ ->
                assertEquals(listOf(screenshot), uris)
                box.addPhoto(photoPath)
            },
            onAttach = { choices += "photo" },
            onAttachDoc = { choices += "files" },
            onCamera = { anchor -> assertNotEquals(Rect.Zero, anchor); choices += "camera" },
        )
        rule.setContent {
            AppTheme(dark = dark) {
                val composer: @androidx.compose.runtime.Composable () -> Unit = {
                    Surface(Modifier.fillMaxSize()) {
                        Box(contentAlignment = Alignment.BottomCenter) {
                            MessageComposer(box.draft, { box.draft = it }, false, actions, box.attachments)
                        }
                    }
                }
                CompositionLocalProvider(LocalSheetPreview provides sheetPreview) {
                    when {
                        toolbar != null -> CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar, content = composer)
                        inputInterceptor != null -> InterceptPlatformTextInput(inputInterceptor, composer)
                        else -> composer()
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun imageClip() = ClipData("Screenshot", arrayOf("image/png"), ClipData.Item(screenshot))

    @Test fun onlyImageContentUrisAreConsumedFromAMixedClip() {
        val clip = imageClip().apply { addItem(ClipData.Item("keep these words")) }
        assertEquals(screenshot, clip.getItemAt(0).imageUri(clip) { null })
        assertNull(clip.getItemAt(1).imageUri(clip) { null })
        assertNull(clip.getItemAt(0).imageUri(clip) { "application/pdf" })
        assertNull(ClipData.Item(Uri.parse("file:///private/photo.png")).imageUri(clip) { "image/png" })
    }

    @Test fun keyboardCommitOffersImagesAndSendsThroughThePhotoPath() {
        var request: androidx.compose.ui.platform.PlatformTextInputMethodRequest? = null
        show(inputInterceptor = PlatformTextInputInterceptor { inputRequest, _ ->
            request = inputRequest
            kotlinx.coroutines.awaitCancellation()
        })
        rule.onNode(hasSetTextAction()).performTouchInput { click() }
        rule.waitUntil(5_000) { request != null }
        rule.runOnIdle {
            val info = EditorInfo()
            val connection = requireNotNull(request).createInputConnection(info)
            assertTrue(info.contentMimeTypes.orEmpty().any { ClipDescription.compareMimeTypes("image/png", it) })
            assertTrue(connection.commitContent(InputContentInfo(screenshot, imageClip().description, null), 0, null))
        }
        rule.onNodeWithContentDescription("Remove photo 1", useUnmergedTree = true).assertExists()
        assertTrue(sent.isEmpty())
        rule.onNodeWithContentDescription("Send (swipe up for a voice reply)", useUnmergedTree = true)
            .performTouchInput { click() }
        rule.runOnIdle { assertEquals(listOf("" to listOf(photoPath)), sent) }
        rule.onNodeWithContentDescription("Remove photo 1", useUnmergedTree = true).assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun clipboardPasteKeepsDraftAndPastedPhotoCanBeRemoved() {
        show()
        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("Keep these words")
        rule.runOnIdle {
            rule.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(imageClip())
        }
        field.performKeyInput { pressKey(Key.Paste) }
        rule.runOnIdle { assertEquals("Keep these words", box.draft) }
        rule.onNodeWithContentDescription("Remove photo 1", useUnmergedTree = true).performTouchInput { click() }
        rule.runOnIdle { assertTrue(box.attachments.isEmpty()) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun plainTextStillPastesAsText() {
        show()
        val field = rule.onNode(hasSetTextAction()).performClick()
        rule.runOnIdle {
            rule.activity.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Text", "plain text"))
        }
        field.performKeyInput { pressKey(Key.Paste) }
        rule.runOnIdle {
            assertEquals("plain text", box.draft)
            assertTrue(box.attachments.isEmpty())
        }
    }

    @Test fun longPressOffersPasteImageForAnEmptyDraft() {
        var menu: TextContextMenuDataProvider? = null
        show(toolbar = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                menu = dataProvider
                kotlinx.coroutines.awaitCancellation()
            }
        })
        rule.runOnIdle {
            rule.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(imageClip())
        }
        rule.onNode(hasSetTextAction()).performTouchInput { longClick() }
        rule.waitUntil(5_000) { menu != null }
        rule.runOnIdle {
            val paste = requireNotNull(menu).data().components.filterIsInstance<TextContextMenuItem>()
                .single { it.label == "Paste image" }
            paste.onClick(object : TextContextMenuSession { override fun close() {} })
        }
        rule.onNodeWithContentDescription("Photo 1 to send").assertExists()
        assertTrue(sent.isEmpty())
    }

    @Test fun attachmentSheetOffersPhotoCameraAndFilesIncludingPdfs() {
        val choices = mutableListOf<String>()
        show(choices = choices)
        for (label in listOf("Photo", "Take a photo", "Document")) {
            rule.onNodeWithContentDescription("Attach a photo or document").performClick()
            rule.onNodeWithText("PDF, Word, text, CSV, scans").assertIsDisplayed()
            rule.onNodeWithText(label).performClick()
            rule.waitForIdle()
        }
        assertEquals(listOf("photo", "camera", "files"), choices)
    }

    private fun shots(width: Int, dark: Boolean) {
        show(dark, sheetPreview = true)
        val theme = if (dark) "dark" else "light"
        rule.runOnIdle { box.addPhoto(photoPath) }
        rule.onRoot().captureRoboImage("build/paste-shots/composer-$width-$theme.png")
        rule.onNodeWithContentDescription("Attach a photo or document").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("PDF, Word, text, CSV, scans").assertIsDisplayed()
        rule.onRoot().captureRoboImage("build/paste-shots/sheet-$width-$theme.png")
    }

    @Test fun phoneLight() = shots(390, false)
    @Test fun phoneDark() = shots(390, true)
    @Test @Config(qualifiers = "w1440dp-h900dp-mdpi") fun wideLight() = shots(1440, false)
    @Test @Config(qualifiers = "w1440dp-h900dp-mdpi") fun wideDark() = shots(1440, true)
}
