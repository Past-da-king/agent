package com.past9.phoneaos.voice

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Tells the agent's OWN voice, coming back in, apart from a person speaking.
 *
 * On loudspeaker the phone hears itself: the voice we played is picked up by the microphone (and, with "Listen with me",
 * a playback capture can pick it up too). The model then hears its own words as an input, transcribes them as the user's
 * speech, answers itself and is interrupted by itself (5 Dec 2026, 0.15.93: it repeated "That update works on delivering
 * and installing the latest build" and cut itself off over and over).
 *
 * The discriminator is the sound we played, sample for sample. What we played is kept as the reference; a microphone
 * chunk is our own voice when it lines up with a stretch of that reference at SOME delay (the speaker, the room and the
 * microphone buffers move it), the echo explains most of the chunk's energy, and the chunk is not louder than the sound
 * that would explain it. A person talking does not line up with what we just played, so his voice - including a real
 * interruption over the agent - does not match and always passes.
 *
 * It only ever JUDGES a chunk: it never changes one and never holds one back on its own. Nothing is playing, nothing to
 * judge: with no sound of ours in the last [maxLagMs] the answer is always "not mine", so a microphone with nothing of
 * ours on it is untouched (the 0.15.89 rule: share audio must never make Live deaf). Plain logic, no Android, so the
 * regression tests drive it with real waveforms.
 */
class EchoGuard(
    /** Both sides are compared at this rate (the microphone's). */
    private val rate: Int = 16_000,
    /** How far behind what we played the echo can arrive: the speaker's buffer, the room, the microphone. */
    private val maxLagMs: Int = 1_600,
    /** Below this correlation with what we played, a chunk is not ours at all. */
    private val minCorrelation: Float = 0.95f,
    /** How much of the chunk's energy our own sound must explain for the chunk to be called ours. */
    private val minOwnShare: Float = 0.90f,
    /** Our own voice comes back quieter than we played it. Louder than this and somebody is speaking into the phone. */
    private val maxGain: Float = 2f,
    /** Quieter than this (0..1 of full scale) a chunk cannot start a turn, so it is never worth calling ours. */
    private val silence: Float = 0.004f,
) {
    private val ring = ShortArray(rate * 5 / 2) // 2.5 s: longer than the deepest lag plus one chunk
    private val size = ring.size
    private var at = 0
    /** Where the newest sound of ours that was not silence went, so "nothing of ours is playing" costs nothing. */
    private var lastLoud = -1
    private var lastPlayedNs = 0L
    private var written = 0

    /** Chunks judged as our own voice: for the logs and for the regression tests. */
    var suppressed = 0
        private set

    /** One piece of what we just played, at [sampleRate] (24 kHz from the model, 16 kHz from a capture). */
    @Synchronized fun played(pcm: ByteArray, sampleRate: Int = rate) {
        val src = if (sampleRate == rate) pcm else resample(pcm, sampleRate)
        lastPlayedNs = System.nanoTime()
        var i = 0
        while (i + 1 < src.size) {
            val s = (((src[i].toInt() and 0xff) or (src[i + 1].toInt() shl 8)).toShort())
            ring[at] = s
            if (abs(s.toInt()) > LOUD) lastLoud = at
            at = (at + 1) % size
            written = minOf(size, written + 1)
            i += 2
        }
    }

    /**
     * True when this chunk of microphone (or capture) sound is the agent's own voice coming back. Called for every chunk;
     * when nothing of ours has been played for [maxLagMs] it answers false at once, without looking at the chunk.
     */
    @Synchronized fun isOwnVoice(chunk: ByteArray, n: Int): Boolean {
        val samples = n / 2
        if (samples < MIN_SAMPLES || n > chunk.size || lastLoud < 0 || samples > written) return false
        if (System.nanoTime() - lastPlayedNs > (maxLagMs + 500L) * 1_000_000L) return false
        val lag = (at - 1 - lastLoud + size) % size
        if (lag > maxLag + samples) return false

        var energy = 0.0
        var i = 0
        while (i < samples) {
            val v = sample(chunk, i).toDouble()
            energy += v * v
            i++
        }
        if (energy <= 0.0) return false
        if (sqrt(energy / samples) / 32768.0 < silence) return false

        // A speech waveform may change greatly between adjacent samples. Search every delay;
        // subsampling delays skips the correct match even for a perfect echo.
        var best = 0
        var bestScore = 0.0
        var e = 0
        while (e <= minOf(maxLag, written - samples)) {
            val score = fit(chunk, samples, e, 8)
            if (score > bestScore) { bestScore = score; best = e }
            e++
        }
        if (bestScore <= 0.0) return false

        // The whole chunk at full resolution, at the best place found: how much of it is ours, and how loud.
        var c = 0.0
        var er = 0.0
        var em = 0.0
        i = 0
        while (i < samples) {
            val m = sample(chunk, i).toDouble()
            val r = ref(best + (samples - 1 - i)).toDouble()
            c += m * r; er += r * r; em += m * m
            i++
        }
        if (er <= 0.0 || em <= 0.0) return false
        val correlation = c / sqrt(er * em)
        val ownShare = (c * c / er) / em
        val gain = c / er
        val own = abs(correlation) >= minCorrelation && ownShare >= minOwnShare && abs(gain) <= maxGain
        if (own) suppressed++
        return own
    }

    /** How much of the chunk one place in the reference explains (c squared over the reference's energy there). */
    private fun fit(chunk: ByteArray, samples: Int, back: Int, stride: Int): Double {
        var c = 0.0
        var er = 0.0
        var k = 0
        while (k < samples) {
            val m = sample(chunk, k).toDouble()
            val r = ref(back + (samples - 1 - k)).toDouble()
            c += m * r; er += r * r
            k += stride
        }
        return if (er > 0.0) c * c / er else 0.0
    }

    private fun sample(pcm: ByteArray, i: Int): Short {
        val k = i * 2
        return ((pcm[k].toInt() and 0xff) or (pcm[k + 1].toInt() shl 8)).toShort()
    }

    /**
     * The reference sample [back] samples before the newest one. A chunk's FIRST sample is the OLDEST, so it lines up with
     * the deepest place in the reference: [back] counts from the END of the chunk.
     */
    private fun ref(back: Int): Short {
        var i = (at - 1 - back) % size
        if (i < 0) i += size
        return ring[i]
    }

    /** 24 kHz playback to the 16 kHz everything is compared at: three samples in, two out. */
    private fun resample(pcm: ByteArray, sampleRate: Int): ByteArray {
        if (sampleRate != 24_000) return pcm
        val out = ByteArray(pcm.size / 3 * 2)
        var i = 0
        var o = 0
        while (i + 5 < pcm.size) {
            val a = sample(pcm, i / 2).toInt()
            val b = sample(pcm, i / 2 + 1).toInt()
            val c = sample(pcm, i / 2 + 2).toInt()
            val first = ((2 * a + b) / 3)
            val second = ((b + 2 * c) / 3)
            out[o] = (first and 0xff).toByte(); out[o + 1] = ((first shr 8) and 0xff).toByte()
            out[o + 2] = (second and 0xff).toByte(); out[o + 3] = ((second shr 8) and 0xff).toByte()
            i += 6
            o += 4
        }
        return out
    }

    private val maxLag: Int get() = rate * maxLagMs / 1000

    private companion object {
        /** A chunk shorter than 20 ms says nothing about who is talking. */
        const val MIN_SAMPLES = 320
        /** Below this a reference sample is silence (about -66 dBFS). */
        const val LOUD = 64
    }
}
