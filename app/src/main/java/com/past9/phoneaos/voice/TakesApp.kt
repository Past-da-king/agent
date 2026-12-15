package com.past9.phoneaos.voice

import android.content.Context
import android.util.Base64
import com.past9.phoneaos.App
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RemoteSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** The phone's one take queue (instant send, voice/Takes.kt), built on first use. */
object Takes {
    @Volatile private var flow: TakeFlow? = null
    private val watching = AtomicBoolean(false)

    fun of(context: Context): TakeFlow = flow ?: synchronized(this) { flow ?: build(context.applicationContext).also { flow = it } }

    /** At app start: takes that were waiting when the app closed carry on, and again every time a link comes up. */
    fun start(context: Context) {
        val f = of(context)
        f.resume()
        if (watching.getAndSet(true)) return
        val g = App.graph(context)
        g.scope.launch {
            RemoteHub.session.collect { s ->
                if (s != null) f.resume()
            }
        }
    }

    /**
     * The speech model for a pass written on this phone: its own setting (Settings extra [SpeechModel.SETTING_KEY]), else the
     * default, the same one the computer starts with. When linked the computer runs the pass with its own setting.
     */
    fun model(context: Context): String =
        App.graph(context).settings.extra(SpeechModel.SETTING_KEY)?.trim().takeIf { !it.isNullOrEmpty() } ?: SpeechModel.DEFAULT_MODEL

    private const val LINK_WAIT_MS = 8_000L
    /** One piece of a take: small enough that a drop costs a fraction of a second of audio, not the whole note. */
    private const val PIECE_BYTES = 256 * 1024
    /** Tries for ONE piece before the take gives up (each retry asks the computer where it really is). */
    private const val PIECE_TRIES = 5
    /** How many times a take may pick itself up on a new link before it is called failed. */
    private const val RESUMES = 6

    /** A failover can send the chat through a different computer than the background audio upload. */
    suspend fun ensureOn(context: Context, session: RemoteSession, id: String, chat: String?) {
        val status = session.call("voice.takeState", listOf(JSONObject().put("id", id))) as? JSONObject
        if (status?.optBoolean("ok") == true && status.optString("state") in setOf("queued", "running", "done", "failed")) return
        val flow = of(context)
        val take = flow.states.value[id]?.copy(chat = chat)
            ?: throw IOException("The recording is still waiting on this phone.")
        val pcm = flow.audio(id) ?: throw IOException("The recording is unavailable on this phone.")
        upload(session, take, pcm, JSONArray(PieceTranscriber.ownNames(context)), JSONArray(SpeechModel.languages()))
        val reply = session.call("voice.takeEnd", listOf(JSONObject().put("id", id).put("bytes", pcm.size))) as? JSONObject
        if (reply?.optBoolean("ok") != true) throw IOException("The computer has not received the complete recording.")
    }

    /** Opens (or reopens) the take and sends the pieces from the offset the computer says it has. Returns that offset. */
    private suspend fun upload(s: RemoteSession, take: Take, pcm: ByteArray, names: JSONArray, languages: JSONArray): Int {
        val start = JSONObject().put("id", take.id).put("caption", take.live).put("bytes", pcm.size)
            .put("names", names).put("languages", languages)
        take.chat?.let { start.put("chat", it) }
        val opened = s.call("voice.takeStart", listOf(start), 30_000) as? JSONObject ?: throw IOException("Your computer didn't answer.")
        if (!opened.optBoolean("ok")) throw IOException(opened.optString("error").ifBlank { "Your computer couldn't take that." })
        if (opened.optString("state") == "done") return pcm.size
        var at = opened.optInt("received", 0)
        if (at < 0 || at > pcm.size) at = 0
        while (at < pcm.size) {
            val end = minOf(pcm.size, at + PIECE_BYTES)
            val body = JSONObject().put("id", take.id).put("offset", at)
                .put("audio", JSONObject().put("\$b64", Base64.encodeToString(pcm.copyOfRange(at, end), Base64.NO_WRAP)))
            if (end >= pcm.size) body.put("last", true)
            var tries = 0
            while (true) {
                val r = s.call("voice.takeChunk", listOf(body), 60_000) as? JSONObject
                if (r != null && r.optBoolean("ok")) {
                    at = r.optInt("received", end).coerceAtLeast(end)
                    break
                }
                if (r != null) {
                    val have = r.optInt("received", -1)
                    if (have in 0..pcm.size && have != at) { at = have; break }
                }
                tries++
                if (tries >= PIECE_TRIES) throw IOException(r?.optString("error").orEmpty().ifBlank { "Your computer lost that piece." })
                delay(400L * tries)
            }
        }
        return at
    }


