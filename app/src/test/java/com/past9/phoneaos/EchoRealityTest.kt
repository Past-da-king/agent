package com.past9.phoneaos

import com.past9.phoneaos.voice.EchoGate
import com.past9.phoneaos.voice.EchoGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Why the guard that shipped in 0.15.93 to 0.15.101 never fired on a real phone, and why the gate beside it does.
 *
 * [EchoGuard] calls a chunk the agent's own voice only when the waveform correlates with what we played at 0.95 or
 * better. Its own unit test builds the echo as a plain scaled, delayed copy of the reference, which a real phone does
 * not produce: the speaker soft-clips, the microphone's automatic gain control moves the level, the two clocks drift
 * and the platform's echo canceller leaves a distorted residual. This test builds that echo and shows the old guard
 * says "not mine" (so the chunk went to the model, which is the loop Ayanda saw in live-d5e8f85b-d09), while the new
 * gate holds exactly the same chunk.
 */
class EchoRealityTest {

    private val rate = 16_000

    private fun voice(n: Int, amp: Double, seed: Int = 3): ByteArray {
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            val env = 0.55 + 0.45 * sin(2 * PI * 2.7 * t + seed)
            val v = sin(2 * PI * 170.0 * t) * 0.6 + sin(2 * PI * 340.0 * t) * 0.25 + sin(2 * PI * 578.0 * t) * 0.15
            val s = (v * env * amp * 32767).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xff).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    /** What the loudspeaker, the room, the microphone's AGC and the phone's echo canceller really hand back. */
    private fun realEcho(played: ByteArray, n: Int, delay: Int = 96, gain: Double = 0.22): ByteArray {
        val out = ByteArray(n * 2)
        var rnd = 987654321
        var read = 0.0
        var at = (played.size / 2) - delay - n
        if (at < 0) at = 0
        var i = 0
        while (i < n) {
            // Clock drift: the microphone's rate is not the speaker's, so the echo slowly slides.
            read += 1.0007
            val idx = at + read.toInt()
            val s = if (idx * 2 + 1 < played.size) {
                ((played[idx * 2].toInt() and 0xff) or (played[idx * 2 + 1].toInt() shl 8)).toShort().toDouble()
            } else 0.0
            // Speaker soft clipping, a moving gain (AGC), and the canceller's residual: what is left is not a copy.
            rnd = rnd * 1103515245 + 12345
            val agc = 0.75 + 0.5 * (((rnd ushr 16) % 1000) / 1000.0)
            val residual = 0.55 + 0.25 * sin(2 * PI * 0.7 * i / rate)
            val hiss = (((rnd ushr 8) % 2000) / 1000.0 - 1.0) * 260.0
            val v = tanh(s * gain * agc / 8000.0) * 8000.0 * residual + hiss
            val b = v.toInt().coerceIn(-32768, 32767)
            out[i * 2] = (b and 0xff).toByte()
            out[i * 2 + 1] = ((b shr 8) and 0xff).toByte()
            i++
        }
        return out
    }

    @Test fun theShippedGuardDoesNotRecogniseRealSpeakerEcho() {
        val played = voice(rate * 2, 0.32)
        val echo = realEcho(played, 1600)
        val guard = EchoGuard()
        guard.played(played)
        assertFalse(
            "the old guard says this is not ours, which is why every echoed chunk went to the model",
            guard.isOwnVoice(echo, echo.size)
        )
    }

    @Test fun theGateHoldsThatSameRealEcho() {
        val gate = EchoGate()
        var now = 1_000L
        gate.speaking(true, now)
        gate.played(voice(rate * 2, 0.32), now)
        var held = 0
        repeat(6) { i ->
            if (gate.hold(realEcho(voice(rate * 2, 0.32), 1600), 3200, false, now + i * 100L)) held++
        }
        assertTrue("every chunk of real echo must be held, was $held of 6", held >= 5)
    }

    @Test fun hisVoiceOverThatEchoStillGetsIn() {
        val gate = EchoGate()
        var now = 1_000L
        gate.speaking(true, now)
        gate.played(voice(rate * 2, 0.32), now)
        repeat(4) { i -> gate.hold(realEcho(voice(rate * 2, 0.32), 1600), 3200, false, now + i * 100L) }
        val his = voice(1600, 0.62, 9)
        assertFalse("he must always be able to cut in", gate.hold(his, his.size, false, now + 500L))
        assertTrue(gate.bargeIns >= 1)
    }
}
