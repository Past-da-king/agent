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
        abandon = { focus?.let { r -> runCatching { am?.abandonAudioFocusRequest(r) } }; focus = null }
        file = name; track = t; written = 0L
        played += name; trim(played)
        runCatching { t.play() }
        Log.i(TAG, "playing $name as it is spoken")
    }

    private var abandon: () -> Unit = {}

    /** The last piece is in: let what is buffered play out, then let go. Runs on the writer thread. */
    private fun drainAndEnd() {
        val t = track ?: return
        val frames = written / 2
        val deadline = System.currentTimeMillis() + 15_000
        while (track === t && System.currentTimeMillis() < deadline && runCatching { t.playbackHeadPosition.toLong() }.getOrDefault(frames) < frames) Thread.sleep(50)
        if (track === t) end()
    }

    /** He stopped it, or something else must speak. */
    fun stop() { if (track != null) end() }

    @Synchronized private fun end() {
        val t = track ?: return
        track = null; file = null
        runCatching { t.pause(); t.flush(); t.stop() }
        runCatching { t.release() }
        abandon(); abandon = {}
        Log.i(TAG, "ended")
    }

    private fun trim(set: MutableSet<String>) { synchronized(set) { while (set.size > 50) set.remove(set.first()) } }
}
