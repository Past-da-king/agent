package com.past9.phoneaos.assist

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Base64
import android.util.Log
import com.past9.phoneaos.voice.LiveSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the sheet draws about watching, and nothing else. */
data class SeeView(
    /** He asked for something to be watched and it is being watched right now. */
    val armed: Boolean = false,
    /** What he asked to be told about, in his own words. */
    val condition: String = "",
    val source: SeeSource = SeeSource.SCREEN,
    /** Pictures are being taken (the screen or camera is shared). */
    val sharing: Boolean = false,
    /** How many times it has spoken up about this watch. */
    val caught: Int = 0,
    /** Something should be watched but nothing is shared yet: the sheet shows one button to start it. */
    val needSource: Boolean = false,
    /** The share could not start, or stopped on its own: one short line. */
    val problem: String = "",
    /** Frames actually given to the model in this watch. */
    val frames: Int = 0,
    /** A capture is running and a watch is NOT: the sheet says so, because the screen is still being looked at. */
    val idle: Boolean = false,
) {
    val sharingNow: Boolean get() = sharing
}

/**
 * Real-time seeing: the one place that holds what is being watched, takes the pictures, and puts the frames into the
 * Live session. The mechanics are small on purpose ([WatchState], [SeeGovernor], [SeeStats]); the WATCHING BEHAVIOUR is
 * in the instruction ([LiveAssistCore.watchBlock]), because that is what the model is good at.
 *
 * He says "when you see X, tell me": Live calls the `watch_for` tool, this arms ([arm]), [SeeService] starts sending a
 * frame a second (fewer when nothing moves), and the model speaks on its own the moment a frame matches because the
 * session was set up with proactive video (see [com.past9.phoneaos.voice.LiveProactive]). Nothing is kept: each frame is
 * sent as it is converted and dropped.
 */
object SeeLive {
    private const val TAG = "SeeLive"
    /** A frame newer than this means the pill can honestly say Live is seeing the screen. */
    const val FRESH_MS = 10_000L
    const val MAX_SIDE = 768
    const val JPEG_QUALITY = 60

    val watch = WatchState()
    val governor = SeeGovernor()
    val stats = SeeStats()

    private val _view = MutableStateFlow(SeeView())
    /** What the sheet and the bubble draw. */
    val view: StateFlow<SeeView> = _view

    /** The session the frames go into. Rebound for each call; null when no call is running. */
    @Volatile private var bind: () -> LiveSession? = { null }
    @Volatile private var lastSent = -1L
    @Volatile private var looking = false
    @Volatile private var visibleNow = true
    @Volatile private var battery = 100
    @Volatile private var charging = true
    @Volatile private var capture: SeeSource? = null
    private var lastGrid: IntArray? = null
    private var ticks = 0
    private var clock: () -> Long = { System.currentTimeMillis() }

    /** For the tests and for the sheet's honesty: the rate the governor is running at right now. */
    fun fps(): Double = when {
        !watch.armed || capture == null || !visibleNow -> 0.0
        governor.stills() >= 6 -> 1.0 / 8
        else -> 1.0
    }

    /** The call these frames belong to. Null when it ends. */
    fun bind(s: () -> LiveSession?) { bind = s }

    fun unbind() { bind = { null }; looking = false }

    /** The service asks before converting a frame: false means do nothing at all (no cost). */
    fun wantsFrame(): Boolean = looking

    /**
     * Called four times a second by [SeeService]. Decides whether a look is due; the look itself arrives through
     * [frame] a moment later. Battery is read from the sticky broadcast every few ticks, not every tick.
     */
    fun tick() {
        val s = bind()?.takeIf { it.isReady }
        if (ticks++ % 10 == 0) readBattery()
        if (s == null || capture == null) { looking = false; return }
        // Sharing IS seeing: while a share is up, frames go at the governor's rate whether or not a watch is armed.
        // Ayanda, 5 Dec 2026: he shares the screen and asks "can you see this?"; nothing was sent because only a
        // watch (watch_for) armed the pump, so Live was told "no frame has reached you" and denied seeing his screen.
        if (watch.armed) LiveSight.shared.transition(clock())?.let { s.sendContext(it) }
        looking = governor.lookDue(clock(), true, visibleNow, battery, charging)
    }

