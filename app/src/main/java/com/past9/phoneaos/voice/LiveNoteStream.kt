package com.past9.phoneaos.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * A live voice note, played while it is still being spoken (9 Dec 2026, his idea: "use the live model for the voice
 * note, so it comes in real time"). The computer's Live model reads the note and every piece of audio comes here at once
 * (event agent:evt:voice.note: { file, seq, rate, data } and a last { done }). Measured on his key: the first sound in
 * about 0.9 s, against 7.4 s of silence before the speech model's whole file.
 *
 * It plays under the same rule as any voice note that plays by itself (Settings, Voice, on by default; never over a phone
 * call or a live voice session), with his music dipped. The note's saved copy still lands in the chat as usual; a note
 * heard here is never played again from it ([heard]).
 */
object LiveNoteStream {
    private const val TAG = "LiveNote"

    /** Whether a note may play by itself right now: the autoplay setting, no call, no live session. Set by the app. */
    @Volatile var mayPlay: () -> Boolean = { false }

    /** Called just before a live note starts, so anything else speaking stops. Set by the app. */
    @Volatile var beforePlay: () -> Unit = {}

    private val played = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val skipped = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "aos-live-note").apply { isDaemon = true } }

    /** The live note sounding now, and whether he paused it (the chat's bubble and the notification show it). */
    data class Now(val file: String, val paused: Boolean)
    private val _now = kotlinx.coroutines.flow.MutableStateFlow<Now?>(null)
    val now: kotlinx.coroutines.flow.StateFlow<Now?> = _now

    private var controls: LiveNoteControls? = null

    @Volatile private var file: String? = null
    @Volatile private var track: AudioTrack? = null
    private var focus: AudioFocusRequest? = null
    private var written = 0L

    /** Was this note (by its file name on the computer) heard live? Its saved copy then never plays by itself. */
    fun heard(name: String): Boolean = name.isNotEmpty() && name in played

    /** True while a live note is sounding. */
    val playing: Boolean get() = track != null

    /** One event from the computer. */
    fun feed(context: Context, e: JSONObject) {
        val name = e.optString("file")
        if (name.isEmpty() || name in skipped) return
        val data = e.optString("data")
        if (name != file) {
            if (data.isEmpty()) return
            // A new note: it plays only when a voice note may play by itself now.
            if (!runCatching { mayPlay() }.getOrDefault(false)) { skipped += name; trim(skipped); return }
            start(context, name, e.optInt("rate", 24_000))
        }
        if (data.isNotEmpty()) {
            val pcm = runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull() ?: return
            writer.execute { val t = track; if (t != null && file == name) { t.write(pcm, 0, pcm.size); written += pcm.size } }
        }
        if (e.optBoolean("done")) writer.execute { if (file == name) drainAndEnd() }
    }

    private fun start(context: Context, name: String, rate: Int) {
        stop()
        runCatching { beforePlay() }
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = runCatching {
            AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min * 4, rate))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
        }.getOrNull() ?: run { Log.w(TAG, "no audio track"); skipped += name; return }
        val am = context.getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            .also { r -> runCatching { am?.requestAudioFocus(r) } }
        abandon = { focus?.let { r -> runCatching { am?.abandonAudioFocusRequest(r) } } }
        regain = { focus?.let { r -> runCatching { am?.requestAudioFocus(r) } } }
        file = name; track = t; written = 0L
        played += name; trim(played)
        runCatching { t.play() }
        _now.value = Now(name, false)
        controls = (controls ?: LiveNoteControls(context) { toggle() }).also { it.show(paused = false) }
        Log.i(TAG, "playing $name as it is spoken")
    }

    private var abandon: () -> Unit = {}
    private var regain: () -> Unit = {}

    /** The last piece is in: let what is buffered play out, then let go. Runs on the writer thread. */
    private fun drainAndEnd() {
        val t = track ?: return
        val frames = written / 2
        var deadline = System.currentTimeMillis() + 15_000
        while (track === t && System.currentTimeMillis() < deadline && runCatching { t.playbackHeadPosition.toLong() }.getOrDefault(frames) < frames) {
            // Paused: the rest waits for him, however long he takes.
            if (_now.value?.paused == true) deadline = System.currentTimeMillis() + 15_000
            Thread.sleep(50)
        }
        if (track === t) end()
    }

    /** He stopped it, or something else must speak. */
    fun stop() { if (track != null) end() }

    /**
     * Pause where it is (9 Dec 2026, "the ability to pause it"). What is still being spoken keeps coming and waits in
     * line, so Play carries on from the same word.
     */
    @Synchronized fun pause() {
        val t = track ?: return
        runCatching { t.pause() }
        _now.value = _now.value?.copy(paused = true)
        // His music comes back up while it waits.
        abandon()
        controls?.show(paused = true)
    }

    @Synchronized fun resume() {
        val t = track ?: return
        regain()
        runCatching { t.play() }
        _now.value = _now.value?.copy(paused = false)
        controls?.show(paused = false)
    }

    fun toggle() { if (_now.value?.paused == true) resume() else pause() }

    /** The note named [name] is the one sounding (or paused) now. */
    fun isCurrent(name: String): Boolean = name.isNotEmpty() && _now.value?.file == name

    @Synchronized private fun end() {
        val t = track ?: return
        track = null; file = null
        runCatching { t.pause(); t.flush(); t.stop() }
        runCatching { t.release() }
        abandon(); abandon = {}; regain = {}; focus = null
        _now.value = null
        controls?.hide()
        Log.i(TAG, "ended")
    }

    private fun trim(set: MutableSet<String>) { synchronized(set) { while (set.size > 50) set.remove(set.first()) } }
}

