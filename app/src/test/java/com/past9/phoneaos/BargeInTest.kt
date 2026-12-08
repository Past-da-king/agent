package com.past9.phoneaos

import com.past9.phoneaos.voice.EchoGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 8 Dec 2026, "I can't cut off the live agent when it speaks". The echo gate held every chunk that was not clearly
 * louder than the echo, so his talking over the agent reached Live in chopped pieces and its server never stopped the
 * answer. Now his whole sentence goes through once he is clearly talking, and the phone stops the voice itself.
 */
class BargeInTest {

    private val rate = 16_000

    private fun voice(n: Int, amp: Double, freq: Double = 190.0): ByteArray {
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            val v = sin(2 * PI * freq * t) * 0.6 + sin(2 * PI * (freq * 2.3) * t) * 0.3 + sin(2 * PI * (freq * 3.7) * t) * 0.1
            val s = (v * amp * 32767).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xff).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    private fun learnt(now: Long): EchoGate {
        val gate = EchoGate()
        gate.speaking(true, now)
        gate.played(voice(1600, 0.30), now)
        repeat(4) { i -> gate.hold(voice(1600, 0.06), 3200, false, now + i * 100L) }
        return gate
    }

    @Test
    fun hisQuieterSyllablesGoThroughOnceHeIsTalking() {
        val now = 1_000L
        val gate = learnt(now)
        val loud = voice(1600, 0.55)
        val soft = voice(1600, 0.07)
        assertFalse(gate.hold(loud, loud.size, false, now + 500L))
        // A soft syllable right after his loud one: before, it was held as echo and his words arrived in pieces.
        assertFalse("his quieter syllable is not held", gate.hold(soft, soft.size, false, now + 600L))
        assertFalse(gate.hold(soft, soft.size, false, now + 900L))
        // Long after he stopped, the echo is held again.
        assertTrue("echo is held again once he is quiet", gate.hold(soft, soft.size, false, now + 2_000L))
    }

    @Test
    fun twoLoudChunksInARowMeanHeIsTalkingOverIt() {
        val now = 1_000L
        val gate = learnt(now)
        val loud = voice(1600, 0.55)
        assertFalse(gate.talkingOver())
        gate.hold(loud, loud.size, false, now + 500L)
        assertFalse("one loud bump is not enough to stop the agent", gate.talkingOver())
        gate.hold(loud, loud.size, false, now + 600L)
        assertTrue("two in a row stop it", gate.talkingOver())
    }

    @Test
    fun theAgentsOwnEchoNeverStopsItAndNeverOpensTheGate() {
        val now = 1_000L
        val gate = learnt(now)
        val echo = voice(1600, 0.06)
        repeat(20) { i -> assertTrue(gate.hold(echo, echo.size, false, now + 500L + i * 100L)) }
        assertFalse(gate.talkingOver())
        // A sample-for-sample copy of what we played is never him, however loud.
        val copy = voice(1600, 0.55)
        repeat(3) { i -> gate.hold(copy, copy.size, true, now + 3_000L + i * 100L) }
        assertFalse(gate.talkingOver())
        assertEquals(0, gate.bargeIns)
    }

    @Test
    fun withNothingPlayingNothingIsHeldAndNothingIsCut() {
        val gate = EchoGate()
        val loud = voice(1600, 0.55)
        repeat(3) { i -> assertFalse(gate.hold(loud, loud.size, false, 10_000L + i * 100L)) }
        assertFalse(gate.talkingOver())
    }
}