    /** A look was converted. Send it if it is worth a frame, count it, and drop it. */
    fun frame(bytes: ByteArray, grid: IntArray?, now: Long = clock()) {
        looking = false
        if (capture == null) return
        val changed = grid == null || FrameDiff.differs(lastGrid, grid)
        if (changed && grid != null) lastGrid = grid
        governor.looked(now, changed)
        stats.looked()
        if (!governor.send(capture != null, changed, now, lastSent, battery, charging)) return
        val session = bind()?.takeIf { it.isReady } ?: return
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        if (!session.sendVideo(b64)) return
        LiveSight.shared.frame(System.currentTimeMillis())
        if (stats.frames == 1 || stats.frames % 30 == 0) LiveDiag.note("frames=${stats.frames} bytes=${stats.bytes}")
        lastSent = now
        stats.sent(now, bytes.size)
        publish()
        if (stats.frames == 1 || stats.frames % 30 == 0) {
            Log.i(TAG, "frames=${stats.frames} bytes=${stats.bytes} bpm=${stats.bytesPerMinute()} answered=${stats.answered} battery=$battery")
        }
    }

    /** The model spoke while a watch was armed, without being asked: that is the catch, and it is what the sheet counts. */
    fun spoke() {
        if (!watch.armed) return
        watch.spoke(clock())
        stats.spoke()
        publish()
    }

    sealed interface Arm {
        /** Watching. [source] is already sharing, so frames start at once. */
        data class On(val condition: String, val source: SeeSource) : Arm
        /** The condition is kept, but nothing is shared yet: the sheet shows one button, and frames start when it is. */
        data class Need(val condition: String, val source: SeeSource) : Arm
    }

    /**
     * He asked to watch for [what]. Needs a running call; without a live capture the condition is kept and the sheet
     * offers the button, because only he can allow the screen share.
     */
    fun arm(context: Context?, what: String, source: SeeSource = SeeSource.SCREEN): Arm? {
        if (!watch.arm(what, source, clock())) return null
        governor.reset(); lastGrid = null; lastSent = -1L; stats.reset()
        if (capture != source) {
            // Not shared yet. If a share of the OTHER source is running, ask for the right one.
            if (source == SeeSource.CAMERA && context != null) runCatching { SeeService.camera(context) }
            publish()
            return Arm.Need(watch.condition, source)
        }
        publish()
        return Arm.On(watch.condition, source)
    }

    /** Stop watching. [context] is only needed to take the capture down. */
    fun stop(reason: SeeStop, context: Context? = null): Boolean {
        val was = watch.stop(reason, clock())
        LiveSight.shared.stopped()
        runCatching {
            bind()?.sendContext("[screen note, do not read out] Screen sharing stopped: you have no picture of the " +
                "screen any more. Do not describe it, and never repeat an earlier description as if it were still true.")
        }
        LiveDiag.note("context sent: share stopped")
        LiveDiag.note("share stopped: $reason after ${stats.frames} frames")
        lastGrid = null; lastSent = -1L; looking = false
        if (reason != SeeStop.SOURCE_LOST) {
            capture = null
            context?.let { runCatching { SeeService.stop(it) } }
        }
        publish()
        if (was) Log.i(TAG, "watching stopped: $reason after ${stats.frames} frames, ${stats.bytes} bytes")
        context?.let { c -> LiveDiag.write(c)?.let { f -> Log.i(TAG, "call notes at ${f.absolutePath}") } }
        return was
    }

