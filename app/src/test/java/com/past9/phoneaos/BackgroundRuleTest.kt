package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Background
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Background rows (Ayanda, 5 Dec 2026): what the main agent receives from its own project chats, helpers, routines,
 * desks and workers is not drawn in his chat, though it stays in the data and in the agent's context. Who sent a row is
 * read (visibility, then the sender the computer marks, then an old row's anchored envelope), never guessed from words.
 */
class BackgroundRuleTest {
    private var nextId = 1L
    private fun row(kind: String, text: String, meta: String = "{}") = ChatItem(id = nextId++, kind = kind, text = text, meta = meta.toString())

    private fun via(from: String, name: String = "Source", chat: String = "main") =
        JSONObject().put("via", JSONObject().put("from", from).put("name", name).put("chat", chat)).toString()

    @Test
    fun aRowThatSaysItIsBackgroundIsHidden() {
        assertTrue(Background.of("user", "The PDF is rebuilt.", """{"visibility":"background"}"""))
        assertTrue(Background.of("user", "anything at all", "{}", JSONObject().put("visibility", "background")))
    }

    @Test
    fun aRowFromAProjectHelperRoutineDeskWorkerOrTheMainAgentIsHidden() {
        // All of these arrive as his own kind of row: the sender decides, not the kind.
        for (from in listOf("project", "helper", "routine", "desk", "worker", "main")) {
            assertTrue(from, Background.of("user", "the fix is in and the checks pass", via(from)))
            assertTrue(from, Background.of("agent", "Done: three bids checked.", via(from)))
        }
        // meta.from is read as well as meta.via.from.
        assertTrue(Background.of("user", "quiet update", JSONObject().put("from", "helper").toString()))
    }

    @Test
    fun aCallDeviceOrUnsignedRowStaysVisible() {
        for (from in listOf("call", "device")) assertFalse(from, Background.of("user", "the call ended", via(from)))
        // 8 Dec 2026, as on the desktop: the app telling the agent something is for the agent.
        assertTrue(Background.of("user", "The phone answered: done.", via("system")))
        assertFalse(Background.of("user", "anything with no sender at all", "{}"))
    }

    @Test
    fun aLegacyEnvelopeIsHiddenEvenWithNoSender() {
        for (text in listOf(
            "[From project Agent Desktop App, chat \"main\"] the build is green",
            "[Helper #h1 \"Phone player\" finished] the fix is in",
            "[Helpers finished: all 3 ended] combined answer",
            "[From Hina, the main agent] on it",
        )) assertTrue(text, Background.of("user", text, "{}"))
    }

    @Test
    fun aReplyMarkedBackgroundByAComputerIsStillDrawn() {
        // 7 Dec 2026: his answers were written, marked background because a project note arrived in the same turn, and
        // folded away. He saw tool steps and no answers. A reply (no sender named) is always the conversation.
        assertFalse(Background.of("agent", "Both of your questions got answers.", """{"visibility":"background","replyTo":"7"}"""))
        assertFalse(Background.of("agent", "The two agents are running for real now.", "{}"))
        // What the agent RECEIVES still folds, whether it arrives as his own kind of row or as an agent row with a sender.
        assertTrue(Background.of("agent", "From project LondaCorp [finished] deployed", via("project")))
    }

    @Test
    fun wordsThatMerelyMentionTheMachineryAreNeverHidden() {
        // The exact false positive that ruled out testing the text: a real reply that begins like an envelope but is not one.
        for (text in listOf(
            "From the routine list I pulled earlier, only two ran today",
            "From the helper notes I kept, the divider is fine",
            "I saw [Helper #h1 finished] today, good work",
            "How did the LondaCorp demo go?",
        )) assertFalse(text, Background.of("agent", text, "{}"))
    }

    @Test
    fun hisOwnTypedMessageIsAlwaysShown() {
        val mine = row("user", "Send the invoice to Mnambithi", """{"own":true}""")
        assertFalse(Background.of(mine.kind, mine.text, mine.meta))
        assertTrue(Background.hidden(listOf(mine)).isEmpty())
        // Even a message he typed that starts like an envelope, when the computer marks it as his.
        assertFalse(Background.of("user", "[From project X] my own note", """{"own":true,"visibility":"foreground"}"""))
    }

    @Test
    fun onlyTheInboundAgentToAgentRowHidesAndTheAgentsOwnReplyStays() {
        // The desktop's rule: the agent's replies are foreground; only what arrived from its own machinery folds away.
        val fromHelper = row("user", "The playback fix is in.", via("helper", "Phone player"))
        val reply = row("agent", "The playback fix is in and the tests pass.", JSONObject().put("replyTo", fromHelper.id).toString())
        val hisNextQuestion = row("user", "Now do the divider", """{"own":true}""")
        val answerToHim = row("agent", "On it.", JSONObject().put("replyTo", hisNextQuestion.id).toString())
        assertEquals(setOf(fromHelper.id), Background.hidden(listOf(fromHelper, reply, hisNextQuestion, answerToHim)))
    }

    @Test
    fun aHelpersStepRowsAreLeftToTheRuleThatAlreadyHidesThem() {
        // group() already keeps these out of the thread; folding them here as well would hide them twice.
        assertFalse(Background.of("helper", "Searched FlySafair", via("helper", "Helper 1")))
        assertFalse(Background.of("activity", "Clicked Search flights", via("helper", "Helper 1")))
    }

    @Test
    fun theStoredMetaVisibilityIsTheTruthAndTheEnvelopeOutranksTheSender() {
        // meta.visibility wins over everything else, both ways.
        assertTrue(Background.of("user", "plain words", """{"visibility":"background","via":{"from":"call","name":"C"}}"""))
        assertFalse(Background.of("user", "[From project X] hi", """{"visibility":"foreground","via":{"from":"project","name":"X"}}"""))
        // An envelope is read before the sender the row marks.
        assertTrue(Background.of("user", "[Helper #h1 finished] x", via("call", "A call")))
        // The older flat meta.from is read after meta.via.from.
        assertTrue(Background.of("user", "quiet update", JSONObject().put("from", "helper").toString()))
        assertEquals("project", Background.senderOf("""{"via":{"from":"project","name":"X"},"from":"helper"}"""))
    }

    @Test
    fun theFieldToleratesOlderNodesAndJunk() {
        assertEquals("", Background.stated("{}"))
        // Meta that is not JSON at all must not throw.
        assertFalse(Background.of("user", "hello", "not json"))
        assertTrue(Background.of("user", "[From project X] hi", "not json"))
        // An explicit foreground wins over a sender and over an envelope: the desktop decided.
        assertFalse(Background.of("user", "[From project X] hi", """{"visibility":"foreground","via":{"from":"project","name":"X"}}"""))
        // Something else entirely in the field is not a decision: the sender still decides.
        assertTrue(Background.of("user", "hi", """{"visibility":"whatever","via":{"from":"helper","name":"H"}}"""))
    }

    @Test
    fun aCardWaitingOnHimIsNeverFolded() {
        assertFalse(Background.of("question", "Which card should I charge?", via("helper", "Billing")))
        assertFalse(Background.of("approval", "APPROVAL|Send it|to Mnambithi", via("main", "Hina")))
        // Unless the computer says so explicitly.
        assertTrue(Background.of("question", "which card?", """{"visibility":"background"}"""))
    }

    @Test
    fun aProjectsAnswerToAMentionStaysVisible() {
        val meta = JSONObject().put("mentionReply", JSONObject().put("chat", "c1").put("name", "LondaCorp"))
            .put("via", JSONObject().put("from", "project").put("name", "LondaCorp").put("chat", "c1")).toString()
        assertFalse(Background.of("user", "Two blockers left.", meta))
    }

    @Test
    fun theComputerRowsAreFilteredByTheirOwnIds() {
        val rows = listOf(
            JSONObject().put("id", "a").put("kind", "user").put("text", "done").put("meta", """{"via":{"from":"project","name":"X","chat":"main"}}"""),
            JSONObject().put("id", "b").put("kind", "agent").put("text", "Here is the answer.").put("meta", """{"replyTo":"a"}"""),
            JSONObject().put("id", "c").put("kind", "user").put("text", "my own words").put("meta", "{}"),
        )
        assertEquals(setOf("a"), Background.hiddenRows(rows))
    }
}
