package com.past9.phoneaos.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import com.past9.phoneaos.assist.LiveDiag
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The voice call, entirely in Kotlin. No WebView, no AudioContext, no browser permission model.
 *
 * This replaces the headless web page that used to run the call. Every bug that cost us a round trip
 * came from that seam: a suspended AudioContext silently dropping every captured sample, getUserMedia
 * refused because the app was backgrounded, the page never opening the gateway connection, the orb not
 * knowing its own call id. None of those failure modes exist here — AudioRecord either opens or throws,
 * and the socket is the same socket the whole time.
 *
 * Wire format is Gemini Live (BidiGenerateContent):
 *   up   — 16 kHz mono PCM16, base64, as realtimeInput.audio
 *   down — 24 kHz mono PCM16, base64, in serverContent.modelTurn.parts[].inlineData.data
 * Those two rates are fixed by the API and are deliberately different; resampling is not needed
 * because each direction gets its own AudioRecord/AudioTrack configured for its own rate.
 */
class LiveSession(
    /** Where to connect: [LiveAuth.keyUrl] with this phone's key, or a token URL from the linked computer. */
    @Volatile private var url: String,
    @Volatile private var model: String,
    @Volatile private var voice: String,
    private val systemInstruction: String,
    /** BCP-47 speech language. Pinned because his English was transcribed as French/German/Italian. */
    private val language: String = "en-US",
    private val tools: JSONArray?,
    /**
     * DICTATION mode: text out instead of audio, and no voice or tools.
     *
     * Voice notes stream through this same client so the transcript arrives WHILE he speaks rather
     * than after he stops — waiting for a batch upload at the end meant standing there watching a
     * spinner before he could send. Same Live model as the call, so both hear him identically.
     */
    private val dictation: Boolean = false,
    /** A fresh URL for a reconnect (a token is good for one new call), run off the main thread. Null keeps [url]. */
    private val renew: (() -> String?)? = null,
    /** How turns are taken and a long conversation kept (patience, wait-for-me, language, vocabulary). Dictation ignores it. */
    tuning: LiveTuning = LiveTuning(),
    /** True: his other sound keeps playing and only dips while the agent speaks ([DuckFocus]). False: a call that takes over the audio. */
    private val shareAudio: Boolean = false,
    private val onEvent: (Event) -> Unit,
) : LiveLink {
    /** Non-null while "Listen with me" is on: what the phone played goes to the model after he speaks. */
    @Volatile var playbackMix: PlaybackMix? = null
        set(value) {
            // What the capture keeps must never be our own voice coming back (see [EchoGuard]).
            field = value
            value?.ownEcho = if (dictation) null else { pcm, n -> echoGuard.isOwnVoice(pcm, n) }
        }
    @Volatile private var duck: DuckFocus? = null
    private var echo: android.media.audiofx.AcousticEchoCanceler? = null
    /**
     * Tells the agent's own voice, coming back in through the microphone or a capture, apart from a person speaking. The
     * model hearing itself is what made it repeat itself and interrupt itself (5 Dec 2026).
     */
    private val echoGuard = EchoGuard()
    /**
     * Holds the microphone back while the speaker is sounding, so a loudspeaker call never hears itself and the
     * model never answers its own voice (5 Dec 2026). Whoever is louder than the echo - Ayanda - still gets in.
     */
    private val echoGate = EchoGate()
    /** The belt to that brace: drops a "user" line that is really the agent's own words coming back. */
    private val selfHeard = SelfHeard()
    @Volatile private var agentSpeaking = false
    /**
     * He talked over the agent and the phone stopped its voice: the rest of that answer, still arriving from Live,
     * is dropped until Live says it was interrupted or the turn is over. Otherwise it would start talking again.
     */
    @Volatile private var cutByHim = false
    /** Times the phone itself stopped the agent because he talked over it, for the call notes. */
    @Volatile private var bargeCuts = 0
    private val micGate = MicGate()
    /**
     * The model this session is actually connected with, after the token or a fallback chose one. The finished call's
     * record keeps it, so the next real call proves which model answered instead of leaving it to be inferred.
     */
    val modelUsed: String get() = model

    sealed class Event {
        object Connected : Event()
        object SetupComplete : Event()
        /** The microphone is recording (speech from now on is kept and goes out as soon as the connection is ready). */
        object MicReady : Event()
        data class Speaking(val on: Boolean) : Event()
        data class Transcript(val who: String, val text: String) : Event()
        /** Where the voice is coming out now — earphones or the loudspeaker. Fires again on a change. */
        data class Route(val route: AudioRoute.Route) : Event()
        /** Loudness 0..1 of his voice (`mine`) or the model's, about ten times a second, for the orb. */
        data class Level(val mine: Boolean, val value: Float) : Event()
        data class ToolCall(val id: String, val name: String, val args: JSONObject) : Event()
        /** The connection went and a new one is being opened on the same conversation. */
        object Reconnecting : Event()
        /** [code] is the WebSocket close code when the server closed it (0 when not known). */
        data class Closed(val reason: String, val code: Int = 0) : Event()
        data class Failed(val error: String) : Event()
        /**
         * How far the server has got with what it is doing: [status] is IN_PROGRESS while it is still working (including
         * background reasoning, which is what a proactive answer looks like before it speaks) and IDLE when it has
         * finished. Arrives with turnComplete (serverContent.interactionStatus).
         */
        data class Interaction(val status: String) : Event()
    }

    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // a websocket that is merely quiet is not dead
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var ws: WebSocket? = null
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    /** The call's voice waiting to be played; null for dictation, which plays nothing. */
    @Volatile private var speaker: PlaybackQueue? = null
    /** Other sound steps aside for the call and comes back after (see [MediaHold]). Given by the caller, or made on first use. */
    @Volatile private var media: MediaHold? = null
    private val running = AtomicBoolean(false)
    /** Every video frame that really went out (see [videoFrames]). */
    private val framesSent = java.util.concurrent.atomic.AtomicInteger(0)
    private val ready = AtomicBoolean(false)
    private val micOpen = AtomicBoolean(false)
    @Volatile private var muted = false

    /**
     * A call outlives one connection. Google closes a Live connection after about ten minutes (it warns
     * with goAway first) and networks drop; calls used to simply die there (seen 7 Oct 23:52-00:03:
     * "sent ping but didn't receive pong" after 30 pings). Now the session hands us a resumption handle
     * as it goes, and on goAway or an unexpected drop we reconnect with it and carry on the same
     * conversation, mic and speaker untouched. Dictation is short and doesn't bother.
     */
    private val resumable = !dictation
    @Volatile private var resumeHandle: String? = null
    /** Turned off if this model rejects the resumption fields, so a call still works without them. */
    @Volatile private var resumeFields = true
    /** Bytes of his voice actually put on the wire: a call that silently sends nothing shows up as 0. */
    @Volatile private var micBytes = 0L
    /** The 1007 retry after warm-up: rebuild the setup without the watching tools, so a model that refuses them still gets a call. */
    @Volatile private var minimalTools = false
    @Volatile private var retries = 0
    @Volatile private var everReady = false
    /** Turned off if this model rejects the turn-taking or vocabulary fields, so a call still starts with the server's defaults. */
    @Volatile private var tuneFields = true
    /**
     * Proactive watching (`proactivity` + the turn coverage frames need), on for a call. Turned off if a model refuses
     * those fields, so a phone on an older model still gets a call. See [LiveProactive].
     */
    @Volatile private var proactiveFields = true
    /** Tries before the first setup completes: one quick retry, two when a refused field was just dropped. */
    @Volatile private var maxFirstRetries = 1

    /** The turn-taking and vocabulary the next setup carries; replaced when the voice learns the names it will hear. */
    @Volatile var tune: LiveTuning = tuning

    /** Anything meant for the model waits here while he is speaking (see [TurnHold]). */
    private val hold = TurnHold(noiseHoldMs = NOISE_HOLD_MS, limit = 40)
    /** The assistant's call (it shares the audio): what he says is answered and what he is told is said. See [Insist]. */
    private val insist: Insist? = if (shareAudio && !dictation) Insist() else null
    private val flusher = AtomicBoolean(false)
    private val manual: Boolean get() = tune.waitForMe && !dictation

    /** Wait-for-me mode: true between his "Tap to talk" and "I'm done". Audio is only sent while it is true. */
    @Volatile private var turnOpen = false
    val talking: Boolean get() = turnOpen

    /** Wait-for-me: marks the start of his turn. Audio goes out from now until [endTurn]. */
    fun beginTurn() {
        if (!manual || turnOpen) return
        turnOpen = true
        hold.voice(System.currentTimeMillis())
        gate.submit(ACTIVITY_START) { ws?.send(it) }
    }

    /** Wait-for-me: marks the end of his turn, so the model answers now (and not before). */
    fun endTurn() {
        if (!manual || !turnOpen) return
        turnOpen = false
        gate.submit(ACTIVITY_END) { ws?.send(it) }
    }

    /** Sends held messages once he has been quiet; a small thread for the life of the session. */
    private fun startFlusher() {
        if (flusher.getAndSet(true)) return
        thread(name = "aos-live-hold", isDaemon = true) {
            while (running.get()) {
                runCatching { Thread.sleep(250) }
                if (!ready.get()) continue
                if (manual && turnOpen) { hold.voice(System.currentTimeMillis()); continue }
                // Notes first, then everything to be said as ONE turn: a second completed turn would cut off the answer to the first.
                val (spoken, notes) = hold.due(System.currentTimeMillis()).partition { it.turnComplete }
                notes.forEach { sendClient(it.text, false) }
                if (spoken.isNotEmpty()) say(spoken.joinToString("\n\n") { it.text })
                insist?.due(System.currentTimeMillis(), hold.modelBusy || agentSpeaking)?.let { again -> Log.i(TAG, "no answer, asking again"); hold.asked(System.currentTimeMillis()); sendClient(again, true) }
            }
        }
    }

    /** A turn the model is to say out loud. */
    private fun say(text: String) {
        val now = System.currentTimeMillis()
        hold.asked(now)
        insist?.told(text, now)
        sendClient(text, true)
    }

    /**
     * Context the model needs to be honest about what it has, not something to say: sent with turnComplete false and
     * told not to be read out. Used only when the share starts, stops, or the frames stall (Ayanda, 5 Dec 2026).
     */
    fun sendContext(text: String): Boolean = sendClient(text, false)

    private fun sendClient(text: String, turnComplete: Boolean): Boolean {
        val msg = JSONObject().put("clientContent", JSONObject()
            .put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))))
            .put("turnComplete", turnComplete))
        return ws?.send(msg.toString()) == true
    }

    /** His voice, heard in a chunk of microphone sound: holds back anything for the model while he talks. */
    private fun heard(pcm: ByteArray, n: Int) { if (loudness(pcm, n) >= HOLD_LOUD) hold.voice(System.currentTimeMillis()) }

    override fun start() {
        if (running.getAndSet(true)) return
        connect()
    }

    /** Speech heard before the connection is ready waits here, in order, and is sent the moment setup completes. */
    private val gate = SendGate(MAX_PRE_CHUNKS)

    /**
     * Opens the microphone and the speaker NOW, before there is anything to connect to (the token may still be on its
     * way). What he says meanwhile is kept and sent once the connection is ready, so nothing is lost and nothing waits.
     */
    fun prepare(am: AudioManager?) {
        running.set(true)
        openAudio(am)
    }

    /** Connects a prepared session (see [prepare]). A blank [newModel] or [newVoice] keeps what was given at the start. */
    fun connectTo(newUrl: String, newModel: String, newVoice: String) {
        url = newUrl
        if (newModel.isNotBlank()) model = newModel
        if (newVoice.isNotBlank()) voice = newVoice
        if (running.get()) connect()
    }

    /** Where the voice goes when it is not this phone's speaker (a call inside the browser). */
    @Volatile private var external: ExternalAudio? = null

    /**
     * The call's sound lives somewhere else: no AudioRecord, no AudioTrack, no audio focus and no route. What the
     * model says goes to [out]; what the other side says comes in through [sendAudio].
     */
    override fun openExternalAudio(out: ExternalAudio) {
        if (micOpen.getAndSet(true)) return
        external = out
    }

    /**
     * A call placed from the watch: each direction of the sound is either this phone's or the watch's. [phoneMic] false means the
     * caller's voice arrives through [sendAudio] (the watch's mic); [out] non-null sends the model's voice there instead of to this
     * phone's speaker. Both phone's: the same as [openAudio]. Capture here keeps the platform's echo canceller when the phone also plays.
     */
    fun openSplit(am: AudioManager?, phoneMic: Boolean, out: ExternalAudio?) {
        if (micOpen.getAndSet(true)) return
        if (out != null) external = out
        else {
            if (am != null) {
                requestFocus(am)
                router = AudioRouter(am) { onEvent(Event.Route(it)) }.also { it.start() }
            }
            startPlayback()
        }
        if (phoneMic) startCapture()
    }

    /** 16 kHz mono PCM16 from outside the phone, sent as the caller's voice. False when it was not sent (not ready, muted, ended). */
    override fun sendAudio(pcm: ByteArray): Boolean {
        runCatching { micBytes += pcm.size.toLong(); if (micBytes == pcm.size.toLong() || micBytes % 32_000 < pcm.size) com.past9.phoneaos.assist.LiveDiag.note("mic sent " + micBytes + " bytes") }
        if (!running.get() || !micOpen.get() || muted || !ready.get() || pcm.isEmpty()) return false
        if (manual && !turnOpen) return false
        heard(pcm, pcm.size)
        return ws?.send(audioMessage(pcm, pcm.size)) == true
    }

    private fun connect() {
        startFlusher()
        ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
            com.past9.phoneaos.assist.LiveDiag.note("socket open")
                if (webSocket !== ws) return
                LiveTiming.mark("ws_open")
                onEvent(Event.Connected)
                webSocket.send(setupMessage().toString())
                LiveTiming.mark("setup_sent")
            }

            override fun onMessage(webSocket: WebSocket, text: String) { if (webSocket === ws) handle(text) }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) { if (webSocket === ws) handle(bytes.utf8()) }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            com.past9.phoneaos.assist.LiveDiag.note("socket error: " + (t.message ?: t::class.java.simpleName))
                if (webSocket !== ws) return
                Log.w(TAG, "socket failed: ${t.message}")
                if (!tryReconnect("failed: ${t.message}")) { onEvent(Event.Failed(t.message ?: "connection failed")); stop() }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) Log.i(TAG, "server closing $code $reason")
                runCatching { webSocket.close(1000, null) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            com.past9.phoneaos.assist.LiveDiag.note("socket closed " + code + " " + reason.take(40))
                if (webSocket !== ws) return
                Log.i(TAG, "socket closed $code $reason")
                // 1007: this model refused a setup field. Try once more without the resumption fields.
                // First the turn-taking and vocabulary fields go (the call still works with the server's defaults), then resumption.
                if (code == 1007 && !ready.get() && (minimalTools && tools != null || proactiveFields || tuneFields || resumeFields)) {
                    // The newest fields go first: proactive watching, then turn-taking, then resumption. A call is worth
                    // more than any one of them, so the session always ends up with the most it is allowed.
                    if (!minimalTools && tools != null) minimalTools = true
                    else if (proactiveFields) proactiveFields = false
                    else if (tuneFields) tuneFields = false else { resumeFields = false; resumeHandle = null }
                    maxFirstRetries = 2
                    Log.w(TAG, "setup refused ($reason): retrying with ${if (minimalTools) "the plain tool set" else if (!proactiveFields) "no proactive fields" else if (!tuneFields && resumeFields) "default turn-taking" else "no resumption"}")
                    if (tryReconnect("setup refused: $reason")) return
                }
                if (!tryReconnect("closed $code $reason")) {
                    // Closed before the call ever got going (a bad key, a refused model): say why, not a bare "Call ended".
                    onEvent(if (!everReady) Event.Failed(reason.ifBlank { "The call could not start." }) else Event.Closed(reason.ifBlank { "closed" }, code)); stop()
                }
            }
        })
    }

    /** The call is still wanted but the connection went: open a new one on the same session. False when giving up. */
    private fun tryReconnect(why: String): Boolean {
        if (!running.get() || !resumable || retries >= 4) return false
        // Nothing to resume (it never got going): one quick retry only, for a flaky first connection.
        if (resumeHandle == null && everReady && resumeFields) return false
        if (!everReady && retries >= maxFirstRetries) return false
        retries++
        ready.set(false)
        gate.close()
        val old = ws; ws = null
        runCatching { old?.cancel() }
        if (everReady) onEvent(Event.Reconnecting)
        Log.i(TAG, "reconnecting (try $retries, ${if (resumeHandle != null) "resuming" else "fresh"}) after $why")
        thread(name = "aos-live-reconnect", isDaemon = true) {
            Thread.sleep(400L * (1 shl (retries - 1)).coerceAtMost(8))
            renew?.let { r -> runCatching { r() }.getOrNull()?.let { url = it } }
            if (running.get()) connect()
        }
        return true
    }

    /**
     * The instruction is asked for each time a setup goes out (the first connect and every fresh reconnect), so it holds
     * what is going on NOW, not what was true when the session object was made. Null keeps the one it was built with.
     */
    @Volatile private var systemProvider: (() -> String)? = null
    fun systemFrom(provider: () -> String) { systemProvider = provider }

    /** The instruction a setup carries right now. */
    fun currentSystem(): String = systemProvider?.let { runCatching { it() }.getOrNull() } ?: systemInstruction

    /**
     * Gives the model something to know, with no answer asked for: a client turn with turnComplete false. It sits in the
     * conversation and the model uses it on the next thing the user says. False when the line is not up yet.
     */
    fun note(text: String, keep: Boolean = false): Boolean {
        if (!ready.get()) { if (keep) hold.keep(text, false, System.currentTimeMillis()); return keep }
        if (hold.offer(text, false, System.currentTimeMillis())) return true
        return sendClient(text, false)
    }


    /** The same tools with watch_for and stop_watching taken out, for a model that refuses the setup. */
    private fun toolsWithoutWatch(all: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until all.length()) {
            val entry = all.optJSONObject(i) ?: continue
            val fns = entry.optJSONArray("functionDeclarations")
            if (fns == null) { out.put(entry); continue }
            val kept = JSONArray()
            for (k in 0 until fns.length()) {
                val fn = fns.optJSONObject(k) ?: continue
                val name = fn.optString("name")
                if (name == "watch_for" || name == "stop_watching") continue
                kept.put(fn)
            }
            out.put(JSONObject().put("functionDeclarations", kept))
        }
        return out
    }

    /** The setup frame this session would send (internal so a test can read the exact wire shape). */
    internal fun setupMessage(): JSONObject {
        // AUDIO even for dictation. The live model REFUSES text-only:
        //   1007 The requested combination of response modalities (TEXT) is not supported by the
        //   model. models/gemini-3.1-flash-live-preview
        // So the reply comes back as audio and is simply discarded — with playback disabled there is
        // no AudioTrack to write it to. inputAudioTranscription is what we actually came for.
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put(
                "speechConfig",
                // Without a language the model guessed his accent: all four 11 Sep sessions had English
                // transcribed as German, French or Italian.
                JSONObject().apply {
                    // Dictation always pins its language. A call pins it too unless the setting says to follow whatever is spoken.
                    LiveTuning.languageToPin(!dictation && tune.autoLanguage, language)?.let { put("languageCode", it) }
                    put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice.ifEmpty { "Puck" })))
                }
            )
        val setup = JSONObject()
            .put("model", if (model.startsWith("models/")) model else "models/$model")
            .put("generationConfig", generation)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", currentSystem())))
            )
            // Transcripts both ways so the call can be written to Voice history like any other session.
            .put("inputAudioTranscription", if (dictation || !tuneFields) JSONObject() else tune.inputTranscription())
            .put("realtimeInputConfig", if (dictation || !tuneFields) JSONObject().put("automaticActivityDetection", JSONObject()) else tune.realtimeInputConfig())
        // Only the call needs to hear ITSELF back; dictation only ever wants his own words.
        if (!dictation) setup.put("outputAudioTranscription", JSONObject())
        // Proactive watching: the model speaks unprompted when a frame matches what it was told to watch for. Set on
        // every call and harmless when no frames flow (it costs nothing until a frame arrives): the turn coverage is what
        // "the model's turn includes all video" means, and proactiveVideo is what lets a frame start a turn by itself.
        if (!dictation && proactiveFields) {
            setup.put("proactivity", LiveProactive.json(LiveProactive.supportsVideo(model)))
            if (tuneFields) setup.getJSONObject("realtimeInputConfig").put("turnCoverage", tune.turnCoverage)
        }
        if (tools != null && !dictation) setup.put("tools", if (minimalTools) toolsWithoutWatch(tools) else tools)
        if (resumable && resumeFields) {
            setup.put("sessionResumption", JSONObject().apply { resumeHandle?.let { put("handle", it) } })
            // Without compression an audio session ends at ~15 minutes however often we reconnect.
            setup.put("contextWindowCompression", if (tuneFields && !dictation) tune.compression() else JSONObject().put("slidingWindow", JSONObject()))
        }
        return JSONObject().put("setup", setup)
    }

    /** One server frame, as the socket delivers it (internal so the call's own behaviour can be tested). */
    internal fun handle(raw: String) {
        try {
            val m = JSONObject(raw)
            if (m.has("setupComplete")) {
                LiveTiming.mark("setup_complete")
                Log.i(TAG, "setup complete${if (everReady) " (reconnected)" else ""}")
                ready.set(true); retries = 0
                gate.open { ws?.send(it) }
                // A reconnect in the middle of his turn: the new connection needs to know the turn is open.
                if (manual && turnOpen) ws?.send(ACTIVITY_START)
                val again = everReady; everReady = true
                if (!again) onEvent(Event.SetupComplete) else onEvent(Event.Speaking(false))
                return
            }
            m.optJSONObject("sessionResumptionUpdate")?.let { u ->
                if (u.optBoolean("resumable") && u.optString("newHandle").isNotBlank()) resumeHandle = u.optString("newHandle")
                return
            }
            m.optJSONObject("goAway")?.let { g ->
                // Google is about to end this connection: move to a fresh one now, while it's clean.
                Log.i(TAG, "goAway, time left ${g.optString("timeLeft")}")
                if (!tryReconnect("goAway")) Log.w(TAG, "goAway and no way to resume")
                return
            }
            m.optJSONObject("toolCall")?.let { tc ->
                insist?.answered(System.currentTimeMillis())
                val calls = tc.optJSONArray("functionCalls") ?: JSONArray()
                for (i in 0 until calls.length()) {
                    val c = calls.optJSONObject(i) ?: continue
                    onEvent(
                        Event.ToolCall(
                            c.optString("id"),
                            c.optString("name"),
                            c.optJSONObject("args") ?: JSONObject()
                        )
                    )
                }
                return
            }
            val sc = m.optJSONObject("serverContent") ?: run {
                if (dictation) Log.d(TAG, "frame(no serverContent): ${raw.take(220)}")
                return
            }
            if (dictation) Log.d(TAG, "serverContent keys: ${sc.keys().asSequence().toList()}")
            // The model was cut off mid-sentence: drop anything still queued or it talks over itself.
            if (sc.optBoolean("interrupted") || sc.optBoolean("turnComplete")) cutByHim = false
            if (sc.optBoolean("interrupted")) {
                hold.model(false, System.currentTimeMillis())
                val q = speaker
                if (q != null) q.interrupt()
                else if (external != null) { runCatching { external?.flush() }; onEvent(Event.Speaking(false)) }
                else { runCatching { track?.pause(); track?.flush(); track?.play() }; onEvent(Event.Speaking(false)) }
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }
                ?.let { text ->
                    // The agent hearing itself through the speaker: never his line, never his turn, never context.
                    if (selfHeard.isOwnVoice(text)) {
                        LiveDiag.note("self-heard line dropped: " + text.take(40))
                    } else {
                        insist?.heard(text, System.currentTimeMillis()); hold.words(System.currentTimeMillis()); hold.asked(System.currentTimeMillis()); onEvent(Event.Transcript("in", text))
                    }
                }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }
                ?.let { text -> selfHeard.agentSaid(text); onEvent(Event.Transcript("out", text)) }

            val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null && !sc.optBoolean("interrupted")) {
                // The model is mid-answer: anything meant for it waits (a client turn would cut in on it).
                hold.model(true, System.currentTimeMillis())
                if (speaker == null) onEvent(Event.Speaking(true))
                if ((0 until parts.length()).any { parts.optJSONObject(it)?.has("inlineData") == true }) insist?.answered(System.currentTimeMillis())
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data")
                    if (!data.isNullOrEmpty() && !cutByHim) {
                        val pcm = Base64.decode(data, Base64.DEFAULT)
                        LiveTiming.mark("first_audio_in")
                        // Queued, never written from this thread: a blocked write here delayed every later frame,
                        // the "interrupted" one included.
                        speaker?.enqueue(pcm) ?: runCatching { external?.play(pcm) }
                    }
                }
            }
            sc.optString("interactionStatus").takeIf { it.isNotBlank() && it != "INTERACTION_STATUS_UNSPECIFIED" }
                ?.let { onEvent(Event.Interaction(it)) }
            if (sc.optBoolean("turnComplete")) { hold.model(false, System.currentTimeMillis()); insist?.turnOver(System.currentTimeMillis()) }
            if (sc.optBoolean("turnComplete") || sc.optBoolean("generationComplete")) {
                val q = speaker
                if (q != null) q.turnComplete() else onEvent(Event.Speaking(false))
            }
        } catch (e: Exception) {
            Log.w(TAG, "bad frame: ${e.message}")
        }
    }

    /**
     * He is talking over the agent: stop its voice here and now. Live's server cuts the answer off when its own voice
     * detection hears him, but on the loudspeaker that came late or never, and he could not stop it (8 Dec 2026).
     */
    private fun cutOff() {
        if (cutByHim) return
        cutByHim = true
        bargeCuts++
        val q = speaker
        if (q != null) q.interrupt()
        else if (external != null) { runCatching { external?.flush() }; onEvent(Event.Speaking(false)) }
        else { runCatching { track?.pause(); track?.flush(); track?.play() }; onEvent(Event.Speaking(false)) }
    }

    /** Send a text turn as if the operator had said it — used to deliver the agent's briefing. */
    override fun announce(text: String) {
        // Never while he is mid-sentence: a completed client turn makes the model answer at once, on top of him.
        if (!ready.get()) { hold.keep(text, true, System.currentTimeMillis()); return }
        if (hold.offer(text, true, System.currentTimeMillis())) return
        say(text)
    }

    override fun sendToolResult(id: String, name: String, result: JSONObject) {
        val response = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("response", result)
        ws?.send(
            JSONObject().put(
                "toolResponse",
                JSONObject().put("functionResponses", JSONArray().put(response))
            ).toString()
        )
    }

    /**
     * Put an image in the model's view — a screenshot a PC tool just took. Sent as one realtime video
     * frame, the same channel the desktop orb's vision mode streams on, right after the tool's reply.
     */
    fun sendImage(base64: String, mimeType: String) {
        ws?.send(
            JSONObject().put(
                "realtimeInput",
                JSONObject().put("video", JSONObject().put("data", base64).put("mimeType", mimeType))
            ).toString()
        )
    }

    /**
     * One video frame for the model to watch: `realtimeInput.video`, a JPEG. The Live API takes at most ONE frame a
     * second (https://ai.google.dev/gemini-api/docs/live-api/capabilities#send-video), so the caller's governor is what
     * decides the rate; this only refuses to send when the socket is not there.
     *
     * False when nothing went (not connected, or the socket refused it), so a caller can count what really got out.
     */
    fun sendVideo(base64: String, mimeType: String = "image/jpeg"): Boolean {
        if (!ready.get() || base64.isEmpty()) return false
        val ok = ws?.send(
            JSONObject().put(
                "realtimeInput",
                JSONObject().put("video", JSONObject().put("data", base64).put("mimeType", mimeType))
            ).toString()
        ) == true
        if (ok) framesSent.incrementAndGet()
        return ok
    }

    /** Video frames this session has actually put on the wire, for the stats the watch bar shows. */
    fun videoFrames(): Int = framesSent.get()

    /**
     * Stop LISTENING without ending the session — for when he is talking to someone else in the room
     * and does not want the agent answering every sentence. The socket, the voice and any tool still
     * running carry on; only his microphone stops being sent.
     */
    fun setMuted(m: Boolean) {
        if (muted == m) return
        muted = m
        if (m) {
            // Tell the model the stream has paused, or its voice-activity detector sits waiting for
            // the end of a sentence that was cut off mid-word and never replies to what it did hear.
            runCatching {
                ws?.send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString())
            }
            onEvent(Event.Level(true, 0f))
        }
    }

    val isMuted: Boolean get() = muted

    /** The connection is set up and ready for audio and pictures (false while connecting or reconnecting). */
    val isReady: Boolean get() = ready.get()

    /**
     * Open the mic and the speaker and start streaming. Called on ANSWER, never during the ring — the
     * app has no microphone foreground-service type until then, so opening earlier would be refused.
     */
    /**
     * @param playback false for DICTATION — capture only. A voice note has nothing to play back, and
     *   putting the device in communication mode + speakerphone for it would duck his music and
     *   hijack the audio route for what is really just typing.
     */
    fun openAudio(am: AudioManager?, playback: Boolean = true) {
        if (micOpen.getAndSet(true)) return
        if (!playback) {
            startCapture()
            return
        }
        // Communication mode, routed to his EARPHONES when he is wearing any and to the loudspeaker
        // when he is not. Never the earpiece (the default for USAGE_VOICE_COMMUNICATION): this is a
        // hands-free agent, not a phone held to the ear. It used to force the loudspeaker always,
        // which is why it talked out of the phone with earphones in — see AudioRoute.
        if (am != null) {
            if (shareAudio) duck = DuckFocus.android(am)
            else {
                requestFocus(am)
                router = AudioRouter(am) { onEvent(Event.Route(it)) }.also { it.start() }
            }
        }
        startPlayback()
        startCapture()
    }

    private fun startPlayback() {
        try {
            val min = AudioTrack.getMinBufferSize(
                OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    // The agent's voice is never capturable: not by a screen-audio capture ("Listen with me", a screen
                    // recording, a cast), so it can never come back in as something the phone was playing.
                    AudioAttributes.Builder()
                        .setUsage(if (shareAudio) AudioAttributes.USAGE_ASSISTANT else AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .apply {
                            if (android.os.Build.VERSION.SDK_INT >= 29) {
                                setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                            }
                        }.build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUT_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(min, OUT_RATE)) // ~0.5s of slack against jitter
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .apply { play() }
            val out = track
            speaker = PlaybackQueue(object : PlaybackQueue.Sink {
                override fun write(pcm: ByteArray) { out?.write(pcm, 0, pcm.size) }
                override fun flush() { runCatching { out?.pause(); out?.flush(); out?.play() } }
            }, { on -> agentSpeaking = on; echoGate.speaking(on); duck?.speaking(on); onEvent(Event.Speaking(on)) }, { v -> onEvent(Event.Level(false, v)) },
                // Every piece of the agent's voice, on its way to the speaker, is the reference the guard matches against.
                { pcm -> echoGuard.played(pcm, OUT_RATE); echoGate.played(pcm) }).also { it.start() }
        } catch (e: Exception) {
            Log.w(TAG, "playback failed: ${e.message}")
            onEvent(Event.Failed("speaker unavailable: ${e.message}"))
        }
    }

    private fun startCapture() {
        try {
            val min = AudioRecord.getMinBufferSize(
                IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val bufBytes = maxOf(min, IN_RATE / 5 * 2) // ~200ms
            @Suppress("MissingPermission")
            val rec = AudioRecord(
                // VOICE_COMMUNICATION gives us the platform's echo canceller, so the model does not
                // hear itself through the speaker and interrupt its own sentences.
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                IN_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                onEvent(Event.Failed("microphone unavailable"))
                return
            }
            recorder = rec
            // Always on, not only with "Listen with me": on the loudspeaker this is the first line of defence, and an
            // ordinary call had none at all (5 Dec 2026). Best effort: not every phone offers one.
            echo = runCatching { android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            LiveDiag.note("echo cancel: " + if (echo == null) "absent" else "on")
            rec.startRecording()
            LiveTiming.mark("mic_started")
            onEvent(Event.MicReady)
            thread(name = "aos-mic", isDaemon = true) {
                val buf = ByteArray(CHUNK_BYTES)
                while (running.get() && micOpen.get()) {
                    val n = rec.read(buf, 0, buf.size)
                    // An error read returns at once: wait a moment so a dead microphone never spins a core.
                    if (n <= 0) { runCatching { Thread.sleep(20) }; continue }
                    val mix = playbackMix
                    // Muted but listening along: his voice is blanked, what is playing is still kept.
                    if (muted) { if (mix == null) continue; buf.fill(0) }
                    // The agent's own voice, back in through the microphone: not sent, so the model never hears itself,
                    // never transcribes its own words as his and never interrupts itself. His voice does not line up with
                    // what we played, so a real interruption still goes straight through.
                    if (!muted) {
                        val mine = ownVoice(buf, n)
                        if (echoGate.hold(buf, n, mine)) {
                            onEvent(Event.Level(true, 0f))
                            continue
                        }
                        if (agentSpeaking && echoGate.talkingOver()) cutOff()
                    }
                    onEvent(Event.Level(true, loudness(buf, n)))
                    // Wait-for-me: nothing is sent between his taps, so nothing can end his turn early.
                    if (manual && !turnOpen) continue
                    val other = shareAudio && !agentSpeaking && mix != null
                    outgoing(buf.copyOf(n), mix, other).forEachIndexed { i, pcm ->
                        // Only his microphone counts as him talking, not the recording that follows it.
                        if (i == 0) heard(pcm, pcm.size)
                        // Not ready yet (still connecting, or reconnecting): kept in order, sent when it is.
                        gate.submit(audioMessage(pcm, pcm.size)) { ws?.send(it); LiveTiming.mark("first_mic_chunk_sent") }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "capture failed: ${e.message}")
            onEvent(Event.Failed("microphone unavailable: ${e.message}"))
        }
    }

    /**
     * What one microphone chunk puts on the wire: ALWAYS the chunk itself, untouched, so Live hears him whatever else is
     * on. With "Listen with me" on, what it kept follows right after he stops, inside the same turn: playing sound is
     * never streamed on its own.
     */
    internal fun outgoing(chunk: ByteArray, mix: PlaybackMix?, otherSound: Boolean): List<ByteArray> {
        // Wait-for-me: his taps are the turn, so what was playing may go with it.
        if (manual) return listOf(chunk) + mix?.take().orEmpty()
        if (!otherSound) { micGate.reset(); return listOf(chunk) }
        return if (micGate.ended(loudness(chunk, chunk.size))) listOf(chunk) + mix?.take().orEmpty() else listOf(chunk)
    }

    /**
     * True when this microphone chunk is the agent's OWN voice coming back (see [EchoGuard]): it is then not sent at all,
     * so the model never hears itself, transcribes its own words as his, answers itself or interrupts itself.
     */
    internal fun ownVoice(chunk: ByteArray, n: Int): Boolean = !dictation && echoGuard.isOwnVoice(chunk, n)

    /** What the speaker just played, as the reference the guard matches a microphone chunk against (24 kHz, as played). */
    internal fun playedVoice(pcm: ByteArray, sampleRate: Int = OUT_RATE) = echoGuard.played(pcm, sampleRate)

    /** Chunks the guard has taken for the agent's own voice: for the logs and the regression tests. */
    internal fun echoChunks(): Int = echoGuard.suppressed

    /** Set by openAudio so stop() can put the device back the way it found it. */
    private var router: AudioRouter? = null

    /** Moves the sound to the next place it can go (earphones, loudspeaker, earpiece). The new route arrives as [Event.Route]. */
    fun nextRoute() { router?.next() }

    /**
     * The hold that pauses other sound for this session. A caller that has a Context gives one early ([CallController]
     * takes it the moment the call starts, before it connects), so music stops at once and media sessions can be paused.
     */
    fun holdMedia(hold: MediaHold) { media = hold }

    /** Other sound (music, a podcast) pauses for the call and comes back after it. */
    private fun requestFocus(am: AudioManager) {
        val h = media ?: MediaHold.android(null, am).also { media = it }
        h.take()
    }

    /**
     * End the SPEECH but not the session.
     *
     * Closing the socket the instant he taps stop threw away the tail of the transcript: the model
     * emits the last inputTranscription after it sees the turn end, so hanging up first meant the
     * final words never arrived. Stops capture, marks the stream ended, and leaves the socket open
     * for the caller to close once the transcript has landed.
     */
    fun finishInput() {
        micOpen.set(false)
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { ws?.send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString()) }
    }

    override fun stop() {
        if (!running.getAndSet(false)) return
        external = null
        router?.stop()
        router = null
        duck?.release()
        duck = null
        LiveDiag.note("echo: held " + echoGate.held + " chunks, " + echoGate.bargeIns + " barge-ins, " + bargeCuts + " cut off by him, " + selfHeard.dropped + " self-heard lines")
        runCatching { echo?.release() }
        echo = null
        speaker?.close()
        speaker = null
        runCatching { media?.release() }
        media = null
        micOpen.set(false)
        ready.set(false)
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
        // A polite close first; if the socket is stuck (no network), it is cut a moment later so nothing lingers.
        val socket = ws
        ws = null
        runCatching { socket?.close(1000, "done") }
        if (socket != null) thread(name = "aos-live-close", isDaemon = true) {
            runCatching { Thread.sleep(1500); socket.cancel() }
        }
    }

    companion object {
        private const val TAG = "AosLive"
        private const val IN_RATE = 16000
        private const val OUT_RATE = 24000
        private const val CHUNK_BYTES = 3200 // 100ms of 16k mono PCM16
        /** About ten seconds of speech may wait for the connection. */
        private const val MAX_PRE_CHUNKS = 100
        /** How loud a microphone chunk must be to count as him speaking (same scale as [loudness]). */
        private const val HOLD_LOUD = 0.25f
        /** The longest a loud room keeps news from being said. */
        private const val NOISE_HOLD_MS = 8_000L
        private const val ACTIVITY_START = "{\"realtimeInput\":{\"activityStart\":{}}}"
        private const val ACTIVITY_END = "{\"realtimeInput\":{\"activityEnd\":{}}}"

        /** One piece of the caller's voice on the wire: realtimeInput.audio, 16 kHz PCM16, base64. */
        fun audioMessage(pcm: ByteArray, n: Int): String = JSONObject().put(
            "realtimeInput",
            JSONObject().put("audio", JSONObject().put("data", java.util.Base64.getEncoder().encodeToString(pcm.copyOf(n))).put("mimeType", "audio/pcm;rate=$IN_RATE"))
        ).toString()

        /**
         * How loud a chunk of little-endian PCM16 is, 0..1, shaped so ordinary speech lands around
         * the middle. Raw RMS is useless for a visual: conversation sits near 0.03 of full scale and a
         * shout near 0.3, so a linear orb would barely move and then jump. A square root spreads the
         * quiet end out, which is roughly how loudness is heard.
         */
        fun loudness(pcm: ByteArray, n: Int): Float {
            val samples = n / 2
            if (samples <= 0) return 0f
            var sum = 0.0
            var i = 0
            // Every fourth sample is plenty for a meter and keeps this off the audio thread's back.
            var counted = 0
            while (i + 1 < n) {
                val s = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)
                sum += s.toDouble() * s
                counted++
                i += 8
            }
            if (counted == 0) return 0f
            val rms = Math.sqrt(sum / counted) / 32768.0
            return Math.sqrt(rms * 4.0).toFloat().coerceIn(0f, 1f)
        }
    }
}