    /** The screen or camera started. If a condition was waiting on it, it is watching now. */
    fun captureStarted(source: SeeSource) {
        capture = source
        // The truth about the sound: with "Listen with me" on (or the screen's own audio captured by SeeService)
        // Live does hear what the phone plays, and must not be told otherwise.
        LiveSight.shared.started(clock(), audio = ListenService.on.value || shareAudio)
        runCatching {
            bind()?.sendContext("[screen note, do not read out] Screen sharing just started: frames will arrive from " +
                "now on. Until a frame actually arrives you cannot see the screen; do not guess.")
        }
        LiveDiag.note("context sent: share started")
        LiveDiag.note("share started: $source")
        governor.reset(); lastSent = -1L; lastGrid = null
        publish()
    }

    fun captureFailed(why: String) {
        capture = null
        _view.value = _view.value.copy(sharing = false, problem = why, needSource = watch.armed)
    }

    /** The share went away (revoked from the system, or the display died): if he had not asked to stop, say so. */
    fun captureLost() {
        val wasWatching = watch.armed
        capture = null; lastGrid = null; lastSent = -1L; looking = false
        watch.stop(SeeStop.SOURCE_LOST, clock())
        _view.value = _view.value.copy(
            armed = false, sharing = false, needSource = false, condition = "",
            problem = if (wasWatching) "The screen share stopped, so I stopped watching." else "",
        )
    }

    /** Take the capture down without touching the watch (the call ended: the share should end with it). */
    fun stopCapture(reason: SeeStop) {
        watch.stop(reason, clock())
        capture = null; lastGrid = null; lastSent = -1L; looking = false
        publish()
    }

    /** Screen off, or the phone in a call: no pictures. Back on, and the frames carry on. */
    fun visible(on: Boolean) { if (visibleNow != on) { visibleNow = on; looking = false; publish() } }

    /** The service hands over its context once, so battery reads need no global. */
    fun attach(context: Context) { app = context.applicationContext }

    private fun readBattery() {
        val ctx: Context = app ?: return
        val i = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() ?: return
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (level >= 0) battery = level * 100 / scale
        charging = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1).let {
            it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_FULL
        }
    }

    /** For a test or a probe: set the battery the governor sees. */
    fun batteryForTest(level: Int, chargingNow: Boolean) { battery = level; charging = chargingNow }

    private fun publish() {
        val v = SeeView(
            armed = watch.armed,
            condition = watch.condition,
            source = watch.source,
            sharing = capture != null,
            caught = watch.caught,
            needSource = watch.armed && capture == null,
            frames = stats.frames,
            idle = capture != null && !watch.armed,
            problem = _view.value.problem.takeIf { capture != null || watch.armed }.orEmpty(),
        )
        if (v != _view.value) _view.value = v
        // The on-screen pill follows REAL frames, never a timer: it is on only while pictures are actually reaching
        // the model (a frame in the last ten seconds), so it can never sit there pretending or lie about a share.
        val now = clock()
        LiveHost.seeing(if (flowing(now)) Seeing.SEEING else Seeing.OFF, stats.frames)
    }

    /** A frame reached the model this recently: the pill is on. */
    private fun flowing(now: Long): Boolean = capture != null && lastSent >= 0 && now - lastSent <= FRESH_MS

    /** Start the screen share: needs his OK from the system dialog, which only an activity can ask for. */
    fun screenConsentIntent(context: Context): Intent =
        (context.getSystemService(android.media.projection.MediaProjectionManager::class.java)).createScreenCaptureIntent()

    /** He came back from the system dialog: share the screen (or say it was refused). */
    fun screenConsentResult(context: Context, code: Int, data: Intent?) {
        if (code == android.app.Activity.RESULT_OK && data != null) SeeService.screen(context, code, data)
        else captureFailed("Screen sharing was not allowed.")
    }

    /** Sound from the screen is captured with the share (SeeService), so Live must be told it can hear it. */
    @Volatile var shareAudio: Boolean = false

    @Volatile private var app: Context? = null
}
