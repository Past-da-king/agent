package com.past9.phoneaos.voice

/**
 * While other sound is playing (a video, music, "Listen with me") only HIS voice may reach the model: the server starts
 * a turn on whatever speech it hears, so everything quieter than him is sent as silence. His voice is the one that
 * stands clearly above what the microphone has been picking up. The first moments of it are kept and sent when the
 * gate opens, so nothing is clipped. Plain logic, no Android. One chunk is 100 ms.
 */
class MicGate(
    private val base: Float = 0.25f,
    private val ceiling: Float = 0.7f,
    private val ratio: Float = 1.35f,
    private val openAfter: Int = 2,
    private val closeAfter: Int = 9,
    /** The first chunks of other sound are only listened to: a video starting is not him. */
    private val warmUp: Int = 8,
    private val preRoll: Int = 4,
) {
    private val levels = ArrayDeque<Float>()
    private val before = ArrayDeque<ByteArray>()
    private var loud = 0
    private var quiet = 0
    var open = false
        private set

    class Out(
        /** What goes to the model now, in order. */
        val send: List<ByteArray>,
        /** He has just stopped speaking. */
        val ended: Boolean = false,
    )

    /** How loud a chunk must be to count as him: above what has been playing, never more than a raised voice. */
    fun threshold(): Float {
        if (levels.isEmpty()) return base
        val sorted = levels.sorted()
        return (sorted[(sorted.size - 1) * 8 / 10] * ratio).coerceIn(base, ceiling)
    }

    fun offer(pcm: ByteArray, level: Float): Out {
        val t = threshold()
        if (open) {
            quiet = if (level >= t * 0.8f) 0 else quiet + 1
            if (quiet < closeAfter) return Out(listOf(pcm))
            reset()
            return Out(listOf(pcm), ended = true)
        }
        if (levels.size < warmUp) {
            levels.addLast(level)
            return Out(listOf(ByteArray(pcm.size)))
        }
        loud = if (level >= t) loud + 1 else 0
        before.addLast(pcm)
        while (before.size > preRoll) before.removeFirst()
        if (loud >= openAfter) {
            open = true; quiet = 0
            val kept = before.toList()
            before.clear()
            return Out(kept)
        }
        // The floor learns only from what is not him.
        if (loud == 0) { levels.addLast(level); while (levels.size > 30) levels.removeFirst() }
        return Out(listOf(ByteArray(pcm.size)))
    }

    /** Closes the gate. What has been learned about the sound around is kept. */
    fun reset() { open = false; loud = 0; quiet = 0; before.clear() }
}
