package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveSight
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen-honesty rules from Ayanda's 5 Dec 2026 call: never describe a screen you are not being shown. */
class LiveSightTest {

    @Test fun aFrameIsFreshForTwoAndAHalfSeconds() {
        val s = LiveSight()
        s.frame(now = 10_000)
        assertTrue(s.fresh(11_000))
        assertTrue(s.fresh(12_500))
        assertFalse(s.fresh(12_600))
    }

    @Test fun withNothingSharedItSaysSo() {
        val n = LiveSight().note(now = 1_000, screenShared = false, audioShared = false)
        assertTrue(n.contains("no picture"))
        assertTrue(n.contains("never guess"))
    }

    @Test fun sharingOnButNoFrameYetIsNotAPicture() {
        val n = LiveSight().note(now = 1_000, screenShared = true, audioShared = true)
        assertTrue(n.contains("no frame has reached you"))
        assertTrue(n.contains("do not guess"))
    }

    @Test fun aStaleFrameIsNamedAsStaleAndEarlierClaimsAreNotRepeated() {
        val s = LiveSight()
        s.frame(now = 1_000)
        val n = s.note(now = 9_000, screenShared = true, audioShared = false)
        assertTrue(n.contains("No fresh frame"))
        assertTrue(n.contains("8 s old"))
        assertTrue(n.contains("Never repeat"))
    }

    @Test fun aFreshFrameIsWhatMayBeDescribed() {
        val s = LiveSight()
        s.frame(now = 1_000)
        val n = s.note(now = 1_400, screenShared = true, audioShared = true)
        assertTrue(n.contains("fresh screen frame"))
        assertTrue(n.contains("400 ms"))
        assertTrue(n.contains("only what is in that frame"))
    }

    @Test fun stoppingTheShareForgetsTheLastFrame() {
        val s = LiveSight()
        s.frame(now = 1_000)
        s.stopped()
        assertFalse(s.fresh(1_100))
        assertTrue(s.note(1_100, screenShared = true, audioShared = false).contains("no frame has reached you"))
    }
}
