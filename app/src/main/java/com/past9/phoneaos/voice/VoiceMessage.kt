package com.past9.phoneaos.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Voice messages (9 Dec 2026, Ayanda: "rather let's just send my audio, pure audio, like how WhatsApp does it"). In the
 * main chat the mic records a voice message: a recording bar (red dot, timer, the mic's level, Delete, Send) stands in
 * for the message box and no words appear while he talks. Send hands the whole recording off as a take (voice/Takes.kt):
 * it goes to the agent as a voice message bubble from him, and the agent still gets text, written down from the whole
 * recording in ONE pass behind the scenes. The phone's live caption is kept out of sight as the fallback when that pass
 * fails.
 *
 * On the wire (agent-desktop-app 0.2.176): chat.sendOnce carries `dictation: {id, pending: true, caption, voice: true}`,
 * then `voice.takeAudio` the audio as always. The computer stores the row with `meta.voice = {file: "take-<id>.wav"}` and
 * serves the recording through `voice.noteAudio`. The phone's own rows carry `meta.voice = {take, file}`.
 */
object VoiceMessage {
    /** A voice message being recorded now: whose message box ([owner], as DictationHub names it) and since when. */
    data class Rec(val owner: Any?, val startedAt: Long)

    private val _rec = MutableStateFlow<Rec?>(null)
    val rec: StateFlow<Rec?> = _rec

    /** What the phone's own recogniser heard so far: never shown while he records, sent as the fallback caption. */
    @Volatile var caption: String = ""

    /** A recording shorter than this was a slip of the finger: Send throws it away, like WhatsApp. */
    const val MIN_MS = 500L

    fun began(owner: Any?, now: Long) { caption = ""; _rec.value = Rec(owner, now) }
    fun ended() { _rec.value = null }
    fun recording(owner: Any?): Boolean = _rec.value?.let { it.owner == owner } == true

    /** The ids the computer keeps a voice file for (its take ids); any other id falls back to text there. */
    val SERVER_ID = Regex("^[\\w-]{1,64}$")
    /** A note name the computer serves through voice.noteAudio (remote/RemoteRows.kt NOTE_NAME). */
    val NOTE_NAME = Regex("^[\\w-]{1,100}\\.wav$")

    /** The recording's name on the computer, or null when the computer keeps none for this id. */
    fun fileFor(takeId: String): String? = if (SERVER_ID.matches(takeId)) "take-$takeId.wav" else null

    /** The `dictation` object of a chat.sendOnce: a voice message says so with `voice: true`. */
    fun dictation(takeId: String, caption: String, voice: Boolean): JSONObject {
        val d = JSONObject().put("id", takeId).put("pending", true).put("caption", caption)
        if (voice) d.put("voice", true)
        return d
    }

    /** The meta's voice part for a voice message sent from this phone. */
    fun voiceMeta(takeId: String): JSONObject = JSONObject().put("take", takeId).apply { fileFor(takeId)?.let { put("file", it) } }

    private fun json(meta: String): JSONObject? = runCatching { JSONObject(meta.ifBlank { "{}" }) }.getOrNull()

    /** Is this row of his a voice message (the computer's `meta.voice = {file}`, or the phone's own `{take, file}`)? */
    fun isVoice(meta: String): Boolean {
        val m = json(meta) ?: return false
        return m.optJSONObject("voice") != null || m.optBoolean("voice")
    }

    /** The take id of a voice message: the phone's own, the dictation's, or read back out of the computer's file name. */
    fun takeIdOf(meta: String): String? {
        val m = json(meta) ?: return null
        val v = m.optJSONObject("voice")
        v?.optString("take")?.takeIf { it.isNotBlank() }?.let { return it }
        m.optJSONObject("dictation")?.optString("id")?.takeIf { it.isNotBlank() }?.let { return it }
        return v?.optString("file")?.let { Regex("^take-([\\w-]{1,64})\\.wav$").find(it)?.groupValues?.get(1) }
    }

    /** The name to ask the computer for (voice.noteAudio), or null when there is none. */
    fun fileNameOf(meta: String): String? {
        val m = json(meta) ?: return null
        m.optJSONObject("voice")?.optString("file")?.takeIf { NOTE_NAME.matches(it) }?.let { return it }
        return takeIdOf(meta)?.let { fileFor(it) }
    }

    /** 16 kHz mono PCM16 as a WAV file's bytes, for the player. */
    fun wav(pcm: ByteArray): ByteArray = DictationTape.header(pcm.size.toLong()) + pcm

    /**
     * Where this phone can play a voice message from, best first: the dictation's own tape (already a WAV), the take's
     * audio still queued (wrapped as a WAV into [cacheDir]), or the copy fetched from the computer ([linkedNotes]).
     * Null: the recording is only on the computer.
     */
    fun localFile(filesDir: File, cacheDir: File, takeId: String?, name: String?, linkedNotes: File? = null): File? {
        if (takeId != null && TakeQueue.ID.matches(takeId)) {
            File(filesDir, "dictation/$takeId.wav").takeIf { it.isFile && it.length() > DictationTape.HEADER }?.let { return it }
            val out = File(cacheDir, "voice-messages/$takeId.wav")
            if (out.isFile && out.length() > DictationTape.HEADER) return out
            val pcm = File(filesDir, "takes/$takeId.pcm")
            if (pcm.isFile && pcm.length() > 0) runCatching {
                out.parentFile?.mkdirs()
                val tmp = File(out.parentFile, out.name + ".part")
                tmp.writeBytes(wav(pcm.readBytes()))
                if (tmp.renameTo(out)) return out
            }
        }
        if (name != null && NOTE_NAME.matches(name)) {
            (linkedNotes ?: File(filesDir, "linked-notes")).let { File(it, name) }.takeIf { it.isFile && it.length() > DictationTape.HEADER }?.let { return it }
        }
        return null
    }

    /** The timer on the recording bar: m:ss. */
    fun timer(ms: Long): String = noteTime(ms.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())

    /**
     * The recording bar's level bars from the tape's 100 ms loudness blocks: the newest [count], oldest first, each 0..1
     * (speech is quiet on this scale, so it is lifted with a square root; a missing block is a flat bar).
     */
    fun bars(levels: FloatArray, count: Int): FloatArray {
        val out = FloatArray(count)
        val start = levels.size - count
        for (i in 0 until count) {
            val l = levels.getOrNull(start + i) ?: 0f
            out[i] = Math.sqrt((l * 4f).coerceIn(0f, 1f).toDouble()).toFloat()
        }
        return out
    }
}
