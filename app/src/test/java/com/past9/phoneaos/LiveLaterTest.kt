package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveLater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ayanda, 5 Dec 2026: Live must answer him straight away and the agent's later result must not arrive as an injection. */
class LiveLaterTest {

    @Test fun aFinishedResultIsKeptAndSaidOnlyWhenHeIsQuiet() {
        val l = LiveLater()
        assertTrue(l.offer("Sent the email to Thabo.", askedAt = 1_000, now = 4_000))
        assertTrue(l.waiting == 1)
        assertNull("never while he is speaking", l.due(quiet = false))
        assertEquals("Sent the email to Thabo.", l.due(quiet = true))
    }

    @Test fun progressChatterIsNeverSaid() {
        val l = LiveLater()
        assertFalse(l.offer("On it.", 1_000, 2_000))
        assertFalse(l.offer("Still working on it", 1_000, 2_000))
        assertFalse(l.offer("Queued behind the other job", 1_000, 2_000))
        assertFalse(l.offer("", 1_000, 2_000))
        assertEquals(4, l.dropped.size)
        assertTrue(l.dropped.all { it.second == "progress" })
    }

    @Test fun aResultHeHasMovedPastIsDropped() {
        val l = LiveLater()
        l.userSpoke(now = 60_000)                       // he asked something else after handing this off
        assertFalse(l.offer("Uploaded the file.", askedAt = 1_000, now = 120_000))
        assertEquals("stale", l.dropped.single().second)
        assertNull(l.due(quiet = true))
    }

    @Test fun aBlockerStillGetsThroughAndSaysWhatItBelongsTo() {
        val l = LiveLater()
        l.userSpoke(now = 60_000)
        assertTrue(l.offer("I can't send it: the mailbox is not connected.", askedAt = 1_000, now = 120_000))
        assertEquals("About what you asked earlier: I can't send it: the mailbox is not connected.", l.due(quiet = true))
    }

    @Test fun aFreshResultIsNotCalledLate() {
        val l = LiveLater()
        l.userSpoke(now = 500)
        assertTrue(l.offer("Done: three invoices created.", askedAt = 1_000, now = 5_000))
        assertEquals("Done: three invoices created.", l.due(quiet = true))
    }

    @Test fun onlyTheNewestFewAreKeptInOrder() {
        val l = LiveLater(max = 2)
        l.offer("one done", 0, 10)
        l.offer("two done", 0, 20)
        l.offer("three done", 0, 30)
        assertEquals("over the cap", l.dropped.single().second)
        assertEquals("two done", l.due(quiet = true))
        assertEquals("three done", l.due(quiet = true))
        assertNull(l.due(quiet = true))
    }
}

/** The hand-off acknowledgement must exist on its own, so the call can send it before it asks the computer. */
class LiveTurnTest {

    @org.junit.Test fun theAcknowledgementSaysStartedAndNeverWait() {
        val ack = com.past9.phoneaos.assist.LiveTurn.startAck()
        org.junit.Assert.assertEquals("started", ack.optString("status"))
        org.junit.Assert.assertTrue(ack.optString("note").contains("never wait"))
    }

    @org.junit.Test fun aFailureIsSaidAndASentNoteIsNot() {
        org.junit.Assert.assertEquals("Couldn't reach the computer: timeout",
            com.past9.phoneaos.assist.LiveTurn.laterText("failed", "Couldn't reach the computer: timeout", "", ""))
        org.junit.Assert.assertEquals("Sent it.",
            com.past9.phoneaos.assist.LiveTurn.laterText("sent", "", "the result comes later", "Sent it."))
        org.junit.Assert.assertEquals("", com.past9.phoneaos.assist.LiveTurn.laterText("sent", "", "", ""))
    }
}
