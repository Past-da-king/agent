package com.past9.phoneaos.remote

import com.past9.phoneaos.data.ChatItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** "Send to another chat": the rules (the same ones ios/Tests/.../SendToChatTests.swift holds) and what is kept on disk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SendToChatTest {
    private fun row(id: Long, kind: String, text: String, meta: String = "{}") = ChatItem(id, kind, text, RemoteRows.withRid(meta, "send-m$id"), id * 1000)
    private val projects = listOf(
        ProjectInfo("p", "Studio launch", chats = listOf("pc1", "pc2")), ProjectInfo("r", "RANDOM", chats = listOf("pcr")),
        ProjectInfo("h", "Hidden one", hidden = true, chats = listOf("pch")), ProjectInfo("n", "Empty one"),
        ProjectInfo("earlier-chats", "Earlier chats", chats = listOf("pcold")))

    @Test fun onlyHisOwnWordsCanBeSent() {
        assertTrue(SendToChat.isOwn(row(1, "user", "hi")))
        assertFalse(SendToChat.isOwn(row(1, "agent", "hi")))
        assertFalse(SendToChat.isOwn(row(1, "user", "hi", """{"via":{"from":"project","name":"X"}}""")))
        assertFalse(SendToChat.isOwn(row(1, "user", "hi", """{"via":{"from":"call"}}""")))
        assertFalse(SendToChat.isOwn(row(1, "user", "hi", """{"live":true}""")))
        assertFalse(SendToChat.isOwn(row(1, "user", "[From project X] done")))
        assertFalse(SendToChat.isOwn(row(1, "user", "hi", """{"visibility":"background"}""")))
    }

    @Test fun payloadIsWordForWordWithEveryFile() {
        val meta = """{"attachments":[{"path":"/f/a.pdf","name":"a.pdf"},{"path":"","name":"lost"},{"path":"/f/b.png","name":"b.png"}]}"""
        val p = SendToChat.payload(row(1, "user", "  Two  spaces\n\nkept ", meta))!!
        assertEquals("  Two  spaces\n\nkept ", p.text)
        assertEquals(listOf("/f/a.pdf", "/f/b.png"), p.files.map { it.optString("path") })
        assertNull(SendToChat.payload(row(1, "user", "  ")))
        assertNotNull("files alone are a message", SendToChat.payload(row(1, "user", "", meta)))
    }

    @Test fun aVoiceMessageTakesItsWordsAndRecordingOnceWrittenDown() {
        val wav = """"attachments":[{"path":"/v/take-1.wav","mime":"audio/wav"}],"voice":{"file":"take-1.wav"}"""
        val pending = row(1, "user", "live words", """{$wav,"dictation":{"id":"1","pending":true}}""")
        assertTrue(SendToChat.isWritingDown(pending)); assertNull(SendToChat.payload(pending))
        val done = SendToChat.payload(row(1, "user", "The clean words.", """{$wav,"dictation":{"id":"1","pending":false}}"""))!!
        assertEquals("The clean words.", done.text); assertEquals("/v/take-1.wav", done.files.single().optString("path"))
    }

    @Test fun theSameMessageHasOneNameBeforeAndAfterItsEcho() {
        val ids = RemoteIds()
        assertEquals("abc", SendToChat.key(Outbox.echo("abc", "hi", 1, emptyList(), emptyList(), null, ids)))
        assertEquals("abc", SendToChat.key(ChatItem(9, "user", "hi", """{"rid":"send-abc"}""", 1)))
    }

    @Test fun theListPutsTheLastUsedFirstAndLeavesOutWhatHeCannotSee() {
        assertEquals(listOf("p", "r", "n"), SendToChat.targets(projects, "Nova", "main", emptyList()).map { it.project })
        assertEquals(listOf("r", "p", "n"), SendToChat.targets(projects, "Nova", "main", listOf("r:pcr", "h:pch", "gone:pcx")).map { it.project })
        assertEquals(listOf("", "p", "n"), SendToChat.targets(projects, "Nova", "pcr", emptyList()).map { it.project })
        assertTrue(SendToChat.targets(projects, "Nova", "main", emptyList()).last().isNew)
    }

    @Test fun aChosenChatOfAProjectIsRememberedAndTheOthersStayReachable() {
        val recent = SendToChat.remember(SendTarget("p", "pc1", "Studio launch"), listOf("r:pcr", "p:pc2"))
        assertEquals(listOf("p:pc1", "r:pcr"), recent)
        val t = SendToChat.targets(projects, "Nova", "main", recent).first()
        assertEquals("pc1", t.chat); assertEquals(listOf("pc2"), t.others)
    }

    @Test fun theDirectItemFollowsTheLastUseOrHisPick() {
        assertNull(SendToChat.direct(projects, "Nova", "main", emptyList(), ""))
        assertEquals("RANDOM", SendToChat.direct(projects, "Nova", "main", listOf("h:pch", "r:pcr"), "")!!.name)
        assertEquals("Studio launch", SendToChat.direct(projects, "Nova", "main", listOf("r:pcr"), "p")!!.name)
        assertEquals("RANDOM", SendToChat.direct(projects, "Nova", "main", listOf("r:pcr"), "main")!!.name)
        assertEquals("Nova", SendToChat.direct(projects, "Nova", "pcr", listOf("p:pc1"), "main")!!.name)
    }

    @Test fun theChipSitsUnderHisNewestMessageOnceTheReplyIsIn() {
        val rows = listOf(row(1, "user", "a"), row(2, "agent", "b"), row(3, "user", "c"))
        assertNull(SendToChat.chipRow(rows, false))
        assertEquals(3L, SendToChat.chipRow(rows + row(4, "agent", "x"), false))
        assertNull(SendToChat.chipRow(rows + row(4, "agent", "x"), true))
        assertNull("an agent's note is not an answer", SendToChat.chipRow(rows + row(4, "user", "x", """{"via":{"from":"helper","name":"h"}}"""), false))
    }

    @Test fun aDoubleTapSendsOnce() {
        val c = SentCopy("1", "m", "pcr", "r", "RANDOM", 1000)
        assertFalse(SendToChat.maySend(listOf(c), "m", "pcr", 900_000))
        assertFalse(SendToChat.maySend(listOf(c.copy(state = SentCopy.State.SENT)), "m", "pcr", 2_000))
        assertTrue(SendToChat.maySend(listOf(c.copy(state = SentCopy.State.SENT)), "m", "pcr", 9_000))
        assertTrue(SendToChat.maySend(listOf(c), "m", "pc1", 1_001))
        assertTrue(SendToChat.maySend(listOf(c.copy(state = SentCopy.State.FAILED)), "m", "pcr", 1_001))
    }

    @Test fun aChatIsLookedUpAgainWhenItIsTimeToSend() {
        assertEquals(SendToChat.Place.READY, SendToChat.place("main", "", emptyList()))
        assertEquals(SendToChat.Place.READY, SendToChat.place("pch", "h", projects))
        assertEquals(SendToChat.Place.CREATE, SendToChat.place("pcnew", "n", projects))
        assertEquals(SendToChat.Place.GONE, SendToChat.place("pc9", "p", projects))
        assertEquals(SendToChat.Place.GONE, SendToChat.place("pc9", "gone", projects))
    }

    @Test fun modelNamesReadPlainly() {
        assertEquals("DeepSeek V4.1 Flash", SendToChat.modelName("opencode/deepseek-v4.1-flash"))
        assertEquals("Claude Opus 5.6", SendToChat.modelName("claude-opus-5-6"))
        assertEquals("GPT 6.1 Terra", SendToChat.modelName("gpt-6.1-terra"))
    }

    @Test fun whatIsKeptSurvivesARestartAndASentCopyKeepsNoWords() {
        val file = File.createTempFile("send", ".json").apply { delete() }
        val c = SentCopy("1", "m", "pcr", "r", "RANDOM", 5, text = "secret words", files = listOf(CopyFile(JSONObject().put("path", "/a"), "/here")), takeId = "t", voice = true, ready = true)
        SendToStore(file).update { it.copy(copies = listOf(c), recent = listOf("r:pcr"), models = mapOf("pcr" to "deepseek"), projects = projects, chip = false, pick = "r") }
        val back = SendToStore(file)
        assertEquals(SendToState(listOf(c), listOf("r:pcr"), mapOf("pcr" to "deepseek"), projects, false, "r"), back.state.value)
        back.settle("1", SentCopy.State.SENT)
        assertFalse(file.readText().contains("secret words"))
        assertEquals("RANDOM", SendToStore(file).state.value.of("m").single().name)
    }

    @Test fun twoMessagesToAProjectWithoutChatsShareItsFirstOne() {
        val picked = SendTarget("n", "pcsecond", "New", isNew = true)
        val first = SentCopy("s1", "u1", "pcfirst", "n", "New", 1000)
        assertEquals("pcfirst", SendToChat.settled(picked, listOf(first), 9_000_000).chat)
        val done = first.copy(state = SentCopy.State.SENT)
        assertEquals("pcfirst", SendToChat.settled(picked, listOf(done), 2_000).chat)
        assertEquals("a project shown without chats long after has lost that one", "pcsecond", SendToChat.settled(picked, listOf(done), 9_000_000).chat)
        assertEquals("pcthird", SendToChat.settled(SendTarget("n", "pcthird", "New"), listOf(first), 0).chat)
    }
}
