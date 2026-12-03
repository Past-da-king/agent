package com.past9.phoneaos

import com.past9.phoneaos.assist.SeeGovernor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The frame-rate governor: the Live API takes at most one video frame a second and proactive video bills per frame, so
 * what this decides IS the data bill. Every rule is checked here; SeeService only converts what it is told to.
 */
class SeeGovernorTest {

    @Test
    fun nothing_armed_means_no_frames_and_no_looks() {
        val g = SeeGovernor()
        assertFalse(g.lookDue(1_000, armed = false, visible = true, battery = 80, charging = false))
        assertFalse(g.send(armed = false, changed = true, now = 1_000, lastSentAt = -1L, battery = 80, charging = false))
    }

    @Test
    fun screen_off_or_not_visible_takes_no_looks() {
        val g = SeeGovernor()
        assertFalse(g.lookDue(1_000, armed = true, visible = false, battery = 80, charging = false))
    }

    @Test
    fun armed_and_visible_looks_once_a_second_and_never_faster() {
        val g = SeeGovernor()
        assertTrue(g.lookDue(1_000, armed = true, visible = true, battery = 80, charging = false))
        g.looked(1_000, changed = true)
        assertFalse("900 ms later is under the 1 fps the API allows", g.lookDue(1_900, true, true, 80, false))
        assertTrue(g.lookDue(2_000, true, true, 80, false))
    }

    @Test
    fun a_changed_picture_goes_at_the_api_maximum_one_per_second() {
        val g = SeeGovernor()
        g.looked(1_000, changed = true)
        assertTrue(g.send(true, changed = true, now = 1_000, lastSentAt = -1L, battery = 80, charging = false))
        assertFalse("two frames inside a second would break the 1 fps cap", g.send(true, true, 1_400, 1_000, 80, false))
        assertTrue(g.send(true, true, 2_000, 1_000, 80, false))
    }

    @Test
    fun a_still_screen_is_not_sent_again_and_again() {
        val g = SeeGovernor()
        var now = 0L
        g.looked(now, changed = true)
        // Six still looks: the first few are dropped outright, not even a keepalive.
        repeat(5) { now += 1_000; g.looked(now, changed = false) }
        assertFalse("a still screen inside the keepalive window must cost nothing", g.send(true, false, now, 1_000, 80, false))
    }

    @Test
    fun a_still_screen_still_gets_one_keepalive_so_the_model_keeps_the_scene() {
        val g = SeeGovernor()
        var now = 0L
        g.looked(now, changed = true)
        repeat(9) { now += 1_000; g.looked(now, changed = false) }
        // Nine still looks have passed and eight seconds since the last frame went out: one goes, then quiet again.
        assertTrue(g.send(true, false, now, 1_000, 80, false))
        assertFalse(g.send(true, false, now + 1_000, now, 80, false))
    }

    @Test
    fun low_battery_thins_the_frames_out() {
        val g = SeeGovernor()
        g.looked(1_000, changed = true)
        assertFalse("10% and not charging: not a frame a second", g.send(true, true, 2_000, 1_000, battery = 10, charging = false))
        assertTrue("four seconds after the last one is allowed at 10%", g.send(true, true, 5_000, 1_000, battery = 10, charging = false))
        // Charging again: the normal 1 fps cap applies, so 0.5 s is still refused and 1.1 s is allowed.
        assertFalse(g.send(true, true, 5_500, 5_000, battery = 10, charging = true))
        assertTrue("charging: back to the normal rate", g.send(true, true, 6_100, 5_000, battery = 10, charging = true))
    }

    @Test
    fun a_charge_level_of_minus_one_never_disables_the_frames() {
        // The battery broadcast can be unreadable (-1) on a fresh boot; that must not look like an empty battery.
        val g = SeeGovernor()
        g.looked(1_000, changed = true)
        assertTrue(g.send(true, true, 2_000, 1_000, battery = -1, charging = false))
    }

    @Test
    fun a_new_watch_starts_clean() {
        val g = SeeGovernor()
        g.looked(1_000, changed = false)
        g.reset()
        assertEquals(0, g.stills())
        assertTrue(g.lookDue(1_000, true, true, 80, false))
    }
}
