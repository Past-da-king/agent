package com.past9.phoneaos.voice

/**
 * "Listen with me": what the phone is playing, mixed into the microphone's 16 kHz mono PCM16 before it goes to Live.
 * Sound waits here briefly; when more than about a second backs up the oldest is dropped, so it never lags.
 */
class PlaybackMix(private val cap: Int = 32_000) {
    private val buf = ByteArray(cap)
    private var start = 0
    private var size = 0

    @Synchronized fun offer(pcm: ByteArray, n: Int) {
        var i = 0
        while (i < n) {
            buf[(start + size) % cap] = pcm[i++]
            if (size < cap) size++ else start = (start + 1) % cap
        }
    }

    /** Adds what is waiting onto the first [n] bytes of [mic], sample by sample, clipped. */
    @Synchronized fun mixInto(mic: ByteArray, n: Int) {
        var i = 0
        while (i + 1 < n && size >= 2) {
            val lo = buf[start].toInt() and 0xff
            val hi = buf[(start + 1) % cap].toInt()
            start = (start + 2) % cap; size -= 2
            val sum = (((mic[i].toInt() and 0xff) or (mic[i + 1].toInt() shl 8)) + (lo or (hi shl 8))).coerceIn(-32768, 32767)
            mic[i] = sum.toByte(); mic[i + 1] = (sum shr 8).toByte()
            i += 2
        }
    }
}
