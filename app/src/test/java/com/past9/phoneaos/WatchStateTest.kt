package com.past9.phoneaos

import com.past9.phoneaos.assist.SeeSource
import com.past9.phoneaos.assist.SeeStats
import com.past9.phoneaos.assist.SeeStop
import com.past9.phoneaos.assist.WatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "watch for" state machine and every way a watch ends. He asked for this once ("when you see X, tell me"), so the
 * rules that matter are: never armed on nothing, never says the same sighting twice, and always stoppable.
 */
class WatchStateTest {

    @Test
    fun starts_with_nothing_watched() {
        val w = WatchState()
        assertFalse(w.armed)
        assertEquals("", w.condition)
    }

    @Test
    fun watching_for_what_he_said() {
        val w = WatchState()
        assertTrue(w.arm("a red button", SeeSource.SCREEN, 1_000))
        assertTrue(w.armed)
        assertEquals("a red button", w.condition)
        assertEquals(SeeSource.SCREEN, w.source)
        assertEquals(1_000, w.since)
    }

    @Test
    fun a_blank_condition_is_refused_so_it_never_watches_nothing() {
        val w = WatchState()
        assertFalse(w.arm("   ", SeeSource.SCREEN, 1_000))
        assertFalse(w.armed)
        assertFalse(w.arm("", SeeSource.CAMERA, 2_000))
        assertFalse(w.armed)
    }

    @Test
    fun asking_for_something_else_replaces_the_old_one() {
        val w = WatchState()
        w.arm("a red button", SeeSource.SCREEN, 1_000)
        w.spoke(2_000)
        w.arm("the petrol light", SeeSource.SCREEN, 3_000)
        assertEquals("the petrol light", w.condition)
        assertEquals("a new condition has not been seen yet", 0, w.caught)
        assertFalse(w.spoken)
    }

    @Test
    fun the_same_condition_again_keeps_what_it_has_seen() {
        val w = WatchState()
        w.arm("a red button", SeeSource.SCREEN, 1_000)
        w.spoke(2_000)
        w.arm("a red button", SeeSource.SCREEN, 3_000)
        assertEquals(1, w.caught)
    }

    @Test
    fun it_speaks_once_and_does_not_repeat_the_same_sighting() {
        val w = WatchState(repeatQuietMs = 30_000)
        w.arm("a red button", SeeSource.SCREEN, 0)
        assertTrue("the first sighting counts", w.spoke(1_000))
        assertFalse("saying it again a second later is not a new catch", w.spoke(2_000))
        assertFalse(w.spoke(20_000))
        assertEquals(1, w.caught)
        // It went away and came back long after: that is worth saying again.
        assertTrue(w.spoke(60_000))
        assertEquals(2, w.caught)
    }

    @Test
    fun a_catch_before_it_has_said_anything_is_not_a_repeat() {
        val w = WatchState(repeatQuietMs = 30_000)
        w.arm("x", SeeSource.SCREEN, 0)
        assertTrue(w.spoke(500))
        assertEquals(1, w.caught)
        assertEquals(500L, w.lastCaughtAt)
        assertTrue(w.spoken)
    }

    @Test
    fun saying_stop_ends_it() {
        val w = WatchState()
        w.arm("a red button", SeeSource.SCREEN, 1_000)
        assertTrue(w.stop(SeeStop.SAID_STOP, 2_000))
        assertFalse(w.armed)
        assertEquals("", w.condition)
        assertEquals(SeeStop.SAID_STOP, w.lastStop)
        assertFalse("a second stop does nothing", w.stop(SeeStop.SAID_STOP, 3_000))
    }

    @Test
    fun closing_the_sheet_ends_it() {
        val w = WatchState()
        w.arm("a red button", SeeSource.SCREEN, 1_000)
        assertTrue(w.stop(SeeStop.SHEET_CLOSED, 2_000))
        assertFalse(w.armed)
        assertEquals(SeeStop.SHEET_CLOSED, w.lastStop)
    }

    @Test
    fun losing_the_pictures_ends_it() {
        val w = WatchState()
        w.arm("a red button", SeeSource.SCREEN, 1_000)
        assertTrue(w.stop(SeeStop.SOURCE_LOST, 2_000))
        assertFalse(w.armed)
        assertEquals(SeeStop.SOURCE_LOST, w.lastStop)
    }

    @Test
    fun nothing_is_counted_once_it_has_stopped() {
        val w = WatchState()
        w.arm("a red button", SeeSource.SCREEN, 1_000)
        w.stop(SeeStop.SAID_STOP, 2_000)
        assertFalse("a stale frame must not count as a catch after stop", w.spoke(3_000))
        assertEquals(0, w.caught)
    }

    @Test
    fun a_camera_watch_remembers_where_it_looks() {
        val w = WatchState()
        w.arm("the cat", SeeSource.CAMERA, 1_000)
        assertEquals(SeeSource.CAMERA, w.source)
    }

    @Test
    fun stats_count_frames_bytes_and_the_frame_it_answered_on() {
        val s = SeeStats()
        s.looked(); s.sent(1_000, 30_000)
        s.looked(); s.sent(2_000, 30_000)
        assertEquals(2, s.looks)
        assertEquals(2, s.frames)
        assertEquals(60_000L, s.bytes)
        s.spoke()
        assertEquals(1, s.answered)
        assertEquals("it answered on the second frame", 2, s.answeredOnFrame)
        assertEquals("60 KB in one second is 3.6 MB a minute", 3_600_000L, s.bytesPerMinute())
    }

    @Test
    fun bytes_per_minute_is_zero_until_there_is_a_span() {
        val s = SeeStats()
        assertEquals(0L, s.bytesPerMinute())
        s.sent(1_000, 1_000)
        assertEquals(0L, s.bytesPerMinute())
    }

    @Test
    fun a_new_watch_resets_the_counters() {
        val s = SeeStats()
        s.sent(1_000, 5_000); s.spoke()
        s.reset()
        assertEquals(0, s.frames); assertEquals(0L, s.bytes); assertEquals(0, s.answered); assertEquals(0, s.answeredOnFrame)
    }
}
