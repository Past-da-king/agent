package com.past9.phoneaos.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Text that must show character for character: a password, a token, an API key, a recovery code, a path — anything he
 * will read out or copy into another app.
 *
 * 11 Dec 2026: "Vault passwords are not displayed exactly as stored - characters come out altered". The phone has no
 * Vault screen, so a password reaches him as chat text or card text, and every one of those goes through the markdown
 * renderer. That renderer ate characters: `*` and `_` and a backtick pair turned into styling and the marks vanished,
 * a line starting with `#` or `- ` lost its mark, an inline code span was padded with spaces on both sides, a long URL
 * was shortened with an ellipsis, and the whole message was trimmed. A password shown that way is a wrong password.
 *
 * So anything that looks like a secret is drawn verbatim: monospace, no markdown pass, no autolinking, no trimming, no
 * ellipsis, wrapping but never shortened — and copied as exactly the bytes that arrived.
 */
object Secrets {
    /** A label with a value after it: "Password: ...", "token = ...", "Your PIN is ...". */
    private val labelled = Regex(
        """(?i)\b(passwords?|passphrases?|passcodes?|pincodes?|pins?|secrets?|tokens?|api[ _-]?keys?|private keys?|keys?|recovery codes?|one[- ]time codes?|2fa codes?|otp)\b\s*(?:[:=]|\bis\b)\s*\S"""
    )

    /** A vault placeholder the computer fills in: the value behind it is a secret by definition. */
    private val vaultMark = Regex("""\{\{vault:[^}]+\}\}|\[vault:[^]]+\]""")

    /** Characters a markdown pass would eat or reshape, so a token carrying one is never a plain word. */
    private val marks = "*_`[](){}<>\\|~^@#"

    private val url = Regex("""^https?://\S+$""")
    private val plainWord = Regex("""^[A-Za-z][A-Za-z.'’\-]*$""")
    private val plainNumber = Regex("""^[R$€£]?\d[\d,.\s:/-]*$""")

    /** One line that must be shown as it is. */
    fun looks(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty()) return false
        if (vaultMark.containsMatchIn(t)) return true
        if (labelled.containsMatchIn(t)) return true
        // A single run of characters that no sentence would be: a bare password, token, key or path.
        if (t.length < 6) return false
        if (t.any { it == ' ' || it == '\t' }) return false
        if (url.matches(t)) return false
        if (plainWord.matches(t)) return false
        if (plainNumber.matches(t)) return false
        // A single run of characters that carries a mark markdown eats, mixes letters and digits, starts or ends on a
        // symbol, or is simply long: a bare password, token, key, code or path. A sentence is never one of these.
        val marky = t.any { c -> c in marks }
        val mixed = t.any { it.isLetter() } && t.any { it.isDigit() }
        val edged = !t.first().isLetterOrDigit() || !t.last().isLetterOrDigit()
        return marky || t.length >= 12 || (mixed && t.length >= 6) || (edged && t.length >= 6)
    }

    /** The whole message is secret: nothing in it may be styled, linked, trimmed or shortened. */
    fun whole(text: String): Boolean {
        val lines = text.lines().filter { it.isNotBlank() }
        return lines.isNotEmpty() && lines.all { looks(it) }
    }
}

/**
 * Draw text exactly as it arrived: monospace, wrapped (never cut), selectable, and with one tap to copy every byte.
 * [label] is shown above it when there is more than the value.
 */
@Composable
fun Verbatim(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface,
             style: TextStyle = MaterialTheme.typography.bodyMedium, copyable: Boolean = true, label: String? = null) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    Surface(modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant)) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)) {
            if (label != null) Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectionContainer(Modifier.weight(1f)) {
                    Text(text, style = style.copy(fontFamily = FontFamily.Monospace), color = color, modifier = Modifier.testTag("verbatim-value"))
                }
                if (copyable) IconButton(onClick = {
                    clip.setText(AnnotatedString(text))
                    com.past9.phoneaos.ui.AppNotice.say(ctx.getString(com.past9.phoneaos.R.string.chat_copied))
                }, modifier = Modifier.testTag("verbatim-copy")) {
                    Icon(Icons.Rounded.ContentCopy, ctx.getString(com.past9.phoneaos.R.string.chat_copy), Modifier.heightIn(min = 18.dp), tint = cs.primary)
                }
            }
        }
    }
}
