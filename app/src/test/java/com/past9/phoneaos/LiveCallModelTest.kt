package com.past9.phoneaos

import com.past9.phoneaos.voice.LiveAuth
import com.past9.phoneaos.voice.LiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The model a call USED is written into the finished call, so the next real call on his phone proves which model answered
 * (gemini-4-live) instead of leaving it to be inferred from a version number.
 */
@RunWith(RobolectricTestRunner::class)
class LiveCallModelTest {

    private fun session(model: String) = LiveSession("", model, "Kore", "instruction", tools = null, onEvent = {})

    @Test
    fun a_finished_calls_record_carries_the_model() {
        val rec = LiveAuth.record(1_000, 61_000, listOf(Triple("in", "hello", 1_000)), "gemini-4-live")
        assertEquals("gemini-4-live", rec.getString("model"))
        assertEquals(60_000L, rec.getLong("durationMs"))
        assertEquals(1, rec.getJSONArray("lines").length())
    }

    @Test
    fun the_call_row_meta_carries_the_model_too() {
        val rec = LiveAuth.record(1_000, 2_000, emptyList(), "gemini-4-live")
        val meta = LiveAuth.callMeta(rec, "abc")
        assertEquals("gemini-4-live", meta.getString("model"))
        assertTrue(meta.getBoolean("call"))
        assertTrue(meta.getBoolean("live"))
        assertEquals("abc", meta.getString("session"))
    }

    @Test
    fun a_blank_model_still_makes_a_record_without_inventing_one() {
        val rec = LiveAuth.record(1, 2, emptyList())
        assertEquals("", rec.getString("model"))
        assertEquals("", LiveAuth.callMeta(rec, "s").getString("model"))
    }

    @Test
    fun a_session_reports_the_model_it_actually_used() {
        val s = session("gemini-3.1-flash-live-preview")
        assertEquals("gemini-3.1-flash-live-preview", s.modelUsed)
        // The computer's token names the model it minted: that is the one that answered, so that is what is kept.
        s.connectTo("wss://example.invalid", "gemini-4-live", "")
        assertEquals("gemini-4-live", s.modelUsed)
    }

    @Test
    fun a_token_that_names_no_model_keeps_the_one_asked_for() {
        val s = session("gemini-4-live")
        s.connectTo("wss://example.invalid", "", "Kore")
        assertEquals("gemini-4-live", s.modelUsed)
    }

    @Test
    fun the_record_round_trips_through_the_meta_the_chat_stores() {
        // The row the chat writes: the same model, so a call made here and one saved on the computer agree.
        val rec = LiveAuth.record(10, 20, emptyList(), "gemini-4-live")
        val meta = LiveAuth.callMeta(rec, "s")
        assertEquals(rec.getString("model"), meta.getString("model"))
    }
}
