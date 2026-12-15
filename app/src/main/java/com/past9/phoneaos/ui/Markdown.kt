package com.past9.phoneaos.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import com.past9.phoneaos.ui.theme.DomainNote
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

/**
 * The app's markdown, drawn by hand so it fits a phone and never lies about what was said.
 *
 * Rebuilt 11 Dec 2026 (Ayanda: "markdown does not render properly: fenced code blocks show as raw text, and other
 * constructs fail"). What it draws now: fenced code blocks with their language and a Copy button, inline code,
 * headings, bold and italic, nested ordered and unordered lists, block quotes, links (tap to open, the domain shown),
 * horizontal rules and tables that scroll sideways at 390. Everything that is not deliberate markdown is left exactly
 * as it arrived, and anything that looks like a secret (a password, a token, a key) is drawn verbatim instead
 * ([Secrets]): no styling, no autolinking, no trimming, no ellipsis. The parse is remembered per message, so a long
 * one costs nothing while he scrolls and a stream that grows re-parses once per change.
 */
@Composable
fun Markdown(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, color: Color = MaterialTheme.colorScheme.onSurface,
             onWikiLink: ((String) -> Unit)? = null, knownPages: Set<String> = emptySet()) {
    if (VaultRef.contains(text)) {
        VaultContent { MarkdownBody(text, modifier, style, color, onWikiLink, knownPages) }
    } else if (Secrets.whole(text)) {
        Verbatim(text.trimEnd('\n'), modifier, color, style.copy(fontFamily = FontFamily.Monospace))
    } else MarkdownBody(text, modifier, style, color, onWikiLink, knownPages)
}

@Composable
private fun MarkdownBody(text: String, modifier: Modifier, style: TextStyle, color: Color,
                         onWikiLink: ((String) -> Unit)?, knownPages: Set<String>) {
    val blocks = remember(text) { Md.parse(text) }
    val known = remember(knownPages) { knownPages.map { it.lowercase() }.toSet() }
    if (blocks.size == 1 && blocks[0] is MdBlock.Para) {
        Prose((blocks[0] as MdBlock.Para).text, modifier, style, color, onWikiLink, knownPages)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Para -> Prose(b.text, Modifier, style, color, onWikiLink, knownPages)
                is MdBlock.Head -> InlineText(b.text, onWikiLink, known,
                    style = when (b.level) {
                        1 -> style.scaled(1.3f, 1.22f).copy(fontWeight = FontWeight.Bold)
                        2 -> style.scaled(1.16f, 1.1f).copy(fontWeight = FontWeight.Bold)
                        else -> style.copy(fontWeight = FontWeight.SemiBold)
                    }, color = color)
                is MdBlock.Bullet -> BulletRow(b, style, color, onWikiLink, known)
                is MdBlock.Quote -> QuoteBlock(b, style, color, onWikiLink, known)
                is MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                is MdBlock.Code -> CodeBlock(b, style)
                is MdBlock.TablePart -> TableView(b.table, style, color, onWikiLink, knownPages)
                is MdBlock.OpenUi -> com.past9.phoneaos.ui.openui.OpenUiBlock(b.source)
            }
        }
    }
}

/** Style for a block's inline text: one place, so every block reads the same. */
@Composable
private fun InlineText(s: String, onWikiLink: ((String) -> Unit)?, known: Set<String>, style: TextStyle, color: Color,
                       modifier: Modifier = Modifier, textAlign: TextAlign? = null, codeBg: Color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    val cs = MaterialTheme.colorScheme
    if (VaultRef.contains(s)) {
        VaultLine(s, modifier, style, color) { part ->
            if (Secrets.looks(part)) Text(part, style = style.copy(fontFamily = FontFamily.Monospace), color = color)
            else Text(inline(part, cs.primary, codeBg, onWikiLink, known, cs.onSurfaceVariant), style = style, color = color)
        }
    } else Text(inline(s, cs.primary, codeBg, onWikiLink, known, cs.onSurfaceVariant), modifier, style = style, color = color, textAlign = textAlign)
}