    private fun build(ctx: Context): TakeFlow {
        val g = App.graph(ctx)
        val env = object : TakeEnv {
            override fun linked() = RemoteHub.session.value != null || RemoteHub.link.value?.on == true

            /**
             * The take in 256 KB pieces (11 Dec 2026). An eight minute note used to cross the link as ONE 20 MB frame with a
             * 120 s deadline: every drop lost the whole thing and started it again from zero, and on the computer the frame
             * took seconds to assemble, which is what starved the link's pings. Now each piece is acknowledged, a drop costs
             * one piece, and the upload carries on from the offset the computer says it has, however many times it has to.
             */
            override suspend fun handOver(take: Take, pcm: ByteArray): Boolean {
                if (RemoteHub.session.value == null) {
                    withTimeoutOrNull(LINK_WAIT_MS) { RemoteHub.session.filterNotNull().first() } ?: return false
                }
                val names = JSONArray(PieceTranscriber.ownNames(ctx))
                val languages = JSONArray(SpeechModel.languages())
                var resumes = 0
                while (true) {
                    val s = RemoteHub.session.value ?: if (resumes < RESUMES) { delay(1_000L shl resumes++); continue } else return false
                    try {
                        upload(s, take, pcm, names, languages)
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The link went (or the computer restarted): a new one answers takeStart with what it already has.
                        if (resumes >= RESUMES) throw IOException(e.message ?: "Your computer didn't take that.")
                        delay(500L shl resumes)
                        resumes++
                    }
                }
                // Confirm the size: the computer runs the one pass only when every byte is there.
                for (attempt in 1..4) {
                    val s = RemoteHub.session.value
                    try {
                        if (s != null) {
                            val body = JSONObject().put("id", take.id).put("bytes", pcm.size)
                            val r = s.call("voice.takeEnd", listOf(body), 30_000) as? JSONObject
                            if (r != null && r.optBoolean("ok")) return true
                            // It is still short: another round picks up exactly where the computer says it is.
                            if (r != null && r.optInt("received", -1) in 0 until pcm.size) {
                                val have = r.optInt("received")
                                if (resumes < RESUMES) { resumes++; uploadFrom(have, take, pcm, names, languages); continue }
                            }
                            throw IOException(r?.optString("error").orEmpty().ifBlank { "Your computer couldn't take that." })
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (attempt == 4) throw IOException(e.message ?: "Your computer didn't take that.")
                    }
                    delay(1_000L * attempt)
                }
                return false
            }

            /** Carry on from a byte count the computer gave us, on whatever link is up now. */
            private suspend fun uploadFrom(have: Int, take: Take, pcm: ByteArray, names: JSONArray, languages: JSONArray) {
                val s = RemoteHub.session.value ?: return
                upload(s, take, pcm, names, languages)
            }

            override suspend fun writeHere(pcm: ByteArray): String? {
                val key = g.settings.voiceKey("gemini") ?: return null
                return withContext(Dispatchers.IO) { SpeechModel.transcribe(key, pcm, PieceTranscriber.ownNames(ctx), model = model(ctx)) }
            }

            override suspend fun replaceHere(take: Take, text: String) {
                val row = g.db.chat().byMeta("%\"id\":\"${take.id}\"%") ?: return
                val meta = JSONObject(row.meta.ifBlank { "{}" })
                val d = meta.optJSONObject("dictation") ?: JSONObject().put("id", take.id)
                if (d.optString("state") == "done") return
                meta.put("dictation", d.put("state", "done"))
                g.db.chat().update(row.copy(text = text, meta = meta.toString()))
            }

            override suspend fun retryRemote(id: String): Boolean {
                val s = RemoteHub.session.value ?: return false
                val r = s.call("voice.takeAudio", listOf(JSONObject().put("id", id).put("retry", true)), 30_000) as? JSONObject
                return r?.optBoolean("ok") == true
            }
        }
        return TakeFlow(TakeQueue(File(ctx.filesDir, "takes")), g.scope, env)
    }
}

/**
 * Carries the id of the take through a send, from the message box to wherever the message is delivered. [voice]: the
 * take is a voice message (voice/VoiceMessage.kt), shown as his recording, not as words.
 */
class TakeContext(val id: String, val voice: Boolean = false) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<TakeContext>
}
