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

    /**
     * True when this piece of the capture is the agent's OWN voice (see [EchoGuard]). A capture should never hand us our
     * own voice (it is declared as the assistant, which is not captured), but on a phone whose audio path folds the
     * output back in it does, and the model then hears itself as "what was playing" and answers itself.
     */
    @Volatile var ownEcho: ((ByteArray, Int) -> Boolean)? = null

    /** Pieces the capture offered that were our own voice and were not kept: for the logs and the regression tests. */
    var dropped = 0
        private set

    @Synchronized fun offer(pcm: ByteArray, n: Int) {
        if (ownEcho?.invoke(pcm, n) == true) { dropped++; return }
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
