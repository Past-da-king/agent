package com.past9.phoneaos.voice

import kotlin.math.sqrt

/**
 * Keeps the agent's own voice out of its own ears on the loudspeaker.
 *
 * 5 Dec 2026: on a call with the phone's speaker on, the microphone heard the agent, Gemini Live's voice detection
 * called that a user turn, and the model answered itself, over and over: "I'm listening, go ahead" / YOU "Go ahead" /
 * "I'm right here" / YOU "I'm right here". The sample-for-sample guard ([EchoGuard]) only fires on a near perfect copy
 * of what we played, which a real speaker, a real room and the phone's own microphone processing never produce.
 *
 * This is the level half of the answer, and it is the one that works on real hardware. While the speaker is sounding,
 * the microphone's own loudness is compared with what the echo of our playback actually sounds like on this phone. A
 * chunk that is no louder than that echo is held back and never reaches the model. A chunk that is clearly louder -
 * Ayanda talking over the agent - goes straight through, so barge-in still cuts the agent off in the same beat.
 *
 * With nothing of ours playing, nothing is judged and nothing is held: the standing rule is that a call must never
 * make Live deaf.
 */
class EchoGate(
    /** How far above the learned echo a chunk must be before it counts as him speaking (2.5 is about 8 dB). */
    private val openFactor: Float = 2.5f,
    /** A chunk at least this loud (0..1 of full scale) is him, as long as it is also above the echo. */
    private val loud: Float = 0.05f,
    /** The speaker's own ring-down: still judged this long after the last piece of our voice went out. */
    private val tailMs: Long = 250L,
    /** Below this there is nothing to learn and nothing worth holding. */
    private val floor: Float = 0.002f,
    /**
     * Once he has clearly talked over the agent, everything passes for this long. Speech has quiet gaps between
     * syllables; holding those chopped his words into pieces Live could not hear as speech (8 Dec 2026).
     */
    private val hangMs: Long = 700L,
    /** Loud chunks in a row (100 ms each) before the phone itself stops the agent's voice: one is a bump, two is him. */
    private val overChunks: Int = 2,
) {
    @Volatile private var playing = false
    private var lastPlayedMs = 0L
    private var playback = 0f
    private var echo = 0f
    private var learnt = 0

    /** Chunks held back, for the call notes. */
    var held = 0
        private set

    /** Chunks that went out. */
    var passed = 0
        private set

    /** Times he clearly talked over the agent. */
    var bargeIns = 0
        private set

    private var openUntil = 0L
    private var streak = 0

    /**
     * He is talking over the agent right now: [overChunks] loud chunks in a row while it speaks. The phone then stops
     * the agent's voice itself, at once, instead of waiting for Live's server to notice (8 Dec 2026: "I can't cut off
     * the live agent when it speaks").
     */
    @Synchronized fun talkingOver(): Boolean = streak >= overChunks

    /** What the echo of our own playback currently sounds like here, 0..1. */
    val echoLevel: Float get() = echo

    /** The speaker started or stopped sounding ([PlaybackQueue.onSpeaking]). */
    fun speaking(on: Boolean, now: Long = nowMs()) {
        playing = on
        if (!on) lastPlayedMs = now
    }

    /** One piece of the agent's voice on its way to the speaker ([PlaybackQueue.onPlayed]). */
    @Synchronized fun played(pcm: ByteArray, now: Long = nowMs()) {
        lastPlayedMs = now
        playback = rms(pcm, pcm.size)
        // Seed from the playback level so the first chunks of a turn are judged sensibly: echo comes back quieter than
        // it went out, never louder.
        if (learnt == 0 && echo <= floor && playback > floor) echo = maxOf(floor, playback * 0.5f)
        if (playback > floor && echo > playback) echo = playback
    }

    private fun audible(now: Long) = playing || now - lastPlayedMs <= tailMs

    /**
     * True when this microphone chunk must NOT go to the model: the speaker is still sounding and the chunk is no
     * louder than the echo of it. [ownVoice] is [EchoGuard]'s sample-for-sample answer, kept as the strongest evidence.
     */
    @Synchronized fun hold(chunk: ByteArray, n: Int, ownVoice: Boolean = false, now: Long = nowMs()): Boolean {
        if (n < 2) return false
        if (!audible(now)) {
            streak = 0
            passed++
            return false
        }
        val peak = peak(chunk, n)
        val level = rms(chunk, n)
        val bar = maxOf(echo * openFactor, floor)
        val him = peak >= bar || (peak >= loud && peak >= echo * 1.3f)
        if (!ownVoice && peak >= bar) {
            streak++
            openUntil = now + hangMs
        } else {
            streak = 0
        }
        // He is mid-sentence over the agent: his quieter syllables go through with the loud ones.
        if (!ownVoice && (him || now < openUntil)) {
            passed++
            if (peak >= bar) bargeIns++
            return false
        }
        held++
        // Learn what the echo of this playback sounds like, but never from his own voice.
        if (!him && level > floor && peak <= bar) {
            echo = if (learnt < 4) level else echo * 0.85f + level * 0.15f
            learnt++
            if (echo < floor) echo = floor
            if (playback > floor && echo > playback) echo = playback
        }
        return true
    }

    /** Loudest 20 ms inside the chunk: his first syllable counts at once, not after a second chunk. */
    private fun peak(chunk: ByteArray, n: Int): Float {
        val samples = n / 2
        val window = 320 // 20 ms at 16 kHz
        var best = 0f
        var start = 0
        while (start < samples) {
            val end = minOf(samples, start + window)
            var sum = 0.0
            var i = start
            while (i < end) {
                val v = sample(chunk, i).toDouble()
                sum += v * v
                i++
            }
            val rms = sqrt(sum / maxOf(1, end - start)) / 32768.0
            if (rms > best) best = rms.toFloat()
            start = end
        }
        return best
    }

    private fun rms(pcm: ByteArray, n: Int): Float {
        val samples = n / 2
        if (samples <= 0) return 0f
        var sum = 0.0
        var i = 0
        while (i < samples) {
            val v = sample(pcm, i).toDouble()
            sum += v * v
            i++
        }
        return (sqrt(sum / samples) / 32768.0).toFloat()
    }

    private fun sample(pcm: ByteArray, i: Int): Short {
        val k = i * 2
        return ((pcm[k].toInt() and 0xff) or (pcm[k + 1].toInt() shl 8)).toShort()
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L
}
