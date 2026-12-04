package com.past9.phoneaos.voice

/**
 * "Listen with me": the last [cap] bytes of what the phone played (16 kHz mono PCM16). It is NOT streamed: sound that
 * plays on its own would be taken as someone speaking and answered. It goes to Live only right after he has spoken, as
 * part of that same turn ([MicGate]).
 */
class PlaybackMix(private val cap: Int = 384_000) {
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

    /** Everything kept, in pieces of at most [piece] bytes, and the store is emptied. Pure silence is left out. */
    @Synchronized fun take(piece: Int = 32_000): List<ByteArray> {
        val all = ByteArray(size - size % 2) { buf[(start + it) % cap] }
        start = 0; size = 0
        if (all.all { it.toInt() == 0 }) return emptyList()
        return (all.indices step piece).map { all.copyOfRange(it, minOf(all.size, it + piece)) }
    }
}
