package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatFeed
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.OwnEchoes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The main chat held as its newest rows (data/ChatFeed.kt), and the note of why the app closed (agent/Crashes.kt). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatFeedTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var db: AppDb
    @Before fun setUp() { db = AppDb.inMemory(ctx) }

    private suspend fun talk(n: Int, from: Int = 0) = repeat(n) { db.chat().insert(ChatItem(kind = if (it % 2 == 0) "user" else "agent", text = "row ${from + it}")) }
    private suspend fun steps(n: Int) = repeat(n) { db.chat().insert(ChatItem(kind = "activity", text = "step", meta = """{"helper":7}""")) }

    @Test fun aLongChatIsHeldAsItsNewestRowsWithNoHoles() = runBlocking {
        val card = db.chat().insert(ChatItem(kind = "approval", text = "Send it?"))
        talk(2000)
        val feed = ChatFeed.follow(db.chat(), MutableStateFlow(ChatFeed.TAIL)).first()
        assertEquals(ChatFeed.TAIL, feed.chat.size)
        assertEquals("unbroken", feed.chat.first().id + ChatFeed.TAIL - 1, feed.chat.last().id)
        assertEquals("row 1999", feed.chat.last().text)
        assertTrue(feed.more)
        assertEquals("an old card still waits on him", card, feed.all.first().id)
        assertFalse("but the thread shows no hole", feed.chat.any { it.id == card })
    }

    @Test fun goingFurtherBackReachesTheFirstRow() = runBlocking {
        talk(900)
        val first = db.chat().latest(5000).first().id
        val feed = ChatFeed.follow(db.chat(), MutableStateFlow(db.chat().countFrom(first) + 20)).first()
        assertEquals(900, feed.chat.size)
        assertFalse(feed.more)
    }

    @Test fun aNightOfHelperStepsDoesNotLeaveHimAnEmptyChat() = runBlocking {
        talk(100); steps(1500)
        val feed = ChatFeed.follow(db.chat(), MutableStateFlow(ChatFeed.TAIL)).first()
        assertTrue("shown: ${feed.chat.size - feed.hidden.size}", feed.chat.size - feed.hidden.size >= ChatFeed.MIN_SHOWN)
    }

    @Test fun aLongRunOfHisAgentsOwnStepsStillShowsMessages() = runBlocking {
        talk(100); repeat(900) { db.chat().insert(ChatItem(kind = "activity", text = "step")) }
        val feed = ChatFeed.follow(db.chat(), MutableStateFlow(ChatFeed.TAIL)).first()
        val from = ChatFeed.start(feed.chat, 60)
        assertEquals(ChatFeed.MIN_SHOWN, feed.chat.drop(from).count { it.kind != "activity" })
        assertEquals("plain talk: the last rows, as before", 140, ChatFeed.start(List(200) { ChatItem(kind = "user", text = "x") }, 60))
    }

    @Test fun aBackgroundTurnTheCutGoesThroughStaysOutOfTheThread() = runBlocking {
        db.chat().insert(ChatItem(kind = "user", text = "[Helper #1] done", meta = """{"visibility":"background"}"""))
        repeat(20) { db.chat().insert(ChatItem(kind = "agent", text = "noted $it")) }
        val feed = ChatFeed.of(db.chat().latest(11), 10, db.chat()::userBefore)
        assertEquals(10, feed.chat.size)
        assertEquals(feed.chat.map { it.id }.toSet(), feed.hidden)
    }

    @Test fun aRowThatDidNotChangeIsHandedOverAgainAndNotReadAnew() = runBlocking {
        talk(20)
        val first = db.chat().latest(50)
        val held = ChatFeed.keep(first, emptyMap())
        db.chat().update(first[3].copy(meta = """{"state":"done"}"""))
        talk(1, 20)
        val next = ChatFeed.keep(db.chat().latest(50), held.associateBy { it.id })
        assertEquals(21, next.size)
        assertEquals("only the changed row and the new one are new", listOf(3, 20), next.indices.filter { i -> held.getOrNull(i) !== next[i] })
        assertEquals("done", next[3].json.optString("state"))
        assertTrue("parsed once", next[3].json === next[3].json)
        assertEquals("a row whose meta is not JSON is drawn, not a crash", 0, ChatItem(kind = "agent", text = "x", meta = "not json").json.length())
    }

    @Test fun theMoreItHoldsTheLessOftenItReads() {
        assertEquals(ChatFeed.PACE_MS, ChatFeed.pace(60))
        assertEquals(ChatFeed.PACE_MS, ChatFeed.pace(ChatFeed.TAIL))
        assertEquals(960L, ChatFeed.pace(ChatFeed.MOST))
        assertEquals("never slower than a second", 1_000L, ChatFeed.pace(50_000))
    }

    @Test fun theBoxKnowsItsOwnOlderWords() {
        val e = OwnEchoes()
        e.sent("a"); e.sent("ab"); e.sent("a")
        assertFalse("its latest words", e.isOld("a"))
        e.sent("ac"); e.sent("acd")
        assertTrue(e.isOld("ac"))
        assertFalse("someone else's words", e.isOld("said"))
        assertFalse("and then nothing is on its way", e.isOld("ac"))
    }

    @Test fun theCrashNoteSaysWhereAndNeverWhat() {
        val f = File(ctx.getExternalFilesDir(null), Crashes.LOG); f.delete()
        Crashes.closing(ctx, Thread.currentThread(), IllegalStateException("my secret message", RuntimeException("another secret")))
        val said = f.readText()
        assertTrue(said, said.contains("IllegalStateException") && said.contains("ChatFeedTest"))
        assertFalse(said, said.contains("secret"))
    }

    @Test fun aFrozenAppsTraceGivesTheUiThreadOnly() {
        val trace = "Subject: Input dispatching timed out\n\n\"main\" prio=5 tid=1 Runnable\n  | group=\"main\"\n  at org.json.JSONTokener.nextValue(JSONTokener.java:1)\n  - locked <0x1>\n  at com.past9.X.y(X.kt:2)\n\n\"other\" prio=5\n  at a.b(c)\n"
        assertEquals(listOf("at org.json.JSONTokener.nextValue(JSONTokener.java:1)", "at com.past9.X.y(X.kt:2)"), Crashes.mainFrames(trace.lineSequence()))
    }
}
