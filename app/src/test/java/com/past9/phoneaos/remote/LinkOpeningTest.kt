package com.past9.phoneaos.remote

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 31 Dec 2026: a computer (or a dead route) that takes the connection and never says a word. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkOpeningTest {
    private class Ended : RpcClient.Listener {
        val with = CompletableFuture<LinkProblem>()
        override fun onOpen(rpc: RpcClient) {}
        override fun onEvent(rpc: RpcClient, name: String, payload: Any?) {}
        override fun onClosed(rpc: RpcClient, why: String, opened: Boolean, problem: LinkProblem) { with.complete(problem) }
    }

    /** Reads until the phone lets go of the connection. */
    private fun ServerSocket.untilTheyLeave(): CompletableFuture<Unit> = CompletableFuture<Unit>().also { left ->
        Thread { runCatching { accept().use { s -> while (s.getInputStream().read() >= 0) Unit } }; left.complete(Unit) }.start()
    }

    @Test fun lettingGoOfASocketStillOpeningClosesItOnTheNetwork() {
        ServerSocket(0).use { silent ->
            val left = silent.untilTheyLeave()
            val rpc = RpcClient(OkHttpClient(), "https://127.0.0.1:${silent.localPort}", "p", { JSONObject() }, Ended())
            rpc.connect()
            Thread.sleep(300)
            assertFalse(left.isDone)
            rpc.close()
            left.get(3, TimeUnit.SECONDS)
        }
    }

    @Test fun anOpeningThatIsNeverAnsweredEndsByItself() {
        ServerSocket(0).use { silent ->
            val left = silent.untilTheyLeave()
            val ended = Ended()
            RpcClient(OkHttpClient(), "https://127.0.0.1:${silent.localPort}", "p", { JSONObject() }, ended, openLimitMs = 500).connect()
            assertEquals(LinkProblem.Unreachable, ended.with.get(3, TimeUnit.SECONDS))
            left.get(3, TimeUnit.SECONDS)
        }
    }

    @Test fun theLimitIsForOpeningAndNotForTheOpenLink() {
        val http = MockWebServer()
        http.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        }))
        http.start()
        try {
            val ended = Ended()
            val rpc = RpcClient(OkHttpClient(), http.url("/").toString().trimEnd('/'), "p", { JSONObject() }, ended, openLimitMs = 1_000)
            rpc.connect()
            Thread.sleep(2_500)
            assertTrue(rpc.isOpen)
            assertFalse(ended.with.isDone)
            rpc.close()
        } finally { http.shutdown() }
    }

    /** The computer answers its health check, leaves the first link hanging and takes the second. */
    private fun withAFirstLinkThatHangs(then: suspend (RemoteSession, AtomicInteger) -> Unit) = runBlocking {
        val tries = AtomicInteger()
        val http = MockWebServer()
        http.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/v1/health") return MockResponse().setBody("""{"id":"pc","ready":true,"meshId":"mesh"}""")
                if (tries.incrementAndGet() == 1) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val f = JSONObject(text)
                        if (f.optString("type") == "call") webSocket.send(JSONObject().put("type", "result").put("id", f.getString("id")).put("ok", true).put("value", JSONObject()).toString())
                    }
                })
            }
        }
        http.start()
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val db = AppDb.inMemory(app)
        val ref = BrainRef("pc", "pc", listOf(http.url("/").toString().trimEnd('/')), "", 0)
        val session = RemoteSession(app, Link("mesh", "phone", "test-pass", "pc", listOf(ref), 1), db)
        try {
            session.start()
            withTimeout(8_000) { while (tries.get() < 1) delay(20) }
            then(session, tries)
        } finally { session.close(); http.shutdown(); db.close() }
    }

    private suspend fun linked(session: RemoteSession) = withTimeoutOrNull(4_000) { while (!session.brainAlive()) delay(20); true }

    @Test fun backOnScreenAnOpeningThatHangsIsReplacedAtOnce() = withAFirstLinkThatHangs { session, tries ->
        session.onBackground()
        delay(300)
        assertEquals(1, tries.get())
        session.onForeground()
        assertNotNull("linked within 4 s of opening the app", linked(session))
        assertEquals(2, tries.get())

        // A link that is up stays up: leaving and coming back opens nothing new.
        session.onBackground(); delay(200); session.onForeground(); delay(1_000)
        assertTrue(session.brainAlive())
        assertEquals(2, tries.get())
    }

    @Test fun onAnotherNetworkAnOpeningFromTheOldOneIsReplacedAtOnce() = withAFirstLinkThatHangs { session, tries ->
        fun set(name: String, id: Int) = RemoteSession::class.java.getDeclaredField(name).apply { isAccessible = true }.set(session, ShadowNetwork.newInstance(id))
        val changed = RemoteSession::class.java.getDeclaredMethod("networkChanged").apply { isAccessible = true }
        set("socketNetwork", 1); set("activeNetwork", 1)
        changed.invoke(session); delay(500)
        assertEquals("the same network again changes nothing", 1, tries.get())
        set("activeNetwork", 2)
        changed.invoke(session)
        assertNotNull("linked within 4 s of the change", linked(session))
        assertEquals(2, tries.get())
    }
}