/** The notification and lock-screen / headphone controls of a live note: one button, Pause or Play. */
internal class LiveNoteControls(context: Context, private val toggle: () -> Unit) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(android.app.NotificationManager::class.java)
    private val action = app.packageName + ".TOGGLE_LIVE_NOTE"
    private var session: android.media.session.MediaSession? = null
    private var registered = false
    private val receiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: android.content.Intent?) { if (intent?.action == action) toggle() }
    }

    fun show(paused: Boolean) = runCatching {
        if (!registered) {
            androidx.core.content.ContextCompat.registerReceiver(app, receiver, android.content.IntentFilter(action), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        val media = session ?: android.media.session.MediaSession(app, "LiveVoiceNote").also {
            it.setCallback(object : android.media.session.MediaSession.Callback() {
                override fun onPause() = toggle()
                override fun onPlay() = toggle()
                override fun onStop() { LiveNoteStream.stop() }
            })
            it.isActive = true
            session = it
        }
        media.setMetadata(android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, app.getString(com.past9.phoneaos.R.string.app_name)).build())
        media.setPlaybackState(android.media.session.PlaybackState.Builder()
            .setActions(android.media.session.PlaybackState.ACTION_PLAY_PAUSE or android.media.session.PlaybackState.ACTION_PAUSE or
                android.media.session.PlaybackState.ACTION_PLAY or android.media.session.PlaybackState.ACTION_STOP)
            .setState(if (paused) android.media.session.PlaybackState.STATE_PAUSED else android.media.session.PlaybackState.STATE_PLAYING, 0L, 1f).build())
        manager.createNotificationChannel(android.app.NotificationChannel("voice_note_playback", app.getString(com.past9.phoneaos.R.string.app_name),
            android.app.NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) })
        val toggleIntent = android.app.PendingIntent.getBroadcast(app, 1, android.content.Intent(action).setPackage(app.packageName),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val open = android.app.PendingIntent.getActivity(app, 1,
            android.content.Intent(app, com.past9.phoneaos.MainActivity::class.java).putExtra("open", "chat"),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val label = app.getString(if (paused) com.past9.phoneaos.R.string.note_play else com.past9.phoneaos.R.string.note_pause)
        val n = android.app.Notification.Builder(app, "voice_note_playback")
            .setSmallIcon(if (paused) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            .setContentTitle(app.getString(com.past9.phoneaos.R.string.app_name))
            .setContentText(label)
            .setContentIntent(open)
            .setVisibility(android.app.Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(!paused)
            .setCategory(android.app.Notification.CATEGORY_TRANSPORT)
            .addAction(android.app.Notification.Action.Builder(if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause, label, toggleIntent).build())
            .setStyle(android.app.Notification.MediaStyle().setMediaSession(media.sessionToken).setShowActionsInCompactView(0))
            .build()
        manager.notify(NOTIFICATION_ID, n)
    }

    fun hide() = runCatching {
        manager.cancel(NOTIFICATION_ID)
        session?.release(); session = null
        if (registered) { runCatching { app.unregisterReceiver(receiver) }; registered = false }
    }

    companion object { const val NOTIFICATION_ID = 71205 }
}
