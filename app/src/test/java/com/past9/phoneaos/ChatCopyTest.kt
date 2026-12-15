package com.past9.phoneaos

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.Md
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatCopyTest(private val width: Int, private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}dp-dark={1}")
        fun modes() = listOf(arrayOf(390, false), arrayOf(390, true), arrayOf(1440, false), arrayOf(1440, true))
    }
    @get:Rule val rule = createComposeRule()

    private val draft = "Friday EOD\n\n- Shipped the _booking_ fix\n- Reviewed the redirects\n\nThanks!"
    private val card = "```openui-lang\nroot = Card([draft])\ndraft = MarkDownRenderer(${JSONObject.quote(draft)}, \"sunk\")\n```"

    @Test fun wholeMessagePreservesProseCodeAndCardText() {
        assertEquals(draft, Md.clipboardText(card))
        assertEquals("Start\n\n\n$draft\n\nEnd\n", Md.clipboardText("Start\n\n\n$card\n\nEnd\n"))
        val example = "````md\r\n$card\r\n````\r\n"
        assertEquals(example, Md.clipboardText(example))
        assertEquals("Draft", Md.clipboardText("Draft\n~~~openui-lang\r\nroot = "))
    }

    @Test fun draftAndCodeButtonsCopyToTheAndroidClipboard() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h844dp-mdpi")
        rule.setContent {
            val context = LocalContext.current
            var pasted by remember { mutableStateOf("") }
            AppTheme(dark = dark) {
                Column {
                    Markdown("$card\n\n```sh\nprintf 'Hello'\n```")
                    OutlinedTextField(pasted, { pasted = it }, Modifier.testTag("paste-target"))
                    TextButton(onClick = {
                        pasted = context.getSystemService(ClipboardManager::class.java)
                            .primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    }) { Text("Paste") }
                }
            }
        }
        rule.onRoot().captureRoboImage(File("build/design/copy-$width-dark-$dark.png").path)
        rule.onNodeWithTag("markdown-copy").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("Paste").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithTag("paste-target").assertTextContains(draft)
        rule.onNodeWithTag("code-copy").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("Paste").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithTag("paste-target").assertTextContains("printf 'Hello'")
    }
}