@Composable
private fun BulletRow(b: MdBlock.Bullet, style: TextStyle, color: Color, onWikiLink: ((String) -> Unit)?, known: Set<String>) {
    val start = 8 + (b.depth.coerceIn(0, 4) * 18)
    Row(Modifier.fillMaxWidth().padding(start = start.dp),
        verticalAlignment = if (VaultRef.contains(b.text)) Alignment.CenterVertically else Alignment.Top) {
        // The mark is the app's own: a dot for a bullet, the number as typed for a numbered list.
        Text(if (b.ordered) b.number else if (b.depth == 0) "•" else "◦", style = if (b.ordered) style.copy(fontWeight = FontWeight.SemiBold) else style,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(if (b.ordered) 28.dp else 18.dp).padding(start = 2.dp))
        InlineText(b.text, onWikiLink, known,
            style = style, color = color, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun QuoteBlock(b: MdBlock.Quote, style: TextStyle, color: Color, onWikiLink: ((String) -> Unit)?, known: Set<String>) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = if (b.lines.any(VaultRef::contains)) Alignment.CenterVertically else Alignment.Top) {
        Box(Modifier.width(3.dp).heightIn(min = 20.dp).background(cs.primary.copy(alpha = 0.6f), RoundedCornerShape(50)))
        Spacer(Modifier.width(10.dp))
        InlineText(b.lines.joinToString("\n"), onWikiLink, known, style = style, color = cs.onSurfaceVariant)
    }
}

/** A fenced code block: its language, one tap to Copy, monospace that scrolls sideways instead of wrapping mid-line. */
@Composable
private fun CodeBlock(b: MdBlock.Code, style: TextStyle) {
    val cs = MaterialTheme.colorScheme
    if (VaultRef.contains(b.code)) {
        Column(Modifier.fillMaxWidth()) {
            ChatCopyButton(b.code, Modifier.align(Alignment.End).testTag("code-copy"))
            b.code.lines().forEach { line ->
                VaultLine(line, Modifier, style.copy(fontFamily = FontFamily.Monospace), cs.onSurface)
            }
        }
        return
    }
    val ctx = LocalContext.current
    val label = b.lang.ifBlank { ctx.getString(com.past9.phoneaos.R.string.chat_code) }
    Surface(shape = MaterialTheme.shapes.medium, color = cs.surfaceContainerLow, border = BorderStroke(1.dp, cs.outlineVariant), modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().background(cs.surfaceContainerHigh).padding(start = 12.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label.lowercase(), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                ChatCopyButton(b.code, Modifier.testTag("code-copy"))
            }
            SelectionContainer {
                Text(b.code, Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp).testTag("code-block"),
                    style = style.copy(fontFamily = FontFamily.Monospace, fontSize = style.fontSize * 0.92f, lineHeight = style.lineHeight), color = cs.onSurface, softWrap = false)
            }
        }
    }
}

/** A heading is bigger; only scale what the style actually specifies (an unspecified line height cannot be multiplied). */
private fun TextStyle.scaled(size: Float, line: Float): TextStyle =
    copy(fontSize = if (fontSize.isSpecified) fontSize * size else fontSize, lineHeight = if (lineHeight.isSpecified) lineHeight * line else lineHeight)

/**
 * A run of plain text: one line at a time, exactly as it arrived, with images pulled out. A line that looks like a
 * secret is drawn verbatim (monospace, nothing eating its characters); every other line goes through [inline], which
 * only ever adds styling and never drops or inserts a character.
 */
