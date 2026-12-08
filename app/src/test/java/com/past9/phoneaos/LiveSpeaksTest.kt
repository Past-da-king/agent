package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.assist.LiveAssistCore
import com.past9.phoneaos.assist.LiveAssistant
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.voice.LiveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * "Please force the live agent to speak" (4 Dec 2026): what happens is told out loud as it happens, once per event, and
 * a question of his is never left without an answer. Proven on the wire against a fake Live socket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveSpeaksTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer
    private val setups = LinkedBlockingQueue<JSONObject>()
    /** Every client turn that asks for an answer: what the voice was told to say. */
    private val spoken = LinkedBlockingQueue<String>()
    private val quiet = LinkedBlockingQueue<String>()
    @Volatile private var socket: WebSocket? = null
    /** Whether the fake model answers a turn with sound. */
    @Volatile private var answers = true
    private var session: LiveSession? = null

    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { runCatching { session?.stop() }; runCatching { server.shutdown() } }

    private val audio = """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"AAAA"}}]}}}"""
    private val done = """{"serverContent":{"turnComplete":true}}"""

    private fun connect(): LiveSession {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                socket = webSocket
                val m = JSONObject(text)
                if (m.has("setup")) { setups.add(m); webSocket.send("""{"setupComplete":{}}"""); return }
                val c = m.optJSONObject("clientContent") ?: return
                val words = c.getJSONArray("turns").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                if (!c.getBoolean("turnComplete")) { quiet.add(words); return }
                spoken.add(words)
                if (answers) { webSocket.send(audio); webSocket.send(done) }
            }
        }))
        val s = LiveSession(server.url("/live").toString().replaceFirst("http", "ws"), "m", "Kore", "base", tools = null, shareAudio = true) {}
        s.start()
        setups.poll(5, TimeUnit.SECONDS)!!
        for (i in 0 until 50) { if (s.isReady) break; Thread.sleep(50) }
        session = s
        return s
    }

    private fun assistant(s: LiveSession): LiveAssistant {
        val a = LiveAssistant(ctx, App.graph(ctx), CoroutineScope(Dispatchers.Unconfined), { "side_key" }, { false }, {}, {})
        LiveAssistant::class.java.getDeclaredField("session").apply { isAccessible = true }.set(a, s)
        return a
    }

    private fun row(id: Long, kind: String, text: String, meta: JSONObject = JSONObject()) = ChatItem(id = id, kind = kind, text = text, meta = meta.toString())
    private fun next(seconds: Long = 12) = spoken.poll(seconds, TimeUnit.SECONDS)

    // 8 Dec 2026: he wants to hear only what is new for him. News he did not ask about in this call is given as
    // background (turnComplete false) and not spoken.
    @Test fun aResultNobodyAskedForInThisCallIsBackgroundNotSpoken() {
        val a = assistant(connect())
        val first = row(1, "user", "hello")
        a.onRows(listOf(first), false)
        a.onRows(listOf(first, row(2, "agent", "The 0.15.92 release is ready to install.")), false)
        assertNull("nothing is spoken", next(3))
        assertTrue(quiet.toString(), quiet.any { it.contains("ready to install") && it.startsWith(LiveAssistCore.SILENT) })
    }

    @Test fun twoDifferentResultsWithTheSameWordsAreBothSpoken() {
        val a = assistant(connect())
        a.core.handOff("first", 1); a.core.handOff("second", 1)
        val one = row(2, "agent", "Done.")
        a.onRows(listOf(one), false)
        assertTrue(next()!!.contains("Done."))
        a.onRows(listOf(one, row(3, "agent", "Done.")), false)
        val again = next()
        assertNotNull("the second Done. was swallowed", again)
        assertTrue(again!!.contains("Done."))
        // The same rows again say nothing more.
        a.onRows(listOf(one, row(3, "agent", "Done.")), false)
        assertNull(next(2))
    }

    @Test fun hisQuestionAlwaysGetsAnAnswerOutLoud() {
        connect()
        answers = false
        // The server hears him and the model says nothing at all.
        socket!!.send("""{"serverContent":{"inputTranscription":{"text":"What is running right now?"}}}""")
        val nudge = next()
        assertNotNull("his question was left unanswered", nudge)
        assertTrue(nudge, nudge!!.contains("What is running right now?"))
    }

    @Test fun aQuestionThatWasAnsweredIsNotAskedAgain() {
        connect()
        socket!!.send("""{"serverContent":{"inputTranscription":{"text":"What time is it?"}}}""")
        socket!!.send(audio); socket!!.send(done)
        assertNull(next(8))
    }

    @Test fun anUpdateTheModelStayedSilentOnIsPushedOnceMore() {
        val s = connect()
        answers = false
        s.announce("[Update] The upload failed.")
        assertTrue(next()!!.contains("upload failed"))
        socket!!.send(done)
        val again = next()
        assertNotNull("the silent update was dropped", again)
        assertTrue(again!!.contains("upload failed"))
        socket!!.send(done)
        assertNull("only once more", next(10))
    }

    @Test fun updatesArrivingTogetherDoNotCutEachOtherOff() {
        val s = connect()
        answers = false
        s.announce("first update"); s.announce("second update")
        assertTrue(next()!!.contains("first update"))
        assertNull("the second waits for the first to be said", next(2))
        socket!!.send(audio); socket!!.send(done)
        assertTrue(next()!!.contains("second update"))
    }

    // 8 Dec 2026: he wants to hear only what is new for him. A main chat message he did not ask about is background.
    @Test fun aMainChatMessageHeDidNotAskAboutIsBackgroundAndOtherChatsAreNotGivenAtAll() {
        val c = LiveAssistCore(); c.connected(); c.follow(1)
        val words = listOf("Approved it for him.", "Still working. No change.", "Started a helper.")
        val other = row(9, "agent", "A project chat's own words", JSONObject().put("chat", "p1"))
        val told = c.rows(words.mapIndexed { i, t -> row(2L + i, "agent", t) } + other, false)
        assertEquals(told.toString(), 3, told.size)
        words.forEachIndexed { i, t -> assertTrue(told[i], told[i].startsWith(LiveAssistCore.SILENT) && told[i].contains(t)) }
    }

    @Test fun whatHeTypesReachesLiveAndTheAnswerIsReadInFull() {
        val s = connect()
        val a = assistant(s)
        val first = row(1, "user", "hello")
        a.onRows(listOf(first), false)
        val typed = row(2, "user", "Did the invoice go out?", JSONObject().put("own", true))
        a.onRows(listOf(first, typed), true)
        var context: String? = null
        for (i in 0 until 5) { val t = quiet.poll(3, TimeUnit.SECONDS) ?: break; if (t.contains("Did the invoice go out?")) { context = t; break } }
        assertNotNull("the typed words never reached Live", context)
        assertNull("typing asks Live for no reply of its own", next(2))
        a.onRows(listOf(first, typed, row(3, "agent", "Yes, it went to Sam at nine.")), false)
        val said = next()
        assertNotNull("the answer was not spoken", said)
        assertTrue(said, said!!.startsWith(com.past9.phoneaos.voice.SpokenResult.HEAD) && said.contains("went to Sam"))
    }

    @Test fun aHandOffsOwnRowIsNotTakenForTyping() {
        val c = LiveAssistCore(); c.connected(); c.follow(1)
        val mine = row(2, "user", "Send it", JSONObject().put("via", JSONObject().put("from", "call").put("name", "")))
        assertTrue(c.rows(listOf(mine, row(3, "user", "x\n[Live voice hand-off: y]")), true).isEmpty())
    }

    @Test fun anUpdateIsSpokenWhileTheMainAgentIsStillBusyAndAFailureWithNoJobIsSaid() {
        val c = LiveAssistCore(); c.connected(); c.follow(1)
        val news = row(2, "agent", "The payroll run needs your decision: pay Friday or Monday?")
        val told = c.rows(listOf(news, row(3, "activity", "Reading mail")), true)
        assertEquals(1, told.size); assertTrue(told[0], told[0].contains("pay Friday or Monday"))
        val failed = c.rows(listOf(news, row(4, "notice", "The nightly backup failed.", JSONObject().put("error", true))), false)
        assertEquals(1, failed.size); assertTrue(failed[0], failed[0].contains("backup failed"))
    }

    @Test fun theInstructionsSayHeWantsOnlyWhatIsNewAndNothingTwice() {
        val p = LiveAssistCore.systemPrompt("Hina", "Ayanda", true)
        assertTrue(p, p.contains("wants to hear only what is new for them"))
        assertTrue(p, p.contains("never repeat that the agent has taken the job"))
        assertTrue(p, p.contains("never read them out or mention them"))
        assertTrue(p, p.contains("ALWAYS answer out loud"))
        assertTrue(p, !p.contains("stay completely silent"))
    }
}
