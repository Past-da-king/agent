package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.MainThread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The main chat is just him and his main agent (8 Dec 2026, Ayanda): his messages, its replies to him, cards that need
 * him and files sent to him. Background updates, a background turn's replies and steps, helper cards and helper steps
 * stay out of the thread, with no folded line left in their place (those lines had become all he saw). The rule is the
 * desktop's own (shared/sender.ts, renderer/lib/chat-rows.ts), so both screens draw the same conversation.
 */
class MainThreadTest {
    private var nextId = 1L
    private fun row(kind: String, text: String = "words", meta: JSONObject = JSONObject()) = ChatItem(id = nextId++, kind = kind, text = text, meta = meta.toString())
    private fun via(from: String) = JSONObject().put("via", JSONObject().put("from", from).put("name", "Source").put("chat", "main"))
    private fun shown(items: List<ChatItem>) = MainThread.hidden(items).let { off -> items.filter { it.id !in off }.map { it.text } }

    @Test fun theDesktopsOwnFixtureDrawsTheSameConversation() {
        // apps/desktop/test/quiet-main.test.ts, row for row.
        val items = listOf(
            row("user", "u"), row("agent", "a"), row("notice", "div", JSONObject().put("divider", true)),
            row("user", "sys", via("system")),
            row("activity", "step", JSONObject().put("tool", "lookup").put("status", "done")),
            row("activity", "file", JSONObject().put("tool", "send_file").put("status", "done").put("file", "/x/report.pdf")),
            row("question", "ask", JSONObject().put("options", JSONArray().put("Yes").put("No"))),
            row("agent", "noise"),
            row("notice", "helper-line", JSONObject().put("visibility", "background")),
            row("user", "u2"), row("activity", "step2", JSONObject().put("tool", "lookup").put("status", "done")), row("agent", "a2"),
        )
        assertEquals(listOf("u", "a", "div", "file", "ask", "u2", "step2", "a2"), shown(items))
    }

    @Test fun hisMessagesTheAgentsRepliesCardsAndFilesAreTheThread() {
        assertTrue(MainThread.shows(row("user", "where is my parcel?", JSONObject().put("own", true))))
        assertTrue(MainThread.shows(row("agent", "At the depot since Tuesday.")))
        assertTrue(MainThread.shows(row("report", "Flights compared")))
        assertTrue(MainThread.shows(row("question", "Which one?", JSONObject().put("options", JSONArray().put("A")))))
        assertTrue("an approval a helper forwarded still needs him", MainThread.shows(row("question", "APPROVAL|Pay R400|", JSONObject().put("helper", 7).put("why", "a payment"))))
        assertTrue("a file a helper sent him", MainThread.shows(row("activity", "plan.pdf", JSONObject().put("tool", "send_file").put("file", "/x/plan.pdf").put("helper", 7))))
        assertTrue("a received file's card", MainThread.shows(row("activity", "plan.pdf", JSONObject().put("file", "/x/plan.pdf").put("from", "main").put("keepLocal", true))))
        assertTrue("his turn failing is news for him", MainThread.shows(row("notice", "Couldn't reach the AI", JSONObject().put("error", true))))
        assertTrue("a row that says it is for him", MainThread.shows(row("agent", "Done.", JSONObject().put("visibility", "background").put("userFacing", true))))
    }

    @Test fun theAgentsOwnMachineryStaysOutOfTheThread() {
        for (from in listOf("project", "helper", "routine", "desk", "worker", "main", "system")) assertFalse(from, MainThread.shows(row("user", "the fix is in", via(from))))
        assertFalse("a reply to another agent", MainThread.shows(row("agent", "Noted, the build is done.", JSONObject().put("visibility", "background"))))
        assertFalse("a helper card", MainThread.shows(row("helper", "Book the table", JSONObject().put("state", "working"))))
        assertFalse("a helper's step", MainThread.shows(row("activity", "Opened the site", JSONObject().put("tool", "browser").put("helper", 7))))
        assertFalse("helpers picked up after a restart", MainThread.shows(row("notice", "2 helpers picked up", JSONObject().put("visibility", "background"))))
        assertFalse("an old envelope", MainThread.shows(row("user", "[Helper #4 \"Flights\" finished]\nCheapest is R1 200.")))
        assertFalse("an empty reply", MainThread.shows(row("agent", "  ")))
    }

    @Test fun aTurnThatAnswersAnotherAgentKeepsItsRepliesAndStepsOutButNotWhatItSendsHim() {
        val items = listOf(
            row("user", "hi"), row("agent", "Hello."),
            row("user", "[Helper #4 \"Flights\" finished]\nCheapest is R1 200."),
            row("activity", "Saved to memory", JSONObject().put("tool", "memory")),
            row("activity", "fares.pdf", JSONObject().put("tool", "send_file").put("file", "/x/fares.pdf")),
            row("question", "Book the R1 200 one?", JSONObject().put("options", JSONArray().put("Yes"))),
            row("agent", "HOLD-ish note to self"),
            row("agent", "The cheapest is R1 200: want it?", JSONObject().put("visibility", "foreground")),
        )
        assertEquals(listOf("hi", "Hello.", "fares.pdf", "Book the R1 200 one?", "The cheapest is R1 200: want it?"), shown(items))
    }

    @Test fun aBackgroundFlagHidesEvenAReplyThatQuotesHimUnlessItIsForHim() {
        // The contract (docs/main-chat-audience.md): background is hidden unless userFacing; the flag is never second-guessed.
        val his = row("user", "which agents are running?")
        val items = listOf(his, row("agent", "Noted.", JSONObject().put("replyTo", his.id.toString()).put("visibility", "background")),
            row("agent", "Two LondaCorp agents.", JSONObject().put("visibility", "background").put("userFacing", true)))
        assertEquals(listOf("which agents are running?", "Two LondaCorp agents."), shown(items))
    }

    @Test fun onlyRepliesForHimRing() {
        assertTrue(MainThread.rings("Done.", JSONObject().put("visibility", "foreground").toString(), answersHim = false))
        assertTrue(MainThread.rings("Found it.", JSONObject().put("userFacing", true).put("visibility", "background").toString(), answersHim = false))
        assertFalse(MainThread.rings("Noted.", JSONObject().put("visibility", "background").toString(), answersHim = true))
        assertTrue("an older computer's reply in his turn", MainThread.rings("Done.", "{}", answersHim = true))
        assertFalse("an older computer's reply to another agent", MainThread.rings("Noted.", "{}", answersHim = false))
    }

    @Test fun oldDoubleTextingRowsAreNeverDrawnButTheirAnswersAre() {
        assertFalse(MainThread.shows(row("branch", "what's the weather?", JSONObject().put("state", "running"))))
        assertFalse(MainThread.shows(row("activity", "Looked it up", JSONObject().put("branch", 3))))
        assertFalse(MainThread.shows(row("notice", "Stopped.", JSONObject().put("branch", 3))))
        assertTrue(MainThread.shows(row("agent", "Sunny, 24.", JSONObject().put("branch", 3).put("replyTo", 1))))
    }
}
