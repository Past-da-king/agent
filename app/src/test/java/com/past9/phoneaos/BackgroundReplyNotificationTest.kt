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
 * A reply the chat folds away must not ring (7 Dec 2026).
 *
 * His phone notified him of a reply the chat then folded away: the shade said a message had arrived and there was
 * nothing in the conversation, which is how a message "goes missing". A reply of the agent's own is always drawn now,
 * so it always rings; only what the agent RECEIVES from its own machinery folds away.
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
        // A finished turn waits this long for its reply rows (20 s on a phone); short here, the rows are already in.
        session.replyWaitMs = 300
    }

    @org.junit.After fun tearDown() { session.close() }

    private fun reply(): Notification? = shadowOf(nm).getNotification(AndroidPhone.NID_REPLY)

    private suspend fun said(text: String, meta: String = "{}") {
        db.chat().insert(ChatItem(kind = "agent", text = text, meta = meta))
    }

    @Test fun aReplyMarkedBackgroundByAComputerStillRings() = runBlocking {
        // 7 Dec 2026: his answers were marked background and folded away, so the shade announced words the chat never
        // showed. A reply is the conversation now, so it is drawn and it rings.
        session.runEvent("run_started")
        said("Both of your questions got answers: two agents are running.", """{"visibility":"background"}""")
        session.runEvent("run_finished")
        session.tellReply()
        val n = reply()
        assertNotNull("a reply is always drawn, so it is always announced", n)
        assertEquals(true, n!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains("Both of your questions"))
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
