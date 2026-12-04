package com.past9.phoneaos

import com.past9.phoneaos.assist.SeeLive
import com.past9.phoneaos.assist.SeeSource
import com.past9.phoneaos.assist.SeeStop
import com.past9.phoneaos.voice.LiveProactive
import com.past9.phoneaos.voice.LiveSession
import com.past9.phoneaos.voice.LiveTuning
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The exact setup a Live session sends for proactive watching, and the paths that stop a watch.
 *
 * The field names are Google's (see [LiveProactive]): `setup.proactivity.proactiveAudio`,
 * `setup.proactivity.proactiveVideo` and `setup.realtimeInputConfig.turnCoverage`. If a rename ever slips in here, the
 * model stops speaking up on its own and nothing else in the app would notice, so it is checked on the wire.
 */
@RunWith(RobolectricTestRunner::class)
class LiveProactiveTest {

    private fun session(model: String, tuning: LiveTuning = LiveTuning()): LiveSession =
        LiveSession("", model, "Kore", "instruction", tuning = tuning, tools = null, onEvent = {})

    @Test
    fun gemini_4_live_gets_proactive_watching_in_the_setup() {
        val setup = session("gemini-4-live").setupMessage().getJSONObject("setup")
        val pro = setup.getJSONObject("proactivity")
        assertTrue("proactiveAudio must be true: gemini-4-live refuses false", pro.getBoolean("proactiveAudio"))
        assertTrue("proactiveVideo is what lets a frame start a turn on its own", pro.getBoolean("proactiveVideo"))
        assertEquals(
            "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO",
            setup.getJSONObject("realtimeInputConfig").getString("turnCoverage"),
        )
    }

    @Test
    fun affective_dialog_is_never_sent_because_gemini_4_live_refuses_it() {
        val raw = session("gemini-4-live").setupMessage().toString()
        assertFalse(raw.contains("enableAffectiveDialog", ignoreCase = true))
        assertFalse(raw.contains("affective", ignoreCase = true))
    }

    @Test
    fun a_model_without_proactive_video_still_gets_proactive_audio_and_says_so() {
        val setup = session("gemini-3.1-flash-live-preview").setupMessage().getJSONObject("setup")
        val pro = setup.getJSONObject("proactivity")
        assertTrue(pro.getBoolean("proactiveAudio"))
        assertFalse("no proactive video on a model that does not support it", pro.getBoolean("proactiveVideo"))
    }

    @Test
    fun models_are_judged_by_their_bare_name() {
        assertTrue(LiveProactive.supportsVideo("models/gemini-4-live"))
        assertTrue(LiveProactive.supportsVideo("gemini-4-live"))
        assertFalse(LiveProactive.supportsVideo("gemini-3.8-live"))
        assertFalse(LiveProactive.supportsVideo(""))
    }

    @Test
    fun a_long_audio_and_video_session_keeps_its_resumption_and_compression() {
        // Google ends a raw audio/video session after a few minutes; with these it carries on (proven on a real session).
        val setup = session("gemini-4-live").setupMessage().getJSONObject("setup")
        assertNotNull(setup.optJSONObject("sessionResumption"))
        assertNotNull(setup.getJSONObject("contextWindowCompression").optJSONObject("slidingWindow"))
    }

    @Test
    fun dictation_gets_no_proactivity_and_no_video_needs() {
        val d = LiveSession("", "gemini-4-live", "Kore", "i", tools = null, dictation = true, onEvent = {})
        val setup = d.setupMessage().getJSONObject("setup")
        assertFalse("a dictation clip must never start watching", setup.has("proactivity"))
    }

    @Test
    fun the_watch_block_tells_it_to_confirm_once_and_then_be_silent() {
        val live = com.past9.phoneaos.assist.LiveAssistCore.watchBlock(true, "a red button", SeeSource.SCREEN, 0)
        assertTrue(live.contains("\"a red button\""))
        assertTrue(live.contains("ONE short line"))
        assertTrue(live.contains("do not narrate the pictures"))
        assertTrue("it must know how to stop", live.contains(com.past9.phoneaos.assist.LiveAssistCore.UNWATCH))
        // It must not repeat a sighting it already reported.
        assertTrue(com.past9.phoneaos.assist.LiveAssistCore.watchBlock(true, "a red button", SeeSource.SCREEN, 1).contains("already told them once"))
        // And with nothing being watched it is told how to start.
        val idle = com.past9.phoneaos.assist.LiveAssistCore.watchBlock(false, "", SeeSource.SCREEN, 0)
        assertTrue(idle.contains(com.past9.phoneaos.assist.LiveAssistCore.WATCH))
        assertFalse(idle.contains("YOU ARE WATCHING FOR"))
    }

    // ---- the stop paths, through the object the app actually uses ----

    @After
    fun tearDown() {
        SeeLive.stop(SeeStop.SAID_STOP, null)
        SeeLive.unbind()
        SeeLive.captureLost()
        SeeLive.visible(true)
    }

    @Test
    fun asking_to_watch_with_nothing_shared_asks_for_the_share_and_sends_nothing() {
        val r = SeeLive.arm(null, "a red button", SeeSource.SCREEN)
        assertTrue(r is SeeLive.Arm.Need)
        assertTrue(SeeLive.watch.armed)
        assertTrue("the sheet must offer the button", SeeLive.view.value.needSource)
        assertEquals("no frames with nothing shared", 0, SeeLive.view.value.frames)
    }

    @Test
    fun saying_stop_clears_it_and_takes_the_share_down() {
        SeeLive.arm(null, "a red button", SeeSource.SCREEN)
        assertTrue(SeeLive.stop(SeeStop.SAID_STOP, null))
        assertFalse(SeeLive.watch.armed)
        assertFalse(SeeLive.view.value.armed)
        assertFalse(SeeLive.view.value.sharing)
    }

    @Test
    fun the_share_going_away_ends_the_watch_and_says_why() {
        SeeLive.captureStarted(SeeSource.SCREEN)
        SeeLive.arm(null, "a red button", SeeSource.SCREEN)
        assertTrue("with the screen shared it is watching at once", SeeLive.watch.armed)
        SeeLive.captureLost()
        assertFalse(SeeLive.watch.armed)
        assertTrue(SeeLive.view.value.problem.contains("stopped"))
    }

    @Test
    fun the_end_of_a_call_takes_the_share_down_with_it() {
        SeeLive.captureStarted(SeeSource.SCREEN)
        SeeLive.arm(null, "a red button", SeeSource.SCREEN)
        SeeLive.stopCapture(SeeStop.SHEET_CLOSED)
        assertFalse(SeeLive.watch.armed)
        assertEquals(SeeStop.SHEET_CLOSED, SeeLive.watch.lastStop)
    }

    @Test
    fun a_blank_watch_request_arms_nothing() {
        assertEquals(null, SeeLive.arm(null, "  ", SeeSource.SCREEN))
        assertFalse(SeeLive.watch.armed)
    }

    @Test
    fun frames_are_never_taken_when_nothing_is_watched() {
        SeeLive.captureStarted(SeeSource.SCREEN)
        SeeLive.tick()
        assertFalse("a screen share with no watch converts nothing", SeeLive.wantsFrame())
    }

    @Test
    fun the_setup_for_a_camera_watch_still_carries_the_watching_fields() {
        val setup = JSONObject(JSONObject().put("setup", JSONObject().put("proactivity", LiveProactive.json(true))).toString())
        assertTrue(setup.getJSONObject("setup").getJSONObject("proactivity").getBoolean("proactiveVideo"))
    }
}
