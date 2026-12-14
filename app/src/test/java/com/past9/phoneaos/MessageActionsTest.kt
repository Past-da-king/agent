package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.ReplyTarget
import com.past9.phoneaos.ui.screens.quotedFor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix 3: copy a message, swipe a message to reply, and reply quoting a selection.
 *
 * The quoting rule is what makes a reply read like a reply on WhatsApp: what he answered is shown above his words
 * (and above the agent's answer), it stays on the row after a restart, and it is kept even when the message it quotes
 * has scrolled out of the loaded history. This proves that rule and the row stamping without a phone.
 */
class MessageActionsTest {
    private val now = 1_700_000_000_000L

    private fun row(id: Long, kind: String, text: String, meta: JSONObject = JSONObject()) =
        ChatItem(id = id, kind = kind, text = text, meta = meta.toString(), createdAt = now + id)

    @Test fun aReplyHeSwipedCarriesWhatItAnswers() {
        val target = row(4, "agent", "The release is ready to install.")
        ReplyTarget.to(target.id, target.text, whole = target.text)
        val t = ReplyTarget.current.value
        assertNotNull(t)
        assertEquals(4L, t!!.id)
        assertEquals("The release is ready to install.", t.preview)
        val meta = ReplyTarget.meta(t)
        assertEquals(4L, meta.getLong("replyTo"))
        assertEquals("The release is ready to install.", meta.getString("quote"))
        ReplyTarget.clear()
        assertNull(ReplyTarget.current.value)
    }

    @Test fun onlyThePickedPieceIsQuotedWhenHeSelectedText() {
        ReplyTarget.to(9, "  the middle bit  ", selected = true, whole = "release the middle bit now")
        val t = ReplyTarget.current.value!!
        assertEquals("the middle bit", t.preview)
        assertTrue(t.selected)
        assertEquals("release the middle bit now", t.whole)
        ReplyTarget.clear()
    }

    @Test fun anEmptySelectionDoesNotStartAReply() {
        ReplyTarget.clear()
        ReplyTarget.to(3, "   ")
        assertNull(ReplyTarget.current.value)
    }

    @Test fun theQuoteIsWrittenOntoHisOwnRowOnce() {
        val t = ReplyTarget.Target(id = 12, preview = "quoted words")
        val sent = row(20, "user", "Yes, do that")
        val stamped = ReplyTarget.stampRow(sent, t, "Yes, do that")
        assertNotNull(stamped)
        val meta = JSONObject(stamped!!.meta)
        assertEquals(12L, meta.getLong("replyTo"))
        assertEquals("quoted words", meta.getString("quote"))
        // Never twice: a row that already carries a quote is left alone.
        assertNull(ReplyTarget.stampRow(stamped, t, "Yes, do that"))
        // Never another send, and never the agent's own row.
        assertNull(ReplyTarget.stampRow(sent, t, "something else"))
        assertNull(ReplyTarget.stampRow(row(21, "agent", "Yes, do that"), t, "Yes, do that"))
    }

    @Test fun hisReplyShowsTheQuoteEvenWhenTheMessageIsNoLongerLoaded() {
        val his = row(30, "user", "Yes, do that", JSONObject().put("replyTo", 12).put("quote", "quoted words"))
        val quote = quotedFor(his, listOf(his), mapOf(his.id to his))
        assertNotNull(quote)
        assertEquals("quoted words", quote!!.text)
    }

    @Test fun aReplyToAMessageStillOnScreenUsesThatMessage() {
        val agent = row(12, "agent", "The release is ready.")
        val his = row(30, "user", "Install it", JSONObject().put("replyTo", 12))
        val items = listOf(agent, his)
        val quote = quotedFor(his, items, items.associateBy { it.id })
        assertEquals("The release is ready.", quote!!.text)
        assertEquals("agent", quote.kind)
    }

    @Test fun theAgentsAnswerStillQuotesHimAsBefore() {
        val his = row(10, "user", "how is the build")
        val later = row(11, "user", "and the release")
        val answer = row(12, "agent", "Green, and ready.", JSONObject().put("replyTo", 10))
        val items = listOf(his, later, answer)
        val quote = quotedFor(answer, items, items.associateBy { it.id })
        assertEquals(10L, quote!!.id)
    }

    @Test fun aRowWithNoQuoteResolvesToNothing() {
        val plain = row(40, "agent", "nothing quoted here")
        assertNull(quotedFor(plain, listOf(plain), mapOf(40L to plain)))
    }
}
