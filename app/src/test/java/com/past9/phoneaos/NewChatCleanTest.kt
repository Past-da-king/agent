package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Mentions
import com.past9.phoneaos.remote.RemoteRows
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * New chat opens clean, whatever the two clocks say (8 Dec 2026). The phone's table holds rows on the computer's clock
 * (mirrored) and rows on its own (notices, received files, his message still on its way). The divider is on the
 * computer's clock, so comparing a phone-written row against it deleted his new message when the phone ran behind and
 * kept old rows when it ran ahead.
 */
class NewChatCleanTest {
    private val divider = 1_000_000L
    private fun mirrored(at: Long, kind: String = "agent", meta: JSONObject = JSONObject()) = ChatItem(id = at, kind = kind, text = "t", meta = meta.put("rid", "r$at").toString(), createdAt = at)
    private fun local(at: Long, kind: String = "notice", meta: JSONObject = JSONObject()) = ChatItem(id = at, kind = kind, text = "t", meta = meta.toString(), createdAt = at)

    @Test fun theComputersRowsAreJudgedOnTheComputersClock() {
        assertTrue(RemoteRows.closedByNewChat(mirrored(divider - 1), divider, seenAt = 0L))
        assertFalse(RemoteRows.closedByNewChat(mirrored(divider + 1), divider, seenAt = Long.MAX_VALUE))
    }

    @Test fun aPhoneBehindTheComputerNoLongerDeletesHisNewMessage() {
        // The phone's clock is 35 minutes slow: the divider says 1_000_000, the phone saw it at its own 100_000.
        val seenAt = 100_000L
        val sentAfter = local(seenAt + 5, "user", JSONObject().put("pending", true).put("rid", "send-1"))
        assertFalse("his message in the new chat stays", RemoteRows.closedByNewChat(sentAfter, divider, seenAt))
        assertTrue("a notice from before the clear goes", RemoteRows.closedByNewChat(local(seenAt - 5), divider, seenAt))
    }

    @Test fun aPhoneAheadOfTheComputerNoLongerKeepsTheOldChat() {
        // The phone's clock is fast: its old rows are "newer" than the computer's divider, and used to survive it.
        val seenAt = divider + 3_600_000L
        val oldFile = local(divider + 60_000, "activity", JSONObject().put("file", "/x.pdf").put("keepLocal", true))
        assertTrue(RemoteRows.closedByNewChat(oldFile, divider, seenAt))
    }

    @Test fun aCardStillWaitingAndTheDividerItselfStay() {
        assertFalse(RemoteRows.closedByNewChat(mirrored(divider - 10, "question", JSONObject().put("options", org.json.JSONArray().put("A"))), divider, divider))
        assertTrue("an answered card is the old chat", RemoteRows.closedByNewChat(mirrored(divider - 10, "question", JSONObject().put("answer", "A")), divider, divider))
        assertFalse(RemoteRows.closedByNewChat(mirrored(divider, "notice", JSONObject().put("divider", true)), divider, divider + 1))
    }

    @Test fun aProjectChatReadThatLandsAfterItsNewChatDoesNotBringTheOldChatBack() {
        fun row(id: String, at: Long, divider: Boolean = false) = JSONObject().put("id", id).put("createdAt", at).put("kind", if (divider) "notice" else "user").put("text", id)
            .put("meta", JSONObject().put("chat", "pc1").apply { if (divider) put("divider", true) }.toString())
        // A read that started before New chat lands after the screen was emptied...
        val stale = listOf(row("old1", 100), row("old2", 200))
        // ...and the read New chat asked for brings the divider and what came after.
        val fresh = listOf(row("d", 300, divider = true), row("new", 400))
        val shown = RemoteRows.openIn(Mentions.merge(RemoteRows.openIn(Mentions.merge(emptyList(), stale), "pc1"), fresh), "pc1").map { it.optString("id") }
        assertEquals(listOf("d", "new"), shown)
    }
}
