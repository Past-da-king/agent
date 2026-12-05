package com.past9.phoneaos.assist

/**
 * What Live is allowed to say about the screen: only what a frame that actually arrived shows.
 *
 * Ayanda, 5 Dec 2026, on a real call (video ZDuFqNho85M on YouTube, shared through RVX): he asked what the video was
 * talking about and Live said it could not see or hear anything. The picture and the sound are real only when they
 * actually reach the model, so a frame is worth describing only while it is fresh, and with nothing fresh the model
 * must say it cannot see the screen rather than describe it from memory.
 *
 * Corrected the same day, by him: a widget he thought Live had invented (a wedding on his calendar) was genuinely on
 * his screen. This class is about freshness and honest availability, never about distrusting correct recognition.
 */
class LiveSight(private val freshMs: Long = 2_500L) {

    private var lastFrameAt = 0L
    private var frameCount = 0L

    val frames: Long get() = frameCount

    /** A frame reached the model at [now]. */
    fun frame(now: Long) { lastFrameAt = now; frameCount++ }

    /** Sharing stopped: what was seen is no longer what is on screen. */
    fun stopped() { lastFrameAt = 0L }

    fun fresh(now: Long): Boolean = lastFrameAt > 0L && now - lastFrameAt <= freshMs

    fun ageMs(now: Long): Long = if (lastFrameAt == 0L) -1L else now - lastFrameAt

    /** The honest line to give the model with (or instead of) a picture. */
    fun note(now: Long, screenShared: Boolean, audioShared: Boolean): String {
        val age = ageMs(now)
        return when {
            !screenShared && !audioShared ->
                "Nothing is shared right now. You cannot see his screen and you cannot hear the device's audio. " +
                    "If he asks about either, say plainly that you have no picture and no sound; never guess what is there."
            !screenShared ->
                "His screen is not shared, so you have no picture of it. You can hear the device audio. " +
                    "Never describe the screen; say you cannot see it."
            fresh(now) ->
                "A fresh screen frame is attached, taken ${age} ms ago. Describe only what is in that frame; " +
                    "if something is not visible in it, say you cannot tell."
            age < 0 ->
                "Screen sharing is on but no frame has reached you yet. Say you cannot see the screen yet; do not guess."
            else ->
                "No fresh frame: the last one is ${age / 1000} s old and the screen has moved on. Say you cannot see the " +
                    "screen right now. Never repeat what you said about it earlier as if it were still true."
        }
    }
}