@Composable
private fun Prose(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, color: Color = MaterialTheme.colorScheme.onSurface,
                  onWikiLink: ((String) -> Unit)? = null, knownPages: Set<String> = emptySet()) {
    val known = remember(knownPages) { knownPages.map { it.lowercase() }.toSet() }
    val cs = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        text.split("\n").forEach { raw ->
            val (line, images) = splitImages(raw)
            if (line.isNotBlank() || raw.isBlank()) {
                if (line.isBlank()) Spacer(Modifier.width(0.dp))
                else if (VaultRef.contains(line)) InlineText(line, onWikiLink, known, style, color)
                else if (Secrets.looks(line)) Verbatim(line, Modifier, color, style.copy(fontFamily = FontFamily.Monospace), copyable = true)
                else Text(inline(line, cs.primary, cs.surfaceContainerHigh, onWikiLink, known, cs.onSurfaceVariant), style = style, color = color, modifier = Modifier.testTag("md-line"))
            }
            if (images.isNotEmpty()) ImageStrip(images, Modifier.padding(vertical = 4.dp))
        }
    }
}

private val token = Regex("""\[\[([^\]|]+)(?:\|([^\]]*))?]]|\*\*(.+?)\*\*|`([^`\n]+)`|\[([^\]]+)\]\((https?://[^)\s]+)\)|(?<![*\w])\*(?!\s)(.+?)(?<!\s)\*(?!\w)|(https?://[^\s)]+)""")

/**
 * Inline styling. The one rule: characters are never lost, moved or added for a plain-text run. Bold and italic keep
 * their text, a code span keeps every character of the code (it used to be padded with spaces), and a bare link is
 * shown as it was typed (it used to be shortened to 38 characters with an ellipsis). Only real markdown delimiters
 * (a matched **, a matched backtick pair, [label](url)) are turned into styling.
 */
fun inline(s: String, linkColor: Color, codeBg: Color, onWiki: ((String) -> Unit)? = null, known: Set<String> = emptySet(),
           muted: Color = linkColor, onLinkTap: ((String) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    var i = 0
    val linkStyle = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
    token.findAll(s).forEach { m ->
        append(s.substring(i, m.range.first))
        val g0 = m.groupValues
        // Shift so the original group numbers below stay as they were before wiki links existed.
        val g = listOf(g0[0]) + g0.drop(3)
        when {
            g0[1].isNotEmpty() -> {
                val target = g0[1].trim(); val label = g0[2].ifBlank { target }
                val exists = target.lowercase() in known
                if (onWiki == null) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(label) }
                else withLink(LinkAnnotation.Clickable("wiki:$target", TextLinkStyles(SpanStyle(color = if (exists) linkColor else muted, fontWeight = FontWeight.SemiBold,
                    textDecoration = if (exists) null else TextDecoration.Underline))) { onWiki(target) }) { append(label) }
            }
            g[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(g[1]) }
            // Inline code: every character of it, and a background drawn behind the text (no spaces added to make room).
            g[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(g[2]) }
            g[3].isNotEmpty() -> {
                // [label](url): the label, and the domain after it so he knows where the tap goes.
                withLink(LinkAnnotation.Url(g[4], linkStyle)) { append(g[3]) }
                val host = g[4].substringAfter("://").substringBefore('/')
                if (!g[3].contains(host)) withStyle(SpanStyle(color = muted, fontSize = DomainNote.fontSize)) { append(" (" + host + ")") }
            }
            g[5].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[5]) }
            g[6].isNotEmpty() -> withLink(LinkAnnotation.Url(g[6], linkStyle)) { append(g[6]) }
        }
        i = m.range.last + 1
    }
    append(s.substring(i))
}

/** One block of a message. */
sealed interface MdBlock {
    data class Para(val text: String) : MdBlock
    data class Head(val level: Int, val text: String) : MdBlock
    data class Bullet(val depth: Int, val ordered: Boolean, val number: String, val text: String) : MdBlock
    data class Quote(val lines: List<String>) : MdBlock
    data object Rule : MdBlock
    /** A fenced code block: the language on its fence (may be empty) and the code exactly as it was written. */
    data class Code(val lang: String, val code: String) : MdBlock
    data class TablePart(val table: MdTable) : MdBlock
    /** A generated UI: an ```openui-lang fence (OpenUI Lang 1.0), drawn natively. Unclosed while it streams. */
    data class OpenUi(val source: String) : MdBlock
}

