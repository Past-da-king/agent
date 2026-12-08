package com.past9.phoneaos

import com.past9.phoneaos.voice.SelfHeard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The belt to the gate: a "user" line that is really the agent's own words coming back never becomes his line, his
 * turn, or context. Taken word for word from session live-d5e8f85b-d09 (5 Dec 2026), where exactly this loop filled a
 * call: AGENT "I'm listening, go ahead." then YOU "Go ahead."; AGENT "I'm right here." then YOU "I'm right here.";
 * AGENT "Just let me know whenever you're ready" then YOU "Just let me know."; AGENT "Got it, I saw your message" then
 * YOU "Got it.".
 */
class SelfHeardTest {

    private val t0 = 1_800_000_000_000L

    private fun session(vararg lines: String): SelfHeard {
        val s = SelfHeard()
        lines.forEachIndexed { i, l -> s.agentSaid(l, t0 + i * 1_000L) }
        return s
    }

    @Test
    fun theExactLoopFromTheRealCallIsDropped() {
        val s = session(
            "I'll check the remaining guide coverage",
            "I'm listening, go ahead.",
            "Still here if you need anything, but otherwise just let me know.",
            "I'm right here.",
            "Just let me know whenever you're ready",
            "Always here when you need me.",
            "Got it, I saw your message",
        )
        val at = t0 + 7_000L
        assertTrue("Go ahead.", s.isOwnVoice("Go ahead.", at))
        assertTrue("I'm right here.", s.isOwnVoice("I'm right here.", at))
        assertTrue("Just let me know.", s.isOwnVoice("Just let me know.", at))
        assertTrue("Always here when you need me.", s.isOwnVoice("Always here when you need me.", at))
        assertTrue("Got it.", s.isOwnVoice("Got it.", at))
        assertTrue("anything, but", s.isOwnVoice("anything, but", at))
        assertTrue("I'll check the", s.isOwnVoice("I'll check the", at))
        assertTrue("guide coverage", s.isOwnVoice("guide coverage", at))
    }

    @Test
    fun hisOwnWordsPass() {
        val s = session("I'm listening, go ahead.", "Got it, I saw your message", "Just checking in, standing")
        val at = t0 + 5_000L
        assertFalse(s.isOwnVoice("Ayanda", at))
        assertFalse(s.isOwnVoice("Yes", at))
        assertFalse(s.isOwnVoice("No", at))
        assertFalse(s.isOwnVoice("Stop", at))
        assertFalse(s.isOwnVoice("What's the balance on the LondaCorp account", at))
        assertFalse(s.isOwnVoice("Send that quote to Mnambithi today", at))
        assertFalse(s.isOwnVoice("Get the helpers going on the finance guides", at))
    }

    @Test
    fun aShortAnswerOnlyGoesWhenItIsTheWholeLine() {
        val s = session("Okay.")
        val at = t0 + 1_000L
        assertTrue("word for word is the echo", s.isOwnVoice("Okay.", at))
        val other = session("Okay, I'll start on the guides now.")
        assertFalse("a one-word answer is his", other.isOwnVoice("Okay", at))
    }

    @Test
    fun anOldLineNoLongerMatches() {
        val s = session("I'm right here.")
        assertFalse(s.isOwnVoice("I'm right here.", t0 + 31_000L))
        assertTrue(s.isOwnVoice("I'm right here.", t0 + 29_000L))
    }

    @Test
    fun countsWhatItDid() {
        val s = session("I'm right here.")
        val at = t0 + 1_000L
        s.isOwnVoice("I'm right here.", at)
        s.isOwnVoice("Open the LondaCorp payroll page", at)
        assertTrue(s.dropped == 1)
        assertTrue(s.kept == 1)
    }
}
