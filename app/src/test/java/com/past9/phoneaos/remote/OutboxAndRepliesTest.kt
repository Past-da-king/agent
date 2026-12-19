package com.past9.phoneaos.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His messages wait in the phone's database until a computer has them (a killed app used to lose them while the bubble
 * looked sent), and replies ring from the rows themselves, once each (8 Dec 2026 audit).
 */
class OutboxAndRepliesTest {
    private val now = 1_795_000_000_000L

    @Test fun theEchoRowCarriesEverythingNeededToSendItAgainWithTheSameId() {
        val ids = RemoteIds()
        val echo = Outbox.echo("abcd-1", "Order the paper", now, listOf("/cache/p.jpg"), listOf("/cache/plan.pdf"), "take-7", ids)
        val e = Outbox.entry(echo.meta)
        assertNotNull(e)
        assertEquals("abcd-1", e!!.sendId); assertEquals(now, e.sentAt); assertEquals("Order the paper", e.text)
        assertEquals(listOf("/cache/p.jpg"), e.images); assertEquals(listOf("/cache/plan.pdf"), e.files); assertEquals("take-7", e.takeId)
        assertEquals("the computer's row for this send lands on the same line", "send-abcd-1", ids.remote(echo.id))
        assertEquals(Outbox.State.SENDING, Outbox.state(echo.meta))
        assertEquals("the bubble names the file, not the phone's path", "plan.pdf", JSONObject(echo.meta).getJSONArray("files").getString(0))
    }

    @Test fun aBubbleReadsSendingThenNotSentThenSendingAgainThenNothing() {
        val meta = Outbox.echo("x", "hi", now, emptyList(), emptyList(), null, RemoteIds()).meta
        val failed = Outbox.failed(meta, "None of your computers answered for 10 minutes")
        assertEquals(Outbox.State.FAILED, Outbox.state(failed))
        assertEquals("x", Outbox.entry(failed)!!.sendId)
        val again = Outbox.retrying(failed)
        assertEquals(Outbox.State.SENDING, Outbox.state(again))
        val done = Outbox.delivered(again)
        assertEquals(Outbox.State.NONE, Outbox.state(done))
        assertFalse(JSONObject(done).optBoolean("pending"))
        assertEquals("send-x", JSONObject(done).getString("rid"))
    }

    @Test fun theComputersOwnRowEndsTheOutboxEntry() {
        val ids = RemoteIds()
        val echo = Outbox.echo("abcd-2", "hi", now, emptyList(), emptyList(), null, ids)
        val real = RemoteRows.chat(JSONObject().put("id", "send-abcd-2").put("createdAt", now).put("kind", "user").put("text", "hi").put("meta", "{}"), ids)
        assertEquals(echo.id, real.id)
        assertNull("the real row carries no outbox entry, so it is never sent again", Outbox.entry(real.meta))
    }

    @Test fun serverEchoKeepsSentAttachmentsAndRemovesOutbox() {
        val ids = RemoteIds()
        val echo = Outbox.echo("abcd-3", "", now, listOf("/private/photo.jpg"), listOf("/private/clip.mp4"), null, ids)
        val server = RemoteRows.chat(JSONObject().put("id", "send-abcd-3").put("createdAt", now).put("kind", "user").put("text", "").put("meta", "{\"attachments\":[{\"path\":\"/server/photo.jpg\",\"mime\":\"image/jpeg\"},{\"path\":\"/server/clip.mp4\",\"mime\":\"video/mp4\"}]}"), ids)
        val merged = JSONObject(RemoteRows.mergeSentMedia(server.meta, echo.meta))
        assertEquals("/private/photo.jpg", merged.getJSONArray("images").getString(0))
        assertEquals("clip.mp4", merged.getJSONArray("files").getString(0))
        assertNull(Outbox.entry(merged.toString()))
        assertEquals(merged.toString(), RemoteRows.mergeSentMedia(merged.toString(), merged.toString()))
    }

    @Test fun onlyAFreshEntryThatDidNotGiveUpGoesAgainByItself() {
        val e = Outbox.entry(Outbox.echo("a", "hi", now, emptyList(), emptyList(), null, RemoteIds()).meta)!!
        assertTrue(Outbox.resendsByItself(e, now + 60_000))
        assertFalse("a day old: he decides", Outbox.resendsByItself(e, now + Outbox.AUTO_RESEND_MS + 1))
        assertFalse("it gave up: he taps", Outbox.resendsByItself(e.copy(failed = "no"), now + 1))
    }

    @Test fun aMessageThatFoundNoSignalLeavesByItselfWhenTheLinkIsBack() {
        val e = Outbox.entry(Outbox.echo("b", "hi", now, emptyList(), emptyList(), null, RemoteIds()).meta)!!
        val offline = e.copy(failed = SendFlow.NO_BRAIN)
        assertTrue(Outbox.waitsForSignal(offline))
        assertTrue("no computer answered: it goes again on the next link", Outbox.resendsByItself(offline, now + 3_600_000))
        assertFalse("still a day at most", Outbox.resendsByItself(offline, now + Outbox.AUTO_RESEND_MS + 1))
        assertFalse("a computer refused it: he decides", Outbox.waitsForSignal(e.copy(failed = "Disk full")))
    }

    @Test fun aFetchedFileTakesItsNameFromTheAddress() {
        assertEquals("Agent-0.15.132.apk", UrlReceives.nameFrom("https://github.com/x/y/releases/download/v1/Agent-0.15.132.apk?raw=1"))
        assertEquals("My file.pdf", UrlReceives.nameFrom("https://h.example/a/My%20file.pdf"))
        assertEquals("out_app.apk", UrlReceives.nameFrom("/home/impetix/out/out:app.apk"))
        assertTrue(UrlReceives.isLinkedPath("/home/impetix/out/Agent.apk"))
        assertFalse(UrlReceives.isLinkedPath("https://example.com/a.apk"))
    }

    @Test fun onlyHisMainAgentsRepliesRing() {
        assertTrue(ReplyRows.isReply("agent", "The invoice is out.", "{}"))
        assertTrue(ReplyRows.isReply("agent", "Done.", """{"chat":"main"}"""))
        assertFalse("his own message", ReplyRows.isReply("user", "hi", "{}"))
        assertFalse("nothing said", ReplyRows.isReply("agent", " ", "{}"))
        assertFalse("a project chat", ReplyRows.isReply("agent", "Built.", """{"chat":"pc1"}"""))
        assertFalse("a helper's words", ReplyRows.isReply("agent", "Step done", """{"helper":"h1"}"""))
        assertFalse("a project's report into the chat", ReplyRows.isReply("agent", "From project X", """{"visibility":"background","via":{"from":"project","name":"X"}}"""))
        assertFalse("a helper step row", ReplyRows.isReply("helper", "Working", "{}"))
        assertEquals("send-1", ReplyRows.key("send-1", 5))
        assertEquals("local:5", ReplyRows.key("", 5))
    }

    @Test fun aReplyRingsOnceAcrossRestartsAndTheListStaysSmall() {
        var disk: String? = null
        val a = RungReplies({ disk }, { disk = it }, max = 3)
        assertTrue(a.mark(listOf("r1", "r2")))
        assertFalse("already rung", a.mark(listOf("r1")))
        val b = RungReplies({ disk }, { disk = it }, max = 3)
        assertTrue("read back after a restart", b.has("r2"))
        b.mark(listOf("r3", "r4"))
        assertFalse("the oldest goes once there are too many", b.has("r1"))
        assertTrue(b.has("r4"))
    }
}