/**
 * A part of a message, as the openui cards and the old renderer split it: prose, a table, or a generated UI. Kept so
 * every caller that already splits a message that way keeps working; [Md.parse] is what the renderer uses now.
 */
sealed interface MdPart {
    data class Prose(val text: String) : MdPart
    data class Table(val table: MdTable) : MdPart
    data class OpenUi(val source: String) : MdPart
}

/** A GitHub-style markdown table: header, column alignments, rows (padded to the header's width). */
data class MdTable(val header: List<String>, val align: List<Char>, val rows: List<List<String>>) {
    /** Numbers line up on the right unless the table says otherwise. */
    fun numeric(col: Int): Boolean {
        val cells = rows.map { it.getOrElse(col) { "" }.replace("*", "").trim() }.filter { it.isNotEmpty() }
        return cells.isNotEmpty() && cells.all { numberish.matches(it) }
    }

    companion object {
        private val sep = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$""")
        private val numberish = Regex("""^[~≈+\-]?\s?(R|\$|€|£|USD|ZAR)?\s?[\d][\d,. ]*(%|k|m|bn|x)?$""", RegexOption.IGNORE_CASE)

        private val fenceLine = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*(.*)$")

        /**
         * Split a message into prose runs, tables and ```openui-lang fences. A fence that has not closed yet (still
         * streaming) runs to the end of what arrived, so a half-drawn card never shows its backticks as text.
         */
        fun split(text: String): List<MdPart> {
            val out = mutableListOf<MdPart>()
            val buf = StringBuilder()
            fun flush() { val t = buf.toString().trim('\n'); buf.clear(); if (t.isNotBlank()) out += MdPart.Prose(t) }
            val lines = text.replace("\r\n", "\n").split("\n")
            var i = 0
            while (i < lines.size) {
                val l = lines[i]
                val f = fenceLine.find(l)
                if (f != null) {
                    val mark = f.groupValues[1]
                    flush()
                    val body = mutableListOf<String>(); var j = i + 1
                    while (j < lines.size && !lines[j].trimStart().startsWith(mark.take(3))) { body += lines[j]; j++ }
                    out += MdPart.OpenUi(body.joinToString("\n"))
                    i = if (j < lines.size) j + 1 else j
                    continue
                }
                if (l.contains('|') && i + 1 < lines.size && sep.matches(lines[i + 1]) && lines[i + 1].contains('-')) {
                    flush()
                    val header = cells(l)
                    val align = cells(lines[i + 1]).map { c -> val a = c.trim(); when { a.startsWith(":") && a.endsWith(":") -> 'c'; a.endsWith(":") -> 'r'; else -> 'l' } }
                    var j = i + 2; val rows = mutableListOf<List<String>>()
                    while (j < lines.size && lines[j].contains('|') && lines[j].isNotBlank()) {
                        val r = cells(lines[j]); rows += (r + List((header.size - r.size).coerceAtLeast(0)) { "" }).take(header.size); j++
                    }
                    out += MdPart.Table(MdTable(header, (align + List(header.size) { 'l' }).take(header.size), rows))
                    i = j
                    continue
                }
                buf.append(l).append('\n')
                i++
            }
            flush()
            return out
        }

        /** Cells of one row: outer pipes dropped, `\|` kept as a literal pipe. */
        fun cells(line: String): List<String> {
            var t = line.trim()
            if (t.startsWith("|")) t = t.drop(1)
            if (t.endsWith("|") && !t.endsWith("\\|")) t = t.dropLast(1)
            val out = mutableListOf<String>(); val cur = StringBuilder(); var i = 0
            while (i < t.length) {
                val c = t[i]
                if (c == '\\' && i + 1 < t.length && t[i + 1] == '|') { cur.append('|'); i += 2; continue }
                if (c == '|') { out += cur.toString().trim(); cur.clear() } else cur.append(c)
                i++
            }
            out += cur.toString().trim()
            return out
        }
    }
}

/**
 * The block parser. One pass, line by line, no regex over the whole message, so a long reply is cheap and a stream that
 * grows re-parses once per change. It never rewrites the text: a line it does not recognise is a plain line, so text
 * that only looks like markdown (a `*` in a password, a lone `#`, an email address) is left alone.
 */
object Md {
    private val fence = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*(.*)$")
    private val heading = Regex("^\\s{0,3}(#{1,6})\\s+(.+)$")
    private val rule = Regex("^\\s{0,3}([-*_])\\s*(\\1\\s*){2,}$")
    private val bullet = Regex("^(\\s*)([-*+•]|\\d{1,9}[.)])\\s+(.*)$")
    private val quote = Regex("^\\s{0,3}>\\s?(.*)$")
    private val separator = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$""")

