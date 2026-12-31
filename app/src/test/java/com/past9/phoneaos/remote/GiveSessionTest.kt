package com.past9.phoneaos.remote

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.*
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
import java.util.concurrent.CopyOnWriteArrayList

/** "Give to a helper" over the real link: real RemoteSession and loopback RPC, a computer that only records. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GiveSessionTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: AppDb
    private lateinit var session: RemoteSession
    private val http = MockWebServer()
    private val calls = CopyOnWriteArrayList<Pair<String, JSONArray>>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    /** What the computer answers to each give in turn; the last one repeats. An "!" is a refusal. */
    @Volatile private var answers = listOf("""{"accepted":true}""")
    @Volatile private var old = false
    private val one = GiveModel("a1", "alpha", "First account · alpha")

    @Before fun setUp() = runBlocking {
        http.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/v1/health") return MockResponse().setBody("""{"id":"pc","ready":true,"meshId":"mesh"}""")
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (frame.optString("type") != "call") return
                        val method = frame.getString("method")
                        val said = given().size
                        calls += method to frame.getJSONArray("args")
                        val out = JSONObject().put("type", "result").put("id", frame.getString("id"))
                        val project = method == "helpers.choices" && frame.getJSONArray("args").optString(0) != "main"
                        val answer = when (method) {
                            "helpers.give", "helpers.reply" -> answers[minOf(said, answers.size - 1)]
                            "helpers.choices", "helpers.setDefault" -> """{"models":[{"account":"a1","model":"alpha","name":"First account · alpha","ready":true}${if (project) ",{\"account\":\"p9\",\"model\":\"omega\",\"name\":\"Project account · omega\",\"ready\":true}" else ""}],"default":null,"lost":""}"""
                            else -> "{}"
                        }
                        if (old && method.startsWith("helpers.")) out.put("ok", false).put("error", "not available on this device")
                        else if (method == "helpers.setDefault" && frame.getJSONArray("args").optJSONObject(0)?.optString("model") == "omega") out.put("ok", false).put("error", "That is not one of your helper models.")
                        else if (answer.startsWith("!")) out.put("ok", false).put("error", answer.drop(1))
                        else out.put("ok", true).put("value", JSONObject(answer))
                        webSocket.send(out.toString())
                    }
                })
            }
        }
        http.start()
        GiveStore.of(app).update { GiveState() }
        db = AppDb.inMemory(app)
        val ref = BrainRef("pc", "pc", listOf(http.url("/").toString().trimEnd('/')), "", 0)
        session = RemoteSession(app, Link("mesh", "phone", "test-pass", "pc", listOf(ref), 1), db)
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
    private fun row(rid: String, text: String = "Look into this", meta: String = "{}") = ChatItem(7, "user", text, RemoteRows.withRid(meta, rid), 1)
    private fun given() = calls.filter { it.first == "helpers.give" || it.first == "helpers.reply" }.map { it.second.getJSONObject(0) }
    private fun all() = session.giveStore.state.value.all

    @Test fun oneTapSendsWhichMessageAndWhichModelAndNothingElse() = runBlocking {
        assertEquals(Giving.State.DONE, session.give(row("send-m1"), one))
        val body = given().single()
        assertEquals("send-m1", body.getString("source")); assertEquals("a1", body.getString("account")); assertEquals("alpha", body.getString("model"))
        assertTrue(body.getString("giveId").matches(Regex("give-[A-Za-z0-9_-]{8,56}")))
        assertFalse("his words stay in his message", body.toString().contains("Look into"))
        assertTrue(calls.none { it.first.startsWith("chat.") })
    }

    @Test fun aDoubleTapStartsOne() = runBlocking {
        val taps = listOf(async(Dispatchers.IO) { session.give(row("send-m2"), one) }, async(Dispatchers.IO) { session.give(row("send-m2"), one) }).awaitAll()
        assertEquals(1, taps.count { it == Giving.State.DONE }); assertEquals(1, taps.count { it == null }); assertEquals(1, given().size)
    }

    @Test fun aMessageStillOnItsWayIsWaitedForAndAnOldFrameIsSaidAgainWithTheSameId() = runBlocking {
        answers = listOf("""{"accepted":false,"wait":true}""", """{"accepted":false,"stale":true}""", """{"accepted":true}""")
        assertEquals(Giving.State.DONE, session.give(row("send-m3"), one))
        assertEquals(3, given().size); assertEquals(1, given().map { it.getString("giveId") }.toSet().size)
        assertEquals(listOf(false, false, true), given().map { it.getBoolean("fresh") })
    }

    @Test fun aModelThatCannotRunAsksHimToPickAndNothingElseIsTried() = runBlocking {
        answers = listOf("""{"accepted":false,"choose":true,"message":"It is signed out."}""")
        assertEquals(Giving.State.CHOOSE, session.give(row("send-m4"), one)); assertEquals(1, given().size)
        answers = listOf("""{"accepted":true}""")
        assertEquals(Giving.State.DONE, session.give(row("send-m4"), one.copy(model = "beta", name = "beta")))
        assertEquals("only the one that went is kept", 1, all().size)
    }

    @Test fun aRefusalIsSaidAndHeCanTryAgain() = runBlocking {
        answers = listOf("!Disk is full", """{"accepted":true}""")
        assertEquals(Giving.State.FAILED, session.give(row("send-m5"), one)); assertEquals("Disk is full", all().single().why)
        session.retryGive(all().single().id)
        withTimeout(5_000) { while (all().single().state != Giving.State.DONE) delay(10) }
        assertEquals(1, given().map { it.getString("giveId") }.toSet().size)
    }

    @Test fun oneLeftWaitingWhenTheAppStoppedGoesWhenALinkComesUpWithItsOwnId() = runBlocking {
        val now = System.currentTimeMillis()
        session.giveStore.update { it.copy(all = listOf(Giving("give-deadspot1", "send-m6", "alpha", now, "a1", "alpha"), Giving("give-tooold01", "send-m7", "alpha", now - 25 * 3_600_000L, "a1", "alpha"),
            Giving("reply-deadspot", "give-0", "Add up", now, text = "And  March\n"))) }
        session.resendOutbox()
        withTimeout(5_000) { while (all().any { it.state == Giving.State.WAITING }) delay(10) }
        assertEquals(setOf("give-deadspot1", "reply-deadspot"), given().map { it.optString("giveId").ifBlank { it.optString("replyId") } }.toSet())
        assertEquals("And  March\n", given().single { it.has("replyId") }.getString("text"))
        assertEquals("a day old, it waits for his tap", Giving.State.FAILED, all().single { it.id == "give-tooold01" }.state)
    }

    @Test fun anOldOneHeTapsAgainGoesInsteadOfExpiringAgain() = runBlocking {
        session.giveStore.update { it.copy(all = listOf(Giving("give-dayold01", "send-m8", "alpha", System.currentTimeMillis() - 25 * 3_600_000L, "a1", "alpha", state = Giving.State.FAILED))) }
        answers = listOf("""{"accepted":false,"wait":true}""", """{"accepted":true}""")
        session.retryGive("give-dayold01")
        assertTrue("the day starts at his tap", System.currentTimeMillis() - all().single().at < 60_000)
        session.resendOutbox()
        withTimeout(8_000) { while (all().single().state == Giving.State.WAITING) delay(10) }
        assertEquals(Giving.State.DONE, all().single().state); assertEquals(setOf("give-dayold01"), given().map { it.getString("giveId") }.toSet())
    }

    @Test fun anOlderComputerShowsNothingOfIt() = runBlocking {
        session.refreshGive("main"); assertEquals(1, session.giveStore.state.value.choices?.models?.size)
        old = true
        session.refreshGive("main"); assertNull(session.giveStore.state.value.choices)
    }

    @Test fun aProjectsOwnModelIsListedButCannotBeTheDefault() = runBlocking {
        fun models() = session.giveStore.state.value.choices!!.models
        session.refreshGive("pc1"); assertEquals(listOf("alpha" to true, "omega" to false), models().map { it.model to it.general })
        session.setGiveDefault(one)
        assertEquals("his open list keeps the project's own models", listOf("alpha", "omega"), models().map { it.model })
        val no = runCatching { session.setGiveDefault(models()[1]) }.exceptionOrNull()
        assertEquals("the computer's own words", "That is not one of your helper models.", com.past9.phoneaos.ui.refusedBy(no))
        session.refreshGive("main"); assertEquals(listOf("alpha" to true), models().map { it.model to it.general })
    }

    @Test fun theDefaultIsKeptOnTheComputerAndAFailureIsSaid() = runBlocking {
        session.setGiveDefault(one)
        assertEquals("alpha", calls.last().second.getJSONObject(0).getString("model"))
        session.setGiveDefault(null); assertTrue(calls.last().second.isNull(0))
        old = true
        val no = runCatching { session.setGiveDefault(one) }.exceptionOrNull()
        assertTrue(no is java.io.IOException); assertEquals("", com.past9.phoneaos.ui.refusedBy(no))
    }
}
