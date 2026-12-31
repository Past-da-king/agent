package com.past9.phoneaos.remote

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** "Send to another chat" over the real link: real RemoteSession, real loopback RPC and /v1/file, a computer that only records. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SendToSessionTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: AppDb
    private lateinit var session: RemoteSession
    private val http = MockWebServer()
    private val sent = CopyOnWriteArrayList<JSONObject>()
    private val calls = CopyOnWriteArrayList<Pair<String, JSONArray>>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private val there = mutableSetOf("/files/quote.pdf", "/files/take-1.wav")
    @Volatile private var projects = JSONArray("""[{"id":"r","name":"RANDOM","chats":["pcr"]},{"id":"n","name":"Empty one","chats":[]}]""")
    @Volatile private var staleOnce = false
    @Volatile private var badSignal = 0
    private val random = SendTarget("r", "pcr", "RANDOM")

    @Before fun setUp() = runBlocking {
        http.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath == "/v1/health") return MockResponse().setBody("""{"id":"pc","ready":true,"meshId":"mesh"}""")
                if (url.encodedPath == "/v1/file" && badSignal-- > 0) return MockResponse().setResponseCode(502)
                if (url.encodedPath == "/v1/file") return MockResponse().setResponseCode(if (url.queryParameter("path") in there) 200 else 404).setBody("bytes")
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (frame.optString("type") != "call") return
                        val method = frame.getString("method"); val args = frame.getJSONArray("args")
                        calls += method to args
                        val value: Any = when (method) {
                            "chat.sendOnce" -> args.getJSONObject(0).let { b ->
                                if (staleOnce && !b.optBoolean("fresh")) JSONObject().put("accepted", false).put("stale", true)
                                else { sent += b; JSONObject().put("accepted", true) }
                            }
                            "data.list" -> projects
                            "files.savePasted" -> JSONObject().put("path", "/files/again/" + args.getString(0)).put("name", args.getString(0))
                            "chat.state" -> JSONObject().put("running", false)
                            else -> JSONObject()
                        }
                        webSocket.send(JSONObject().put("type", "result").put("id", frame.getString("id")).put("ok", true).put("value", value).toString())
                    }
                })
            }
        }
        http.start()
        SendToStore.of(app).update { SendToState() }
        db = AppDb.inMemory(app)
        val ref = BrainRef("pc", "pc", listOf(http.url("/").toString().trimEnd('/')), "", 0)
        session = RemoteSession(app, Link("mesh", "phone", "test-pass", "pc", listOf(ref), 1), db)
        set("metered", true)
        val rpc = RpcClient(OkHttpClient(), ref.urls.first(), "test-pass", { JSONObject() }, object : RpcClient.Listener {
            override fun onOpen(rpc: RpcClient) {}
            override fun onEvent(rpc: RpcClient, name: String, payload: Any?) {}
            override fun onClosed(rpc: RpcClient, why: String, opened: Boolean, problem: LinkProblem) {}
        })
        set("rpc", rpc); set("current", Pick(ref, ref.urls.first()))
        rpc.connect()
        withTimeout(5_000) { while (!rpc.isOpen) delay(10) }
    }

    @After fun tearDown() { session.close(); sockets.forEach { runCatching { it.close(1000, null) } }; http.shutdown(); db.close() }

    private fun set(name: String, value: Any?) = RemoteSession::class.java.getDeclaredField(name).apply { isAccessible = true }.set(session, value)
    private fun row(rid: String, text: String, meta: String = "{}") = ChatItem(7, "user", text, RemoteRows.withRid(meta, rid), 1)
    private suspend fun settled(rid: String): SentCopy {
        withTimeout(8_000) { while (session.sendToStore.state.value.of(rid).singleOrNull()?.state in setOf(null, SentCopy.State.WAITING)) delay(10) }
        return session.sendToStore.state.value.of(rid).single()
    }

    @Test fun hisExactWordsGoToTheChatAndNothingLandsInTheMainChat() = runBlocking {
        assertEquals(true, session.sendCopy(row("send-m1", "Compare  three plans\n\n"), random))
        assertEquals(SentCopy.State.SENT, settled("m1").state)
        val body = sent.single()
        assertEquals("Compare  three plans\n\n", body.getString("text"))
        assertEquals("pcr", body.getString("chat"))
        assertFalse("its answer stays in that chat", body.has("replyIn"))
        assertTrue("the computer can tell it is a copy he sent, and takes the id", body.getString("sendId").matches(Regex("copy-[0-9a-f-]{36}")))
        assertEquals("no row in the main chat", 0, db.chat().all().first().size)
        assertEquals(listOf("r:pcr"), session.sendToStore.state.value.recent)
    }

    @Test fun aProjectChatsReplyRingsAtOnceAndTheMainChatsStillWaitsForItsRow() {
        assertEquals(0L, session.wakeWait("pcr"))
        assertEquals(RemoteSession.REPLY_WAKE_FALLBACK_MS, session.wakeWait("main"))
        assertEquals("an older computer names no chat", RemoteSession.REPLY_WAKE_FALLBACK_MS, session.wakeWait(""))
    }

    @Test fun aDoubleTapSendsOnce() = runBlocking {
        val taps = listOf(async(Dispatchers.IO) { session.sendCopy(row("send-m2", "once"), random) }, async(Dispatchers.IO) { session.sendCopy(row("send-m2", "once"), random) }).awaitAll()
        settled("m2")
        assertEquals(setOf(true, false), taps.toSet()); assertEquals(1, sent.size)
    }

    @Test fun aFileTheComputerHasGoesByItsPathAndNothingIsUploaded() = runBlocking {
        session.sendCopy(row("send-m3", "Check this", """{"attachments":[{"path":"/files/quote.pdf","name":"quote.pdf","mime":"application/pdf"}]}"""), random)
        settled("m3")
        assertEquals("/files/quote.pdf", sent.single().getJSONArray("attachments").getJSONObject(0).getString("path"))
        assertTrue(calls.none { it.first == "files.savePasted" })
    }

    @Test fun aFileOnlyThePhoneStillHasGoesUpAgain() = runBlocking {
        val here = File(app.filesDir, "sent-attachments/m4/0/plan.pdf").apply { parentFile!!.mkdirs(); writeText("the plan") }
        session.sendCopy(row("send-m4", "Read it", """{"attachments":[{"path":"/files/gone.pdf","name":"plan.pdf"}]}"""), random)
        assertEquals(SentCopy.State.SENT, settled("m4").state)
        assertEquals("/files/again/plan.pdf", sent.single().getJSONArray("attachments").getJSONObject(0).getString("path"))
        assertTrue("the original's own copy is untouched", here.isFile)
    }

    @Test fun aFileNobodyHasIsSaidAndNothingIsSentWithoutIt() = runBlocking {
        session.sendCopy(row("send-m5", "Read it", """{"attachments":[{"path":"/files/gone.pdf","name":"plan.pdf"}]}"""), random)
        val c = settled("m5")
        assertEquals(SentCopy.State.FAILED, c.state); assertEquals("plan.pdf is no longer on the computer.", c.why)
        assertTrue(sent.isEmpty())
        // The file is back: the same copy goes with the same id.
        there += "/files/gone.pdf"
        session.retryCopy(c.id)
        assertEquals(SentCopy.State.SENT, settled("m5").state); assertEquals(c.id, sent.single().getString("sendId"))
    }

    @Test fun aFileCheckLostToAWeakSignalIsAskedAgainAndTheMessageStillGoes() = runBlocking {
        badSignal = 2
        session.sendCopy(row("send-m60", "Check this", """{"attachments":[{"path":"/files/quote.pdf","name":"quote.pdf"}]}"""), random)
        assertEquals(SentCopy.State.SENT, settled("m60").state); assertEquals(1, sent.size)
    }

    @Test fun sentAgainFromTheSheetAfterItSeemedToFailItKeepsItsId() = runBlocking {
        // It may have landed with the answer lost: a new id would put it there twice.
        val m = row("send-m50", "Read it", """{"attachments":[{"path":"/files/gone.pdf","name":"plan.pdf"}]}""")
        session.sendCopy(m, random)
        val first = settled("m50"); assertEquals(SentCopy.State.FAILED, first.state)
        there += "/files/gone.pdf"
        assertEquals(true, session.sendCopy(m, random))
        assertEquals(SentCopy.State.SENT, settled("m50").state); assertEquals(first.id, sent.single().getString("sendId"))
    }

    @Test fun aVoiceMessageTakesItsWordsAndItsRecording() = runBlocking {
        session.sendCopy(row("send-m6", "Book the hall.", """{"voice":{"file":"take-1.wav"},"dictation":{"id":"1","pending":false},"attachments":[{"path":"/files/take-1.wav","name":"take-1.wav","mime":"audio/wav"}]}"""), random)
        settled("m6")
        val body = sent.single()
        assertEquals("Book the hall.", body.getString("text"))
        assertEquals("audio/wav", body.getJSONArray("attachments").getJSONObject(0).getString("mime"))
        assertFalse("the original's recording id is never used again", body.has("dictation"))
    }

    @Test fun aDeletedChatIsSaidAndGetsNothing() = runBlocking {
        projects = JSONArray("""[{"id":"r","name":"RANDOM","chats":["pcother"]}]""")
        session.sendCopy(row("send-m7", "hi"), random)
        assertEquals(RemoteSession.CHAT_GONE, settled("m7").why)
        assertTrue(sent.isEmpty())
    }

    @Test fun aProjectWithNoChatGetsOneFirst() = runBlocking {
        session.sendCopy(row("send-m8", "hi"), SendTarget("n", "pcnew", "Empty one", isNew = true))
        assertEquals(SentCopy.State.SENT, settled("m8").state)
        val made = calls.single { it.first == "data.upsert" }.second.getJSONObject(1)
        assertEquals("n", made.getString("id")); assertEquals("pcnew", made.getJSONArray("chats").getString(0))
        assertEquals("pcnew", sent.single().getString("chat"))
    }

    @Test fun anOldFrameIsSentAgainAsStillWanted() = runBlocking {
        staleOnce = true
        session.sendCopy(row("send-m9", "hi"), random)
        assertEquals(SentCopy.State.SENT, settled("m9").state); assertTrue(sent.single().getBoolean("fresh"))
    }

    @Test fun aCopyLeftWaitingGoesWhenALinkComesUpWithItsOwnId() = runBlocking {
        session.sendToStore.update { it.copy(copies = listOf(
            SentCopy("copy-one", "m10", "pcr", "r", "RANDOM", System.currentTimeMillis(), text = "from the dead spot", ready = true),
            SentCopy("copy-half", "m11", "pcr", "r", "RANDOM", System.currentTimeMillis(), text = "files never copied"))) }
        session.resendOutbox()
        assertEquals(SentCopy.State.SENT, settled("m10").state); assertEquals("copy-one", sent.single().getString("sendId"))
        assertEquals("half of a message never goes", SentCopy.State.FAILED, settled("m11").state)
    }

    @Test fun toTheMainChatItIsAnOrdinaryMessageThere() = runBlocking {
        session.sendCopy(row("send-m12", "over to you"), SendTarget("", "main", "Nova"))
        assertEquals(SentCopy.State.SENT, settled("m12").state); assertFalse(sent.single().has("chat"))
    }
}