    /** Preserve message Markdown while replacing each OpenUI program with the card's text. */
    fun clipboardText(text: String): String {
        val lines = text.split("\n")
        val output = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val opening = fence.matchEntire(lines[i].removeSuffix("\r"))
            if (opening == null) {
                output += lines[i++]
                continue
            }
            val (marker, lang) = opening.destructured
            var j = i + 1
            while (j < lines.size) {
                val line = lines[j]
                val trimmed = line.trimStart(' ')
                if (line.length - trimmed.length <= 3 && trimmed.startsWith(marker) &&
                    trimmed.drop(marker.length).trimEnd(' ', '\t', '\r').all { it == marker.first() }
                ) break
                j++
            }
            if (lang.startsWith("openui", ignoreCase = true)) {
                val source = lines.subList(i + 1, j).joinToString("\n")
                val card = com.past9.phoneaos.ui.openui.OpenUiLang.clipboardText(source)
                if (card.isNotEmpty()) output += card
            } else {
                output += lines.subList(i, (j + 1).coerceAtMost(lines.size))
            }
            i = j + 1
        }
        return output.joinToString("\n")
    }

    fun parse(text: String): List<MdBlock> {
        val lines = text.replace("\r\n", "\n").split("\n")
        val out = mutableListOf<MdBlock>()
        val para = mutableListOf<String>()
        fun flush() { if (para.isNotEmpty()) { out += MdBlock.Para(para.joinToString("\n")); para.clear() } }
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            val t = l.trimStart()
            // A fenced block: ``` or ~~~ with an optional language. Unclosed (still streaming) reads to the end.
            val f = fence.find(l)
            if (f != null) {
                val marker = f.groupValues[1]
                val lang = f.groupValues[2].trim()
                flush()
                if (VaultRef.contains(lang)) {
                    out += MdBlock.Para(l); i++
                } else if (lang.startsWith("openui", true)) {
                    val body = mutableListOf<String>(); var j = i + 1
                    while (j < lines.size && !lines[j].trimStart().startsWith(marker.take(3))) { body += lines[j]; j++ }
                    out += MdBlock.OpenUi(body.joinToString("\n")); i = if (j < lines.size) j + 1 else j
                } else {
                    val body = mutableListOf<String>(); var j = i + 1
                    while (j < lines.size && !lines[j].trimStart().startsWith(marker.take(3))) { body += lines[j]; j++ }
                    out += MdBlock.Code(lang.substringBefore(' '), body.joinToString("\n")); i = if (j < lines.size) j + 1 else j
                }
                continue
            }
            // A table: a row with pipes, then a --- separator row with pipes.
            if (l.contains('|') && i + 1 < lines.size && separator.matches(lines[i + 1]) && lines[i + 1].contains('-')) {
                flush()
                val header = MdTable.cells(l)
                val align = MdTable.cells(lines[i + 1]).map { c -> val a = c.trim(); when { a.startsWith(":") && a.endsWith(":") -> 'c'; a.endsWith(":") -> 'r'; else -> 'l' } }
                var j = i + 2; val rows = mutableListOf<List<String>>()
                while (j < lines.size && lines[j].contains('|') && lines[j].isNotBlank()) {
                    val r = MdTable.cells(lines[j]); rows += (r + List((header.size - r.size).coerceAtLeast(0)) { "" }).take(header.size); j++
                }
                out += MdBlock.TablePart(MdTable(header, (align + List(header.size) { 'l' }).take(header.size), rows)); i = j
                continue
            }
            val h = heading.find(l)
            if (h != null) { flush(); out += MdBlock.Head(h.groupValues[1].length, h.groupValues[2].trimEnd()); i++; continue }
            if (rule.matches(l)) { flush(); out += MdBlock.Rule; i++; continue }
            val b = bullet.find(l)
            if (b != null) {
                flush()
                val indent = b.groupValues[1].replace("\t", "    ").length
                val mark = b.groupValues[2]
                val ordered = mark.first().isDigit()
                out += MdBlock.Bullet((indent / 2).coerceIn(0, 4), ordered, if (ordered) mark else mark.take(1), b.groupValues[3])
                i++; continue
            }
            val q = quote.find(l)
            if (q != null) {
                flush()
                val body = mutableListOf(q.groupValues[1]); var j = i + 1
                while (j < lines.size) { val n = quote.find(lines[j]); if (n == null) break; body += n.groupValues[1]; j++ }
                out += MdBlock.Quote(body); i = j; continue
            }
            if (t.isBlank()) { flush(); i++; continue }
            para += l
            i++
        }
        flush()
        return out
    }
}

