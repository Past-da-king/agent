package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveLater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ayanda 5 Dec 2026: answer him at once; 4 Dec 2026: a requested outcome comes back once, in order, in full. */
class LiveLaterTest {

    @Test fun aFinishedResultIsKeptAndSaidOnlyWhenHeIsQuiet() {
        val l = LiveLater()
        assertTrue(l.offer("Sent the email to Thabo.", askedAt = 1_000, now = 4_000))
        assertEquals(1, l.waiting)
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

    @Test fun aResultHeHasMovedPastIsStillSaidOnceInOrder() {
        val l = LiveLater()
        l.userSpoke(now = 60_000)
        assertTrue(l.offer("Uploaded the file.", askedAt = 1_000, now = 600_000))
        assertEquals("About what you asked earlier: Uploaded the file.", l.due(quiet = true))
    }

    @Test fun theSameOutcomeTwiceIsSaidOnce() {
        val l = LiveLater()
        assertTrue(l.offer("Sent it.", 0, 10))
        assertFalse(l.offer("Sent it.", 0, 20))
        assertEquals("Sent it.", l.due(quiet = true))
        assertNull(l.due(quiet = true))
        assertEquals("duplicate", l.dropped.single().second)
    }

    @Test fun everyKeptOutcomeComesBackInOrder() {
        val l = LiveLater()
        l.offer("one done", 0, 10)
        l.offer("two done", 0, 20)
        l.offer("three done", 0, 30)
        assertEquals("one done", l.due(quiet = true))
        assertEquals("two done", l.due(quiet = true))
        assertEquals("three done", l.due(quiet = true))
        assertNull(l.due(quiet = true))
    }

    @Test fun aFreshResultIsNotCalledLate() {
        val l = LiveLater()
        l.userSpoke(now = 500)
        assertTrue(l.offer("Done: three invoices created.", askedAt = 1_000, now = 5_000))
        assertEquals("Done: three invoices created.", l.due(quiet = true))
    }
}
