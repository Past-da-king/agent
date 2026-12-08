package com.past9.phoneaos

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.NoteRows
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.remote.Background
import com.past9.phoneaos.remote.FileCards
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.system.ChatOnScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * A notification is never the only copy of a message (7 Dec 2026).
 *
 * Ayanda got "The first Android test build is ready for you to try: LondaCorp Site Diary 1.3.8" as a notification and
 * it was nowhere in his chat: a background run sent it with notify_user, and a notification wrote no row. So the shade
 * held the only copy of a message he then could not find.
 *
 * Now the words are a message in the chat first (visible, never folded away as background), the notification points at
 * that row, and a file the agent sends gets a card in the chat instead of only a line in Downloads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteInChatTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val phone by lazy { AndroidPhone(app) }
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        ChatOnScreen.resumed = false
        ChatOnScreen.route = "home"
        nm.cancelAll()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = AppDb.inMemory(app)
        settings = SettingsStore(app)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Ayanda")
    }

    private fun runtime(provider: LlmProvider) =
        AgentRuntime(app, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { provider })

    private fun posted(): List<Notification> = shadowOf(nm).allNotifications.toList()

    /** The chat row a notification opens, when it says which one (0 = it opens the chat at the end). */
    private fun opens(n: Notification): Long {
        val intent = shadowOf(n.contentIntent).savedIntent
        assertEquals("a note opens the conversation", "chat", intent.getStringExtra("open"))
        return intent.getLongExtra("item", 0L)
    }

    @Test fun aNoteFromABackgroundRunIsAMessageInTheChat() = runBlocking {
        val rt = runtime(ScriptedProvider(
            call("notify_user", JSONObject().put("title", "Site Diary 1.3.8").put("body", "The first Android test build is ready for you to try.")),
            say("Sent it."),
        ))
        rt.send("build the diary apk")
        withTimeout(20_000) { rt.awaitIdle() }

        val note = db.chat().all().first().firstOrNull { it.kind == "agent" && it.text.contains("first Android test build") }
        assertNotNull("the note is a message in the chat, not only a notification", note)
        assertEquals("Site Diary 1.3.8\n\nThe first Android test build is ready for you to try.", note!!.text)
        assertFalse("it is drawn in the conversation, never folded away as background",
            Background.of(note.kind, note.text, note.meta))

        // And the notification that rang points at that very row.
        val noteNotification = posted().firstOrNull { it.contentIntent != null && opens(it) == note.id }
        assertNotNull("a notification rang for the note, and it opens the chat at the message", noteNotification)
    }

    @Test fun theSameWordsAreNotWrittenTwice() = runBlocking {
        val id = NoteRows.write(db, "Build ready", "The diary APK is ready.")
        val again = NoteRows.write(db, "Build ready", "The diary APK is ready.")
        assertEquals("a second notify of the same words is the same message", id, again)
        assertEquals(1, db.chat().all().first().count { it.kind == "agent" })
    }

    @Test fun aNoteWithOnlyATitleOrOnlyABodyStillReads() {
        assertEquals("Build ready", NoteRows.text("Build ready", ""))
        assertEquals("The APK is ready.", NoteRows.text("", "The APK is ready."))
        assertEquals("Same", NoteRows.text("Same", "Same"))
        assertEquals("", NoteRows.text(" ", " "))
    }

    @Test fun theNotificationOpensTheChatAtTheMessage() = runBlocking {
        val row = NoteRows.write(db, "Two invoices out", "Mnambithi and LondaCorp.")
        assertNotNull(row)
        phone.notifyAt("Two invoices out", "Mnambithi and LondaCorp.", row!!)
        val n = posted().firstOrNull { it.contentIntent != null } ?: error("nothing was posted")
        assertEquals("the chat, at that row", row, opens(n))
        assertTrue("it clears itself when tapped", n.flags and Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test fun aFileTheAgentSendsIsACardInTheChat() = runBlocking {
        val source = File(app.cacheDir, "incoming/diary-1.3.8.apk").apply { parentFile?.mkdirs(); writeText("APK") }
        val kept = FileCards.copy(app, "diary-1.3.8.apk", source)
        assertTrue("the phone keeps its own copy", kept.exists() && kept.readText() == "APK")

        val id = FileCards.added(db, kept, "diary-1.3.8.apk", "application/vnd.android.package-archive", "impetix")
        assertNotNull(id)
        val row = db.chat().all().first().first { it.id == id!! }
        assertEquals("activity", row.kind)
        val meta = JSONObject(row.meta)
        assertEquals("the chat draws this as a file card", kept.absolutePath, meta.optString("file"))
        assertEquals("impetix", meta.optString("from"))
        assertTrue("the computer has no such row, so a full read must keep it", FileCards.keptLocal(db).contains(id!!))
        // Not a background row: the card is in the conversation.
        assertFalse(Background.of(row.kind, row.text, row.meta))
    }
}
