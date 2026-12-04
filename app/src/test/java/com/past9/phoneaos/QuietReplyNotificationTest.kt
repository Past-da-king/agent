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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * 4 Dec 2026: ten notifications in twelve minutes with nothing in them. Every internal report (a helper, a project
 * chat, a routine) made the main agent take a turn, and each reply rang the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietReplyNotificationTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private lateinit var db: AppDb
    private lateinit var session: RemoteSession

    private val card = "```openui-lang\nroot = Card([h])\nh = CardHeader(\"Release is live\", \"Version 3 deployed\")\n```"
    private val helper = """{"via":{"from":"helper","name":"Builder","chat":""}}"""

    @Before fun setUp() {
        ChatOnScreen.resumed = false
        ChatOnScreen.route = "home"
        nm.cancelAll()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = AppDb.inMemory(app)
        session = RemoteSession(app, Link("mesh-1", "dev-1", "pass", "Desk", emptyList(), 0), db)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
    }

    private fun posted() = shadowOf(nm).getNotification(AndroidPhone.NID_REPLY)
    private fun text(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    /** One mirrored turn: what set it off (a user row's meta, or none), then the agent's reply. */
    private suspend fun turn(reply: String, from: String?) {
        session.runEvent("run_started")
        if (from != null) db.chat().insert(ChatItem(kind = "user", text = "go", meta = from))
        db.chat().insert(ChatItem(kind = "agent", text = reply))
        session.runEvent("run_finished")
        session.telling!!.join()
    }

    @Test fun aCardOnlyAnswerToHimShowsTheCardHeader() = runBlocking {
        turn(card, "{}")
        assertEquals("Release is live: Version 3 deployed", text(posted()!!))
    }

    @Test fun proseWinsOverTheCardAndNoCodeShows() = runBlocking {
        turn("**Done.** See [the page](https://x.test).\n\n$card", "{}")
        assertEquals("Done. See the page.", text(posted()!!))
    }

    @Test fun anAnswerToHimWithNoWordsAtAllIsStillNotEmpty() = runBlocking {
        turn("```openui-lang\nroot = Card([])\n```", "{}")
        assertTrue(text(posted()!!).isNotBlank())
    }

    @Test fun nothingNewFromAnInternalTurnStaysQuiet() = runBlocking {
        turn("Nothing new.\n\n$card", helper)
        assertNull(posted())
        turn("**Nothing that needs you** right now.", null)
        assertNull(posted())
        turn(card, helper)
        assertNull("no prose, internal", posted())
    }

    @Test fun nothingNewAnsweringHimStillNotifies() = runBlocking {
        turn("Nothing new since this morning.", "{}")
        assertNotNull(posted())
    }

    @Test fun realNewsFromAnInternalTurnNotifies() = runBlocking {
        turn("The deploy failed.", helper)
        assertEquals("The deploy failed.", text(posted()!!))
        assertEquals(0, posted()!!.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        assertNull("the first of a burst may ring", posted()!!.group?.takeIf { it == "silent" })
    }

    @Test fun aBurstRingsOnceAndShowsTheNewest() = runBlocking {
        turn("First result.", helper)
        assertTrue(!quiet(posted()!!))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        turn("Second result.", helper)
        assertEquals("Second result.", text(posted()!!))
        assertTrue("replaced without ringing", quiet(posted()!!))
        assertEquals(1, shadowOf(nm).allNotifications.size)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        turn("Third result.", helper)
        assertTrue("two minutes on it may ring again", !quiet(posted()!!))
    }

    @Test fun hisOwnQuestionRingsEvenInsideABurst() = runBlocking {
        turn("A result.", helper)
        turn("Here is your answer.", "{}")
        assertTrue(!quiet(posted()!!))
    }

    /** setSilent(true) is carried as a group alert behaviour that leaves the child quiet. */
    private fun quiet(n: Notification) = n.group == "silent"
}
