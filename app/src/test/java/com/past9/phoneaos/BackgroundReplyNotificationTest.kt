package com.past9.phoneaos

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Link
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.system.ChatOnScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A reply the chat leaves out must not ring (7 Dec 2026), and the phone rings only for what the main thread shows
 * (8 Dec 2026, ui/MainThread.kt): the main agent's replies to him, never its answers to another agent.
 *
 * His phone notified him of a reply the chat then folded away: the shade said a message had arrived and there was
 * nothing in the conversation, which is how a message "goes missing". So what rings and what is drawn are one rule.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundReplyNotificationTest {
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
    }

    private fun reply(): Notification? = shadowOf(nm).getNotification(AndroidPhone.NID_REPLY)

    private suspend fun said(text: String, meta: String = "{}") {
        db.chat().insert(ChatItem(kind = "agent", text = text, meta = meta))
    }

    @Test fun aReplyTheComputerMarkedAsAnsweringAnotherAgentDoesNotRing() = runBlocking {
        // 8 Dec 2026: the computer marks the main agent's rows background exactly when its turn answers another agent
        // (desktop shared/sender.ts turnAudienceMeta). That reply is not drawn in his chat, so it does not ring either.
        session.runEvent("run_started")
        said("Noted, the build is done.", """{"visibility":"background"}""")
        session.runEvent("run_finished")
        session.tellReply()
        assertEquals("nothing for him, nothing announced", null, reply())
    }

    @Test fun anUnflaggedReplyInHisTurnRings() = runBlocking {
        session.runEvent("run_started")
        db.chat().insert(ChatItem(kind = "user", text = "how is everything?", meta = """{"own":true}"""))
        said("Both of your questions got answers: two agents are running.")
        session.runEvent("run_finished")
        session.tellReply()
        val n = reply()
        assertNotNull("a reply to him is drawn, so it is announced", n)
        assertEquals(true, n!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains("Both of your questions"))
    }

    @Test fun anUnflaggedReplyToAnotherAgentDoesNotRing() = runBlocking {
        // An older computer writes no flag: the reply takes its turn's audience, and this turn answered a project.
        session.runEvent("run_started")
        db.chat().insert(ChatItem(kind = "user", text = "[From project LondaCorp] build is out", meta = """{"via":{"from":"project","name":"LondaCorp","chat":"pc1"}}"""))
        said("Noted.")
        session.runEvent("run_finished")
        session.tellReply()
        assertEquals(null, reply())
    }

    @Test fun theNewestWordTheChatShowsIsTheOneAnnounced() = runBlocking {
        session.runEvent("run_started")
        said("The diary APK is built and signed.", """{"visibility":"foreground"}""")
        // A row that really came from the machinery: it says who sent it, so it folds and is not announced.
        said("From project LondaCorp, chat Build [finished] Done.", """{"visibility":"background","via":{"from":"project","name":"LondaCorp","chat":"pc1"}}""")
        session.runEvent("run_finished")
        session.tellReply()
        val n = reply()
        assertNotNull("the visible reply is announced", n)
        val announced = n!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(announced, announced.contains("diary APK is built"))
    }
}
