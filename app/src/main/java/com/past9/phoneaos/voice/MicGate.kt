package com.past9.phoneaos.voice

/**
 * Notices when HE has just stopped speaking while "Listen with me" is on, so what was playing can follow his words. It
 * only listens: it never changes or holds back a microphone chunk (4 Dec 2026: sending silence for everything it did
 * not take for him made Live deaf as soon as share audio went on). His voice is what stands clearly above what the
 * microphone has been picking up. Plain logic, no Android. One chunk is 100 ms.
 */
class MicGate(
    private val base: Float = 0.25f,
    private val ceiling: Float = 0.7f,
    private val ratio: Float = 1.35f,
    private val openAfter: Int = 2,
    private val closeAfter: Int = 9,
    /** The first chunks only teach the level of what is around: a video starting is not him. */
    private val warmUp: Int = 8,
) {
    private val levels = ArrayDeque<Float>()
    private var loud = 0
    private var quiet = 0
    var open = false
        private set

    /** How loud a chunk must be to count as him: above what has been playing, never more than a raised voice. */
    fun threshold(): Float {
        if (levels.isEmpty()) return base
        val sorted = levels.sorted()
        return (sorted[(sorted.size - 1) * 8 / 10] * ratio).coerceIn(base, ceiling)
    }

    /** True when this chunk is where he stopped speaking. */
    fun ended(level: Float): Boolean {
        val t = threshold()
        if (open) {
            quiet = if (level >= t * 0.8f) 0 else quiet + 1
            if (quiet < closeAfter) return false
            reset()
            return true
        }
        if (levels.size < warmUp) { levels.addLast(level); return false }
        loud = if (level >= t) loud + 1 else 0
        if (loud >= openAfter) { open = true; quiet = 0 }
        // The floor learns only from what is not him.
        else if (loud == 0) { levels.addLast(level); while (levels.size > 30) levels.removeFirst() }
        return false
    }

    /** What has been learned about the sound around is kept. */
    fun reset() { open = false; loud = 0; quiet = 0 }
}