/** A table in a rounded card: bold header, soft zebra rows, numbers on the right, sideways scroll when it is wider than the phone. */
@Composable
private fun TableView(t: MdTable, style: TextStyle, color: Color, onWikiLink: ((String) -> Unit)?, knownPages: Set<String>) {
    val cs = MaterialTheme.colorScheme
    val known = remember(knownPages) { knownPages.map { it.lowercase() }.toSet() }
    val cell = MaterialTheme.typography.bodyMedium
    // Column widths from content: short columns stay tight, long ones wrap at a sensible width, so a wide table scrolls.
    val widths = remember(t) {
        t.header.indices.map { c ->
            val longest = (listOf(t.header[c]) + t.rows.map { it.getOrElse(c) { "" } }).maxOf { it.replace("**", "").length }
            (longest * 9.2f + 30f).coerceIn(72f, 230f).dp
        }
    }
    val alignOf = { c: Int -> when (t.align.getOrElse(c) { 'l' }) { 'r' -> TextAlign.End; 'c' -> TextAlign.Center; else -> if (t.numeric(c)) TextAlign.End else TextAlign.Start } }
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, border = BorderStroke(1.dp, cs.outlineVariant), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Row(Modifier.background(cs.surfaceContainerHigh)) {
                t.header.forEachIndexed { c, h ->
                    InlineText(h, onWikiLink, known, codeBg = cs.surfaceContainerHighest, style = cell.copy(fontWeight = FontWeight.SemiBold), color = color,
                        textAlign = alignOf(c), modifier = Modifier.width(widths[c]).padding(horizontal = 12.dp, vertical = 10.dp))
                }
            }
            t.rows.forEachIndexed { r, row ->
                Row(Modifier.background(if (r % 2 == 1) cs.surfaceContainer else Color.Transparent)) {
                    row.forEachIndexed { c, v ->
                        InlineText(v, onWikiLink, known, codeBg = cs.surfaceContainerHighest, style = cell, color = color,
                            textAlign = alignOf(c), modifier = Modifier.width(widths[c]).padding(horizontal = 12.dp, vertical = 9.dp))
                    }
                }
            }
        }
    }
}
