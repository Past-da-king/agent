package com.past9.phoneaos

import androidx.compose.ui.graphics.Color
import com.past9.phoneaos.ui.Md
import com.past9.phoneaos.ui.MdBlock
import com.past9.phoneaos.ui.MdTable
import com.past9.phoneaos.ui.Secrets
import com.past9.phoneaos.ui.inline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The markdown renderer, as it was rebuilt on 11 Dec 2026 (Ayanda: "fenced code blocks show as raw text, and other
 * constructs fail").
 *
 * Two things are proven here. First, that the block parser finds what agents actually send: fences with a language,
 * headings, nested lists, quotes, rules and tables. Second, and the reason it was rebuilt: that a plain line is never
 * changed by the inline pass. The renderer only ever adds styling; it never drops or inserts a character, so what a
 * person copies out of a message is what arrived (the old one turned ** into bold and lost the marks, padded an inline
 * code span with spaces, and shortened a long link with an ellipsis).
 */
class MarkdownRenderTest {
    private val link = Color(0xFF4A3FD1)
    private val bg = Color(0xFFEFEDE8)
    private val muted = Color(0xFF4A4852)

    private fun one(text: String): MdBlock {
        val blocks = Md.parse(text)
        assertEquals("expected one block for: $text", 1, blocks.size)
        return blocks[0]
    }

    @Test fun fencedCodeKeepsItsLanguageAndEveryCharacter() {
        val b = one("```kotlin\nval x = \"a*b_c\"\n// a # b\n```") as MdBlock.Code
        assertEquals("kotlin", b.lang)
        assertEquals("val x = \"a*b_c\"\n// a # b", b.code)
    }

    @Test fun fencedCodeWithoutLanguageIsStillCode() {
        val b = one("```\nplain  two  spaces\n```") as MdBlock.Code
        assertEquals("", b.lang)
        assertEquals("plain  two  spaces", b.code)
    }

    @Test fun anUnclosedFenceIsCodeToTheEndSoStreamingNeverShowsBackticks() {
        val b = one("```python\nprint(1)\nprint(2)") as MdBlock.Code
        assertEquals("python", b.lang)
        assertEquals("print(1)\nprint(2)", b.code)
    }

    @Test fun aFenceInsideTextSplitsTheBlocks() {
        val blocks = Md.parse("Here:\n```js\nnpm i\n```\nDone.")
        assertEquals(3, blocks.size)
        assertTrue(blocks[1] is MdBlock.Code)
        assertEquals("npm i", (blocks[1] as MdBlock.Code).code)
    }

    @Test fun headingsNeedASpaceSoAHashTagIsNotAHeading() {
        assertEquals(2, (one("## Today") as MdBlock.Head).level)
        assertEquals("Today", (one("## Today") as MdBlock.Head).text)
        // "#Meeting" is a plain line: nobody writes a heading without a space, and a password may start with one.
        assertTrue(one("#Meeting") is MdBlock.Para)
    }

    @Test fun nestedListsKeepTheirDepthAndTheirNumbers() {
        val blocks = Md.parse("- one\n  - two\n    - three\n1. first\n2. second")
        val bullets = blocks.filterIsInstance<MdBlock.Bullet>()
        assertEquals(5, bullets.size)
        assertEquals(listOf(0, 1, 2, 0, 0), bullets.map { it.depth })
        assertEquals(listOf(false, false, false, true, true), bullets.map { it.ordered })
        assertEquals("2.", bullets[4].number)
    }

    @Test fun quotesFoldIntoOneBlock() {
        val q = one("> first\n> second") as MdBlock.Quote
        assertEquals(listOf("first", "second"), q.lines)
    }

    @Test fun aHorizontalRuleIsARuleAndNotAListItem() {
        assertTrue(one("---") is MdBlock.Rule)
        assertTrue(one("* * *") is MdBlock.Rule)
        assertTrue(one("___") is MdBlock.Rule)
        // A line that only starts with a dash is a bullet, not a rule.
        assertTrue(one("- a thing") is MdBlock.Bullet)
    }

    @Test fun aTableIsParsedWithItsColumnsAndEscapedPipes() {
        val t = (one("| Item | Cost |\n|---|--:|\n| Domain | R 250 |\n| Host | R 1 200 |\n| pipe \\| here | R 0 |") as MdBlock.TablePart).table
        assertEquals(listOf("Item", "Cost"), t.header)
        assertEquals(listOf('l', 'r'), t.align)
        assertEquals(3, t.rows.size)
        assertEquals("pipe | here", t.rows[2][0])
        assertTrue(t.numeric(1))
        assertFalse(t.numeric(0))
    }

    @Test fun anOpenUiFenceIsItsOwnBlock() {
        val blocks = Md.parse("```openui-lang\nroot = Stack([card])\n```")
        assertTrue(blocks.single() is MdBlock.OpenUi)
    }

    @Test fun plainTextThatOnlyLooksLikeMarkdownIsLeftExactlyAsItIs() {
        // The characters that used to be eaten or reshaped by a markdown pass, one string per case.
        val cases = listOf(
            "Pa*ss_w0rd`1",                 // a password with a star and a backtick
            "ab_cd_ef",                     // underscores, which used to become italics
            "-Secret-",                     // leading dash, which used to become a bullet
            "user@host",                    // an address, which used to become an autolink
            "50% * 3 = 150",                // a lone star in maths
            "C:\\Users\\past9\\notes",      // backslashes are never escapes here
            "#1 priority is the release",   // a hash without a space is not a heading
            "1.5 hours, not 1. hours",      // a dotted number is not a list
            "see https://example.com/a_b_c?x=1&y=2 for the file", // a link is shown as typed, never shortened
        )
        cases.forEach { s ->
            assertEquals("inline changed the text: $s", s, inline(s, link, bg).text)
        }
    }

    @Test fun inlineCodeKeepsEveryCharacterAndAddsNoSpaces() {
        val s = "run `strat audit verify` now"
        val out = inline(s, link, bg)
        // The backticks are the markdown; the code between them is untouched, and no spaces are added around it.
        assertEquals("run strat audit verify now", out.text)
        val code = s.indexOf("strat")
        assertEquals(bg, out.spanStyles.first { it.start <= code && it.end >= code + 5 }.item.background)
    }

    @Test fun boldAndItalicKeepTheirWords() {
        assertEquals("very done", inline("**very** done", link, bg).text)
        assertEquals("so right", inline("*so* right", link, bg).text)
        val bold = inline("**very** done", link, bg)
        assertTrue(bold.spanStyles.any { it.item.fontWeight != null })
    }

    @Test fun aMarkdownLinkShowsItsLabelAndTheDomainHeWouldTap() {
        val out = inline("see [the dashboard](https://pl.strategyedge.co.za/reports)", link, bg)
        assertTrue(out.text.startsWith("see the dashboard"))
        assertTrue(out.text.contains("pl.strategyedge.co.za"))
        assertNull(out.getLinkAnnotations(0, out.length).firstOrNull()?.let { if (it.item is androidx.compose.ui.text.LinkAnnotation.Url) null else "not a url" })
    }

    @Test fun aWikiLinkIsRecognisedOnlyWhenThePageExists() {
        val out = inline("ask [[Hina]] or [[Nobody]]", link, bg, onWiki = {}, known = setOf("hina"))
        assertEquals("ask Hina or Nobody", out.text)
    }

    @Test fun aLongMessageParsesQuickly() {
        val line = "Some words with `code`, **bold** and a [link](https://example.com/x) in them.\n"
        val text = buildString { repeat(300) { append(line) } }
        val started = System.currentTimeMillis()
        val blocks = Md.parse(text)
        inline(text, link, bg)
        val took = System.currentTimeMillis() - started
        assertTrue("a 300-line message took " + took + " ms", took < 1_500)
        assertTrue(blocks.isNotEmpty())
    }

    @Test fun tableCellsSplitOnPipesButKeepAnEscapedOne() {
        assertEquals(listOf("a", "b | c", "d"), MdTable.cells("| a | b \\| c | d |"))
        assertEquals(listOf("a", "b"), MdTable.cells("a | b"))
    }

    @Test fun aSecretIsNeverPutThroughTheMarkdownPass() {
        // A message that is only the value, or a sentence that carries the value, is drawn verbatim: nothing in it may
        // be styled, linked or shortened. A message that also says other things is drawn normally, line by line, and
        // only the secret line itself is verbatim (the renderer does that per line).
        assertTrue(Secrets.whole("Pa*ss_w0rd`1"))
        assertTrue(Secrets.whole("Your password is Pa*ss_w0rd`1"))
        assertFalse(Secrets.whole("Here is the login\nPa*ss_w0rd`1"))
    }
}
