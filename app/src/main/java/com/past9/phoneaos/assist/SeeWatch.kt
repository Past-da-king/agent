package com.past9.phoneaos.assist

/**
 * The "watch for" mechanics, free of Android so every rule is tested: what he asked to be told about, whether it is
 * still being watched, and how often a frame may go.
 *
 * The watching BEHAVIOUR (stay quiet, speak once, the moment you see it) lives in the instruction
 * ([LiveAssistCore.watchBlock]); what lives here is only the state and the rate.
 */

/** What the pictures come from. The screen keeps working while he scrolls other apps; the camera sees the room. */
enum class SeeSource { SCREEN, CAMERA }

/** Why a watch stopped. The model hears the reason so it can say the right short line, or nothing. */
enum class SeeStop {
    /** He said stop, never mind, or that's enough. */
    SAID_STOP,

    /** The sheet was closed or the call ended. */
    SHEET_CLOSED,

    /** The pictures stopped (the screen share was revoked or the display went away) while he had not asked to stop. */
    SOURCE_LOST,
}

/**
 * One watch: what to look for, through what, since when, and how many times it has been said.
 *
 * Rules that matter, and why:
 *  - Arming with a blank condition is refused, so the model cannot arm "watching" on nothing.
 *  - Arming again REPLACES: he changes his mind about what to look for more often than he stops. The old condition
 *    never lingers, or the agent says two things.
 *  - A catch inside [repeatQuietMs] of the last one is not a new catch: the same red button does not get announced
 *    every second. It counts as a catch again once the quiet has passed OR the caller says the scene changed.
 *  - Stopping is always allowed and always clears the condition; a stop that finds nothing armed does nothing.
 */
class WatchState(private val repeatQuietMs: Long = 30_000) {
    var condition: String = ""
        private set
    var source: SeeSource = SeeSource.SCREEN
        private set
    var since: Long = 0L
        private set
    var caught: Int = 0
        private set
    var lastCaughtAt: Long = 0L
        private set
    /** True once it has spoken at least once for the CURRENT condition: he has been told, so it stays quiet now. */
    var spoken: Boolean = false
        private set

    val armed: Boolean get() = condition.isNotBlank()

    /** He asked to watch for [what]. Blank is refused. Returns true when the watch is armed afterwards. */
    fun arm(what: String, source: SeeSource, now: Long): Boolean {
        val c = what.trim()
        if (c.isEmpty()) return false
        if (c != condition) { caught = 0; spoken = false; lastCaughtAt = 0L }
        condition = c
        this.source = source
        since = now
        return true
    }

    /** He asked to stop, the sheet closed, or the pictures went. Returns true when something was watching. */
    fun stop(reason: SeeStop, now: Long): Boolean {
        if (!armed) return false
        lastStop = reason
        lastStopAt = now
        condition = ""
        caught = 0
        spoken = false
        lastCaughtAt = 0L
        since = 0L
        return true
    }

    /** Why the last watch ended, for the sheet's one line. */
    var lastStop: SeeStop? = null
        private set
    var lastStopAt: Long = 0L
        private set

    /**
     * It spoke about the condition at [now]. True when that counts as a new catch (not a repeat of the same thing
     * inside [repeatQuietMs]); false when it is the same sighting being said again.
     */
    fun caught(now: Long): Boolean {
        if (!armed) return false
        spoken = true
        val fresh = lastCaughtAt == 0L || now - lastCaughtAt >= repeatQuietMs
        if (fresh) caught++
        lastCaughtAt = now
        return fresh
    }

    /** It spoke while watching, without being asked: that is a catch. See [caught]. */
    fun spoke(now: Long): Boolean = caught(now)
}

