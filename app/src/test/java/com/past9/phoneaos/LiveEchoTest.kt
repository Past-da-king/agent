package com.past9.phoneaos

import com.past9.phoneaos.voice.EchoGuard
import com.past9.phoneaos.voice.LiveSession
import com.past9.phoneaos.voice.PlaybackMix
import com.past9.phoneaos.voice.PlaybackQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.sin

/**
 * The agent must never answer its own voice. On loudspeaker, and with "Listen with me" capturing the phone's sound, the
 * voice that just came out comes back in; the model then transcribes its own words as the user's, answers itself and is
 * interrupted by itself (5 Dec 2026, 0.15.93: "That update works on delivering and installing the latest build", over
 * and over).
 *
 * The sound it played is the reference: a chunk that lines up with it at some delay, and that is mostly explained by it,
 * is its own voice and goes nowhere. A person does not line up with what we just played, so he always gets through - and
 * with nothing of ours playing nothing is ever judged, which is the 0.15.89 rule that share audio must never make Live
 * deaf.
 */
class EchoGuardTest {
    /** 16 kHz mono PCM16 of something speech-like: a few moving harmonics, so it repeats nowhere and a pure tone cannot fool it. */
    private fun voice(n: Int, amp: Int, seed: Int, rate: Int = RATE): ByteArray {
        val out = ByteArray(n * 2)
        var rnd = seed * 7919 + 11
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            rnd = rnd * 1103515245 + 12345
            val wobble = 1.0 + ((rnd ushr 16) % 1000) / 3000.0
            val env = 0.55 + 0.45 * sin(2 * PI * 2.7 * t + seed)
            val v = sin(2 * PI * 170.0 * wobble * t) * 0.6 +
                sin(2 * PI * 340.0 * t) * 0.25 +
                sin(2 * PI * 578.0 * t) * 0.15
            val s = (v * env * amp).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xff).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    /** [n] samples of [from] starting at sample [at], scaled by [gain], with a little room noise. */
    private fun echo(from: ByteArray, at: Int, n: Int, gain: Double, noise: Double = 6.0): ByteArray {
        val out = ByteArray(n * 2)
        var rnd = 12345
        for (i in 0 until n) {
            val k = ((at + i) * 2).coerceAtMost(from.size - 2)
            val s = ((from[k].toInt() and 0xff) or (from[k + 1].toInt() shl 8)).toShort()
            rnd = rnd * 1103515245 + 12345
            val hiss = ((rnd ushr 16) % 2000) / 1000.0 - 1.0
            val v = ((s * gain) + hiss * noise).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (v and 0xff).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    private fun mix(vararg parts: Pair<ByteArray, Double>): ByteArray {
        val n = parts[0].first.size
        val out = DoubleArray(n / 2)
        parts.forEach { (pcm, gain) ->
            for (i in out.indices) {
                val s = ((pcm[i * 2].toInt() and 0xff) or (pcm[i * 2 + 1].toInt() shl 8)).toShort()
                out[i] += s * gain
            }
        }
        val bytes = ByteArray(n)
        out.forEachIndexed { i, v ->
            val s = v.toInt().coerceIn(-32768, 32767)
            bytes[i * 2] = (s and 0xff).toByte(); bytes[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return bytes
    }

    /** What a phone does on loudspeaker: our voice, late and quieter, in the room's noise. */
    private fun phoneEcho(played: ByteArray, lag: Int = 2_400, gain: Double = 0.35): ByteArray =
        echo(played, played.size / 2 - lag - CHUNK, CHUNK, gain)

    @Test fun ourOwnVoiceComingBackIsNotHisVoice() {
        val g = EchoGuard()
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        assertTrue(g.isOwnVoice(phoneEcho(played), CHUNK * 2))
        assertEquals(1, g.suppressed)
    }

    @Test fun aPersonTalkingOverTheAgentStillReachesIt() {
        val g = EchoGuard()
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        // Him, over the top of the echo, at about the same loudness: not ours, so it must go through (a real interruption).
        val double = mix(phoneEcho(played) to 1.0, voice(RATE, 10_000, 9) to 1.0)
        assertFalse(g.isOwnVoice(double, CHUNK * 2))
        assertEquals(0, g.suppressed)
    }

    @Test fun aQuieterPersonOverEchoStillGetsThrough() {
        val g = EchoGuard()
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        val both = mix(phoneEcho(played) to 1.0, voice(CHUNK, 3_000, 9) to 1.0)
        assertFalse(g.isOwnVoice(both, both.size))
    }

    @Test fun hisOwnVoiceIsNeverJudgedWhenNothingOfOursIsPlaying() {
        val g = EchoGuard()
        assertFalse(g.isOwnVoice(voice(RATE, 12_000, 7), CHUNK * 2))
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        // Long after the agent stopped: the reference is behind it now.
        g.played(ByteArray(RATE * 2 * 2), RATE)
        assertFalse(g.isOwnVoice(voice(RATE, 12_000, 7), CHUNK * 2))
        assertEquals(0, g.suppressed)
    }

    @Test fun aQuietChunkIsNeverWorthCallingOurs() {
        val g = EchoGuard()
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        // The echo of a quiet tail: far below anything that could start a turn, so it is simply left alone.
        assertFalse(g.isOwnVoice(phoneEcho(played, gain = 0.005), CHUNK * 2))
    }

    @Test fun theEchoIsFoundLateAndUpsideDown() {
        val g = EchoGuard()
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        // A phone whose speaker and microphone are almost a second apart, and inverted.
        assertTrue("late echo", g.isOwnVoice(phoneEcho(played, lag = RATE * 9 / 10), CHUNK * 2))
        assertTrue("inverted echo", g.isOwnVoice(phoneEcho(played, gain = -0.35), CHUNK * 2))
    }

    @Test fun theTwentyFourKilohertzPlaybackIsComparedAtSixteen() {
        val g = EchoGuard()
        val at16 = voice(RATE, 9_000, 3)
        // What the model sends is 24 kHz: each 16 kHz sample lands one and a half times.
        val at24 = ByteArray(at16.size / 2 * 3)
        for (i in 0 until at24.size / 2) {
            val k = (i * 2 / 3).coerceAtMost(at16.size / 2 - 1)
            at24[i * 2] = at16[k * 2]; at24[i * 2 + 1] = at16[k * 2 + 1]
        }
        g.played(at24, 24_000)
        assertTrue(g.isOwnVoice(phoneEcho(at16), CHUNK * 2))
    }

    @Test fun aChunkOfAnotherAppsSoundIsNotOurs() {
        val g = EchoGuard()
        val played = voice(RATE, 9_000, 3)
        g.played(played)
        // A video he is watching while the agent speaks: not our voice, so it is not taken for it.
        assertFalse(g.isOwnVoice(voice(RATE, 11_000, 41), CHUNK * 2))
    }

    private companion object {
        const val RATE = 16_000
        const val CHUNK = 1_600 // 100 ms
    }
}

/** The same rule where it is wired in: the session drops its own echoes, and a capture never keeps them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveSelfEchoTest {
    private fun session(shareAudio: Boolean = true, dictation: Boolean = false) =
        LiveSession("", "gemini-4-live", "Kore", "i", tools = null, dictation = dictation, shareAudio = shareAudio, onEvent = {})

    private fun voice(n: Int, amp: Int, seed: Int): ByteArray {
        val out = ByteArray(n * 2)
        var rnd = seed * 7919 + 11
        for (i in 0 until n) {
            val t = i.toDouble() / 16_000
            rnd = rnd * 1103515245 + 12345
            val wobble = 1.0 + ((rnd ushr 16) % 1000) / 3000.0
            val env = 0.55 + 0.45 * sin(2 * PI * 2.7 * t + seed)
            val v = sin(2 * PI * 170.0 * wobble * t) * 0.6 + sin(2 * PI * 340.0 * t) * 0.25
            val s = (v * env * amp).toInt()
            out[i * 2] = (s and 0xff).toByte(); out[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    private fun echoOf(played: ByteArray, lag: Int = 2_400, gain: Double = 0.35): ByteArray {
        val n = 1_600
        val out = ByteArray(n * 2)
        val at = (played.size / 2 - lag - n).coerceAtLeast(0)
        for (i in 0 until n) {
            val k = ((at + i) * 2).coerceAtMost(played.size - 2)
            val s = ((played[k].toInt() and 0xff) or (played[k + 1].toInt() shl 8)).toShort()
            val v = (s * gain).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (v and 0xff).toByte(); out[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    @Test fun theSessionDropsTheEchoOfItsOwnVoiceAndKeepsHim() {
        val s = session()
        val played = voice(16_000, 9_000, 3)
        s.playedVoice(played, 16_000)
        val echo = echoOf(played)
        assertTrue("the agent's own voice, back in", s.ownVoice(echo, echo.size))
        assertEquals(1, s.echoChunks())
        val him = voice(1_600, 10_000, 9)
        assertFalse("him, interrupting the agent", s.ownVoice(him, him.size))
        assertEquals(1, s.echoChunks())
    }

    @Test fun withNothingPlayedHisMicrophoneIsNeverJudged() {
        val s = session()
        val him = voice(1_600, 12_000, 7)
        repeat(20) { assertFalse(s.ownVoice(him, him.size)) }
        assertEquals(0, s.echoChunks())
    }

    @Test fun dictationIsNeverJudgedBecauseItPlaysNothing() {
        val s = session(dictation = true)
        val played = voice(16_000, 9_000, 3)
        s.playedVoice(played, 16_000)
        val echo = echoOf(played)
        assertFalse(s.ownVoice(echo, echo.size))
        assertEquals(0, s.echoChunks())
    }

    @Test fun aCaptureNeverKeepsTheAgentsOwnVoiceButKeepsOtherSound() {
        val s = session()
        val played = voice(16_000, 9_000, 3)
        s.playedVoice(played, 16_000)
        val mix = PlaybackMix()
        s.playbackMix = mix
        val echo = echoOf(played)
        mix.offer(echo, echo.size)
        assertEquals("our own voice was not kept as what the phone played", 1, mix.dropped)
        val video = voice(1_600, 9_000, 41)
        mix.offer(video, video.size)
        val kept = mix.take()
        assertEquals(1, kept.size)
        assertTrue(kept.single().contentEquals(video))
    }
}

class PlaybackEchoReferenceTest {
    @Test fun referenceIsAvailableWhenTheSpeakerBeginsWriting() {
        var referenced = false
        var visibleAtWrite = false
        val queue = PlaybackQueue(object : PlaybackQueue.Sink {
            override fun write(pcm: ByteArray) { visibleAtWrite = referenced }
            override fun flush() {}
        }, {}, {}, { referenced = true })
        queue.enqueue(byteArrayOf(1, 2))
        queue.pump(0)
        assertTrue(visibleAtWrite)
        queue.close()
    }
}
