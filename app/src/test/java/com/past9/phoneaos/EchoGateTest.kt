package com.past9.phoneaos

import com.past9.phoneaos.voice.EchoGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 5 Dec 2026, on the loudspeaker: the agent heard itself, Gemini Live called it a user turn and the model answered
 * itself in a loop (session live-d5e8f85b-d09: 10 of 11 "you" rows were fragments of the agent's own line). The old
 * [com.past9.phoneaos.voice.EchoGuard] only fired on a near perfect copy of what was played, which a real speaker and
 * a real microphone never produce, so every echoed chunk went to the model.
 *
 * These are the rules that have to hold on real hardware: echo is held, his voice always gets in on its first loud
 * chunk, and with nothing of ours playing nothing is touched.
 */
class EchoGateTest {

    private val rate = 16_000

    private fun voice(n: Int, amp: Double, freq: Double = 190.0): ByteArray {
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            val v = sin(2 * PI * freq * t) * 0.6 + sin(2 * PI * (freq * 2.3) * t) * 0.3 +
                sin(2 * PI * (freq * 3.7) * t) * 0.1
            val s = (v * amp * 32767).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xff).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    @Test
    fun echoQuieterThanWhatWePlayedIsHeld() {
        val gate = EchoGate()
        val played = voice(1600, 0.30)
        val echo = voice(1600, 0.06)
        val now = 1_000L
        gate.speaking(true, now)
        gate.played(played, now)
        val held = (1..5).count { i -> gate.hold(echo, echo.size, false, now + i * 100L) }
        assertEquals("every echoed chunk is held", 5, held)
        assertEquals(5, gate.held)
        assertEquals(0, gate.passed)
    }

    @Test
    fun hisVoiceGetsThroughOnTheFirstChunk() {
        val gate = EchoGate()
        val now = 1_000L
        gate.speaking(true, now)
        gate.played(voice(1600, 0.30), now)
        repeat(3) { i -> gate.hold(voice(1600, 0.06), 3200, false, now + i * 100L) }
        val him = voice(1600, 0.55)
        assertFalse("a real interruption is never held", gate.hold(him, him.size, false, now + 400L))
        assertTrue("and it counts as a barge-in", gate.bargeIns >= 1)
    }

    @Test
    fun aLoudChunkAboveTheEchoIsHis() {
        val gate = EchoGate()
        val now = 1_000L
        gate.speaking(true, now)
        gate.played(voice(1600, 0.12), now)
        repeat(2) { i -> gate.hold(voice(1600, 0.03), 3200, false, now + i * 100L) }
        val him = voice(1600, 0.40)
        assertFalse(gate.hold(him, him.size, false, now + 300L))
    }

    @Test
    fun nothingOfOursPlayingIsNeverTouched() {
        val gate = EchoGate()
        val quiet = voice(1600, 0.01)
        assertFalse(gate.hold(quiet, quiet.size, false, 5_000L))
        assertFalse(gate.hold(quiet, quiet.size, false, 5_100L))
        assertEquals(0, gate.held)
    }

    @Test
    fun silenceAfterTheSpeakerStopsStillBelongsToIt() {
        val gate = EchoGate()
        val now = 1_000L
        gate.speaking(true, now)
        gate.played(voice(1600, 0.30), now)
        gate.hold(voice(1600, 0.06), 3200, false, now)
        gate.speaking(false, now + 100L)
        assertTrue("the speaker's ring-down is still its own", gate.hold(voice(1600, 0.05), 3200, false, now + 250L))
        assertFalse("well after it, he is heard again", gate.hold(voice(1600, 0.05), 3200, false, now + 900L))
    }

    @Test
    fun theSampleMatcherStillWinsWhenItIsSure() {
        val gate = EchoGate()
        val now = 1_000L
        gate.speaking(true, now)
        gate.played(voice(1600, 0.30), now)
        assertTrue(gate.hold(voice(1600, 0.02), 3200, true, now + 100L))
    }
}