/**
 * When to look at the screen and when a look is worth sending. The Live API takes at most ONE video frame a second
 * (https://ai.google.dev/gemini-api/docs/live-api/capabilities#send-video) and proactive video bills per frame
 * ("generation frequency scales with your video frame rate and increases token usage"), so looking and sending are
 * separate:
 *
 *  - **Nothing armed: nothing is looked at and nothing is sent, ever.** A screen share with no watch costs zero frames,
 *    which is the default and not an option.
 *  - Not visible (screen off, or the capture stopped): nothing.
 *  - Armed and visible: **look once a second** — a look is a cheap conversion of the newest screen image, no network.
 *  - A look is **sent** when the picture changed (so a moving screen runs at 1 fps, the API's maximum), and NOT sent when
 *    it held still.
 *  - A still screen still goes once every [idleMs] after [stillBeforeIdle] still looks, so the model keeps a picture of
 *    the scene and the next change is a change, not a first look.
 *  - Low battery and not charging: at most one frame every [lowBatteryMs].
 */
class SeeGovernor(
    private val lookMs: Long = 1_000L,
    private val idleMs: Long = 8_000L,
    private val stillBeforeIdle: Int = 6,
    private val lowBattery: Int = 15,
    private val lowBatteryMs: Long = 4_000L,
) {
    private var still = 0
    private var lastLook = -1L

    /** How many still pictures in a row, for the stats line and the tests. */
    fun stills(): Int = still

    /** Is it time to take a look at the picture? */
    fun lookDue(now: Long, armed: Boolean, visible: Boolean, battery: Int, charging: Boolean): Boolean {
        if (!armed || !visible) return false
        if (battery in 0..lowBattery && !charging) return lastLook < 0 || now - lastLook >= maxOf(lowBatteryMs / 2, lookMs)
        if (lastLook < 0) return true
        return now - lastLook >= lookMs
    }

    /** The look was taken at [now]; [changed] says the picture differed from the last one that went out. */
    fun looked(now: Long, changed: Boolean) {
        lastLook = now
        still = if (changed) 0 else still + 1
    }

    /**
     * Should this look go to the model? [lastSentAt] is when the last frame actually went (-1 for never). Nothing armed
     * means nothing goes, whatever the picture did: that is the cost rule, and it is checked here so no caller can forget.
     */
    fun send(armed: Boolean, changed: Boolean, now: Long, lastSentAt: Long, battery: Int = 100, charging: Boolean = true): Boolean {
        if (!armed) return false
        val since = if (lastSentAt < 0) Long.MAX_VALUE else now - lastSentAt
        if (battery in 0..lowBattery && !charging) return since >= lowBatteryMs
        if (changed) return since >= lookMs
        return still >= stillBeforeIdle && since >= idleMs
    }

    /** Forget the rhythm (a new source, a new watch): the next look is due at once. */
    fun reset() { lastLook = -1L; still = 0 }
}

/**
 * What one watch has cost and done, for the sheet's small print and for the report: frames put on the wire, bytes sent,
 * and how many of those frames the model actually answered from.
 */
class SeeStats {
    /** Looks taken (cheap conversions), for the "frames the model was given" number in the stats. */
    var looks: Int = 0
        private set
    var frames: Int = 0
        private set
    var bytes: Long = 0
        private set
    var answered: Int = 0
        private set
    var firstFrameAt: Long = 0L
        private set
    var lastFrameAt: Long = 0L
        private set
    /** The frame number the first unprompted answer came on, so "how many frames it took" is a real number. */
    var answeredOnFrame: Int = 0
        private set

    fun looked() { looks++ }

    fun sent(at: Long, size: Int) {
        frames++
        bytes += size
        if (firstFrameAt == 0L) firstFrameAt = at
        lastFrameAt = at
    }

    fun spoke() {
        answered++
        if (answeredOnFrame == 0) answeredOnFrame = frames
    }

    /** Bytes a minute at the rate it has actually been going, 0 before the second frame. */
    fun bytesPerMinute(): Long {
        val span = lastFrameAt - firstFrameAt
        if (frames < 2 || span <= 0) return 0
        return bytes * 60_000 / span
    }

    fun reset() {
        looks = 0; frames = 0; bytes = 0; answered = 0; firstFrameAt = 0; lastFrameAt = 0; answeredOnFrame = 0
    }
}
