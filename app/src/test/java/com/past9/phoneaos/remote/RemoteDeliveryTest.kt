package com.past9.phoneaos.remote

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.system.ChatOnScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A linked phone's delivery (8 Dec 2026 audit): his messages wait in the outbox until a computer has them, and a reply
 * rings from its row once it arrives (live or in a catch-up), once, and never for background rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteDeliveryTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private lateinit var db: AppDb
    private lateinit var session: RemoteSession

    @Before fun setUp() {
        ChatOnScreen.resumed = false
        ChatOnScreen.route = "home"
        nm.cancelAll()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = AppDb.inMemory(app)
        session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
        session.replyWaitMs = 300
    }

    @After fun tearDown() { session.close() }

    private fun reply(): Notification? = shadowOf(nm).getNotification(AndroidPhone.NID_REPLY)
    private fun said(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    private fun change(id: String, kind: String, text: String, meta: JSONObject = JSONObject()) = JSONObject().put("entity", "chat_item")
        .put("row", JSONObject().put("id", id).put("kind", kind).put("text", text).put("createdAt", System.currentTimeMillis()).put("meta", meta.toString()))

    // ---- the outbox ----

    @Test fun aMessageIsInThePhonesDatabaseBeforeSendReturns() = runBlocking {
        // No computer answers at all: the message is still safe, on screen, saying Sending.
        session.sendAccepted("Order the paper", emptyList(), emptyList())
        val row = db.chat().all().first().single { it.kind == "user" }
        assertEquals("Order the paper", row.text)
        assertEquals(Outbox.State.SENDING, Outbox.state(row.meta))
        assertTrue(ids(row.id).startsWith("send-"))
    }

    private fun ids(local: Long) = session.ids.remote(local).orEmpty()

    @Test fun aMessageADayOldIsMarkedNotSentInsteadOfArrivingOutOfTheBlue() = runBlocking {
        val old = Outbox.echo("old-1", "Yesterday's words", System.currentTimeMillis() - Outbox.AUTO_RESEND_MS - 60_000, emptyList(), emptyList(), null, session.ids)
        db.chat().insert(old)
        session.resendOutbox()
        var state = Outbox.State.SENDING
        repeat(40) { if (state == Outbox.State.SENDING) { delay(50); state = Outbox.state(db.chat().get(old.id)!!.meta) } }
        assertEquals(Outbox.State.FAILED, state)
    }

    @Test fun tappingANotSentBubbleSendsItAgainWithTheSameId() = runBlocking {
        val echo = Outbox.echo("again-1", "hi", System.currentTimeMillis(), emptyList(), emptyList(), null, session.ids)
        db.chat().insert(echo.copy(meta = Outbox.failed(echo.meta, "no computer")))
        session.retryQueued(echo.id)
        var meta = db.chat().get(echo.id)!!.meta
        repeat(40) { if (Outbox.state(meta) == Outbox.State.FAILED) { delay(50); meta = db.chat().get(echo.id)!!.meta } }
        assertEquals(Outbox.State.SENDING, Outbox.state(meta))
        assertEquals("again-1", Outbox.entry(meta)!!.sendId)
    }

    @Test fun theComputersRowEndsTheOutboxEntry() = runBlocking {
        val echo = Outbox.echo("abcd-9", "hi", System.currentTimeMillis(), emptyList(), emptyList(), null, session.ids)
        db.chat().insert(echo)
        session.applyChange(change("send-abcd-9", "user", "hi"))
        val row = db.chat().get(echo.id)!!
        assertEquals(Outbox.State.NONE, Outbox.state(row.meta))
    }

    // ---- replies ring from their rows ----

    @Test fun aReplyThatArrivesBetweenTurnsRingsFromItsRowOnce() = runBlocking {
        session.applyChange(change("a1", "agent", "The invoice is out."))
        delay(RemoteSession.REPLY_SETTLE_MS + 700)
        val n = reply()
        assertNotNull("a reply that came on its own (a catch-up, a late row) rings", n)
        assertTrue(said(n!!).contains("invoice is out"))
        nm.cancelAll()
        // The same row again (an edit, a catch-up sending it twice): it already rang.
        session.applyChange(change("a1", "agent", "The invoice is out."))
        delay(RemoteSession.REPLY_SETTLE_MS + 700)
        assertNull(reply())
    }

    @Test fun aBackgroundRowNeverRings() = runBlocking {
        session.applyChange(change("b1", "agent", "From project LondaCorp: build done", JSONObject().put("visibility", "background").put("via", JSONObject().put("from", "project").put("name", "LondaCorp"))))
        session.applyChange(change("b2", "agent", "Project chat words", JSONObject().put("chat", "pc1")))
        delay(RemoteSession.REPLY_SETTLE_MS + 700)
        assertNull(reply())
    }

    @Test fun aReplyDuringATurnWaitsForTheTurnsEndAndRingsOnce() = runBlocking {
        session.runEvent("run_started")
        session.applyChange(change("t1", "agent", "Working on it, first part done."))
        delay(RemoteSession.REPLY_SETTLE_MS + 500)
        assertNull("nothing rings mid-turn", reply())
        session.runEvent("run_finished")
        session.telling?.join()
        assertTrue(said(reply()!!).contains("first part done"))
        assertEquals(1, shadowOf(nm).allNotifications.size)
    }

    @Test fun aReplyLateAfterTheTurnEndedStillRings() = runBlocking {
        // tellReply used to give up after 1.8 s; a reply row that came later never rang.
        session.runEvent("run_started")
        session.runEvent("run_finished")
        session.telling?.join()
        assertNull(reply())
        session.applyChange(change("late1", "agent", "Here is the late answer."))
        delay(RemoteSession.REPLY_SETTLE_MS + 700)
        assertTrue(said(reply()!!).contains("late answer"))
    }

    @Test fun aReplyWakeWhoseRowCannotComeRingsFromItsOwnWordsAndTheRowNeverRingsAgain() = runBlocking {
        // Off screen on mobile data the link is paused; the wake channel brought { id, text }. No link, no row: the
        // wake's words ring, under the row's id.
        session.ringWake("reply-77", "Your flight is confirmed.")
        assertTrue(said(reply()!!).contains("flight is confirmed"))
        assertTrue(session.replyRung("reply-77"))
        nm.cancelAll()
        session.applyChange(change("reply-77", "agent", "Your flight is confirmed."))
        delay(RemoteSession.REPLY_SETTLE_MS + 700)
        assertNull("the row came later: it already rang", reply())
    }

    @Test fun aReplyWakeForARowThatIsHereRingsWithTheRowsWords() = runBlocking {
        ChatOnScreen.resumed = true; ChatOnScreen.route = "chat"
        session.applyChange(change("reply-78", "agent", "Seen it on screen."))
        delay(RemoteSession.REPLY_SETTLE_MS + 500)
        ChatOnScreen.resumed = false; ChatOnScreen.route = "home"
        session.ringWake("reply-78", "Seen it on screen.")
        assertNull("he read it on screen already", reply())
    }

    @Test fun withTheChatOnScreenNothingRingsAndTheRowCountsAsSeen() = runBlocking {
        ChatOnScreen.resumed = true; ChatOnScreen.route = "chat"
        session.applyChange(change("s1", "agent", "You are reading this."))
        delay(RemoteSession.REPLY_SETTLE_MS + 500)
        assertNull(reply())
        ChatOnScreen.resumed = false; ChatOnScreen.route = "home"
        session.runEvent("run_started"); session.runEvent("run_finished"); session.telling?.join()
        assertNull("seen on screen: it never rings later", reply())
    }
}
