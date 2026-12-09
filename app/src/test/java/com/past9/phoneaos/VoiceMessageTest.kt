package com.past9.phoneaos

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.remote.*
import com.past9.phoneaos.ui.ComposerBox
import com.past9.phoneaos.ui.ComposerTools
import com.past9.phoneaos.ui.composerActionsFor
import com.past9.phoneaos.voice.DictationTape
import com.past9.phoneaos.voice.TakeContext
import com.past9.phoneaos.voice.VoiceMessage
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Voice messages (9 Dec 2026, "send the agent audio like how WhatsApp does it"): the main chat's mic records his audio,
 * Send hands it off as a take and the message goes as a voice message: chat.sendOnce says `dictation.voice: true`, his
 * bubble is a player, and the words come from one pass over the recording.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceMessageTest {
    private val take = "20261209-101530"

    // ---- the wire ---------------------------------------------------------------------------------

    @Test fun theDictationOfAVoiceMessageSaysVoice() {
        val d = VoiceMessage.dictation(take, "heard live", voice = true)
        assertEquals(take, d.getString("id")); assertTrue(d.getBoolean("pending")); assertEquals("heard live", d.getString("caption"))
        assertTrue(d.getBoolean("voice"))
        assertFalse("a dictated text message stays as it was", VoiceMessage.dictation(take, "x", voice = false).has("voice"))
    }

    @Test fun onlyIdsTheComputerKeepsAFileForGetAFileName() {
        assertEquals("take-$take.wav", VoiceMessage.fileFor(take))
        assertNull("the computer's id rule is ^[\\w-]{1,64}$", VoiceMessage.fileFor("main:20261209"))
        assertNull(VoiceMessage.fileFor("x".repeat(65)))
    }

    // ---- his rows ---------------------------------------------------------------------------------

    @Test fun theComputersRowIsAVoiceMessageAndNamesItsTake() {
        val meta = JSONObject().put("rid", "send-1").put("voice", JSONObject().put("file", "take-$take.wav"))
            .put("dictation", JSONObject().put("id", take).put("pending", false).put("final", true)).toString()
        assertTrue(VoiceMessage.isVoice(meta))
        assertEquals(take, VoiceMessage.takeIdOf(meta))
        assertEquals("take-$take.wav", VoiceMessage.fileNameOf(meta))
        // Only the file: the take id is read back out of it.
        val bare = JSONObject().put("voice", JSONObject().put("file", "take-$take.wav")).toString()
        assertEquals(take, VoiceMessage.takeIdOf(bare)); assertEquals("take-$take.wav", VoiceMessage.fileNameOf(bare))
    }

    @Test fun aPlainOrDictatedTextRowIsNotAVoiceMessage() {
        assertFalse(VoiceMessage.isVoice("""{"own":true}"""))
        assertFalse(VoiceMessage.isVoice(JSONObject().put("dictation", JSONObject().put("id", take).put("pending", true)).put("voiceReply", true).toString()))
        assertFalse(VoiceMessage.isVoice(""))
        assertFalse(VoiceMessage.isVoice("not json"))
    }

    @Test fun thePhonesOwnEchoIsAVoiceMessageAtOnceAndKeepsItForAResend() {
        val echo = Outbox.echo("s1", "", 1_000L, emptyList(), emptyList(), take, RemoteIds(), voice = true)
        assertEquals("user", echo.kind)
        assertTrue("the bubble shows before the computer's row lands", VoiceMessage.isVoice(echo.meta))
        assertEquals(take, VoiceMessage.takeIdOf(echo.meta))
        assertEquals("take-$take.wav", VoiceMessage.fileNameOf(echo.meta))
        val e = Outbox.entry(echo.meta)!!
        assertTrue("a resend from the outbox is still a voice message", e.voice); assertEquals(take, e.takeId)
        val plain = Outbox.echo("s2", "words", 1_000L, emptyList(), emptyList(), take, RemoteIds())
        assertFalse(VoiceMessage.isVoice(plain.meta)); assertFalse(Outbox.entry(plain.meta)!!.voice)
    }

    // ---- the audio --------------------------------------------------------------------------------

    @Test fun pcmIsWrappedAsA16kMonoWav() {
        val pcm = ByteArray(32_000) { (it % 7).toByte() }
        val wav = VoiceMessage.wav(pcm)
        assertEquals(44 + pcm.size, wav.size)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4)); assertEquals(36 + pcm.size, b.getInt(4)); assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(1, b.getShort(20).toInt()); assertEquals(1, b.getShort(22).toInt())
        assertEquals(16_000, b.getInt(24)); assertEquals(32_000, b.getInt(28)); assertEquals(16, b.getShort(34).toInt())
        assertEquals("data", String(wav, 36, 4)); assertEquals(pcm.size, b.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test fun theBubblePlaysThePhonesOwnCopyFirstThenTheComputers() {
        val root = kotlin.io.path.createTempDirectory("vm").toFile()
        val files = File(root, "files").apply { mkdirs() }; val cache = File(root, "cache").apply { mkdirs() }
        val name = "take-$take.wav"
        assertNull("only on the computer", VoiceMessage.localFile(files, cache, take, name))
        // The computer's copy, fetched earlier.
        val linked = File(files, "linked-notes/$name").apply { parentFile!!.mkdirs(); writeBytes(VoiceMessage.wav(ByteArray(3200))) }
        assertEquals(linked, VoiceMessage.localFile(files, cache, take, name))
        // The take still queued on the phone: wrapped as a WAV.
        File(files, "takes/$take.pcm").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(6400) { 1 }) }
        val wrapped = VoiceMessage.localFile(files, cache, take, name)!!
        assertEquals(File(cache, "voice-messages/$take.wav"), wrapped)
        assertEquals(44L + 6400, wrapped.length()); assertEquals("RIFF", String(wrapped.readBytes(), 0, 4))
        // The dictation's own tape is best of all.
        val tape = File(files, "dictation/$take.wav").apply { parentFile!!.mkdirs(); writeBytes(VoiceMessage.wav(ByteArray(9600))) }
        assertEquals(tape, VoiceMessage.localFile(files, cache, take, name))
        assertNull("no take, no name", VoiceMessage.localFile(files, cache, null, null))
        root.deleteRecursively()
    }

    @Test fun theRecordingBarShowsTheNewestLevelsAndATimer() {
        val bars = VoiceMessage.bars(floatArrayOf(0f, 0.25f, 1f), 5)
        assertEquals(5, bars.size)
        assertEquals("missing blocks are flat, oldest first", 0f, bars[0], 0f); assertEquals(0f, bars[1], 0f)
        assertEquals(0f, bars[2], 0f); assertEquals(1f, bars[3], 0.001f); assertEquals(1f, bars[4], 0.001f)
        assertTrue(VoiceMessage.bars(floatArrayOf(0.01f), 1)[0] in 0.1f..0.3f)
        assertEquals("0:00", VoiceMessage.timer(0)); assertEquals("0:07", VoiceMessage.timer(7_900)); assertEquals("1:05", VoiceMessage.timer(65_000))
        val tape = DictationTape(File.createTempFile("tape", ".wav"))
        tape.append(ByteArray(DictationTape.BLOCK * 3))
        assertEquals(2, tape.lastLevels(2).size); assertEquals(3, tape.lastLevels(10).size)
        tape.close(); tape.file.delete()
    }

    // ---- the message box --------------------------------------------------------------------------

    private class Tools(val take: String?) : ComposerTools {
        val captions = ArrayList<String>(); var discarded = 0
        override fun pickPhotos(box: ComposerBox) {}
        override fun pickDocs(box: ComposerBox) {}
        override fun camera(box: ComposerBox, origin: androidx.compose.ui.geometry.Rect) {}
        override fun mic(box: ComposerBox) {}
        override fun listening(box: ComposerBox) = true
        override fun recordings(box: ComposerBox) {}
        override fun instantTake(box: ComposerBox): String? = error("a voice message never goes through the words' send")
        override fun voiceTake(box: ComposerBox, caption: String): String? { captions += caption; return take }
        override fun discardVoice(box: ComposerBox) { discarded++ }
    }

    @Test fun sendOnTheRecordingBarSendsTheTakeAsAVoiceMessageAndLeavesTheBoxAlone() = runTest {
        val b = ComposerBox(mutableStateOf("typed before the mic"))
        val tools = Tools(take)
        val sent = ArrayList<Triple<String, String?, Boolean>>()
        val acts = composerActionsFor(b, tools, false, backgroundScope, send = { t, _, _ ->
            val c = kotlin.coroutines.coroutineContext[TakeContext]; sent += Triple(t, c?.id, c?.voice == true) })
        VoiceMessage.began("main", 0L); VoiceMessage.caption = "the hidden caption"
        assertTrue(VoiceMessage.recording("main"))
        acts.onVoiceSend!!.invoke(); runCurrent()
        assertEquals(listOf("the hidden caption"), tools.captions)
        assertEquals(listOf(Triple("the hidden caption", take as String?, true)), sent)
        assertNull("the recording bar goes", VoiceMessage.rec.value)
        assertEquals("his typed words stay in the box", "typed before the mic", b.draft); assertNull(b.failed)
        assertNotNull("a second tap on the mic sends the same way", b.voiceSend)
    }

    @Test fun aVoiceMessageThatDidNotSendRetriesWithTheSameTake() = runTest {
        val b = ComposerBox(mutableStateOf(""))
        val tools = Tools(take)
        var fail = true; val ids = ArrayList<String?>()
        val acts = composerActionsFor(b, tools, false, backgroundScope, send = { _, _, _ ->
            ids += kotlin.coroutines.coroutineContext[TakeContext]?.id; if (fail) throw java.io.IOException("Not connected") })
        VoiceMessage.began("main", 0L)
        acts.onVoiceSend!!.invoke(); runCurrent()
        assertEquals("Not connected", b.failed); assertNotNull(b.retry)
        fail = false; b.retry!!.invoke(); runCurrent()
        assertEquals("handed off once", 1, tools.captions.size)
        assertEquals(listOf<String?>(take, take), ids); assertNull(b.failed)
    }

    @Test fun aSlipOfTheFingerSendsNothingAndDeleteThrowsItAway() = runTest {
        val b = ComposerBox(mutableStateOf(""))
        val tools = Tools(null)
        var sends = 0
        val acts = composerActionsFor(b, tools, false, backgroundScope, send = { _, _, _ -> sends++ })
        VoiceMessage.began("main", 0L)
        acts.onVoiceSend!!.invoke(); runCurrent()
        assertEquals(0, sends); assertNull(VoiceMessage.rec.value)
        VoiceMessage.began("main", 0L)
        acts.onVoiceDelete(); runCurrent()
        assertEquals(1, tools.discarded); assertEquals(0, sends); assertNull(VoiceMessage.rec.value)
    }

    // ---- the real RemoteSession, over a loopback link ---------------------------------------------

    @Test fun aLinkedVoiceMessageGoesWithDictationVoiceTrue() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val frames = CopyOnWriteArrayList<JSONObject>()
        val sockets = CopyOnWriteArrayList<WebSocket>()
        val http = MockWebServer()
        http.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/v1/health") return MockResponse().setBody(JSONObject().put("id", "pc").put("ready", true).put("meshId", "mesh").toString())
                if (request.path == "/v1/devices") return MockResponse().setBody("{}")
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (frame.optString("type") != "call") return
                        val method = frame.getString("method")
                        if (method == "chat.sendOnce") frames += frame.getJSONArray("args").getJSONObject(0)
                        val value: Any = when (method) {
                            "chat.sendOnce" -> JSONObject().put("accepted", true)
                            "chat.state" -> JSONObject().put("running", false)
                            "data.page" -> JSONObject().put("rows", JSONArray()).put("seq", 0)
                            "data.list", "helpers.cards", "devices.list", "data.where" -> JSONArray()
                            else -> JSONObject()
                        }
                        webSocket.send(JSONObject().put("type", "result").put("id", frame.getString("id")).put("ok", true).put("value", value).toString())
                    }
                })
            }
        }
        http.start()
        val ref = BrainRef("pc", "pc", listOf(http.url("/").toString().trimEnd('/')), "", 0)
        val db = AppDb.inMemory(app)
        val session = RemoteSession(app, Link("mesh", "phone", "test-pass", "pc", listOf(ref), 1), db)
        fun set(name: String, value: Any?) = RemoteSession::class.java.getDeclaredField(name).apply { isAccessible = true }.set(session, value)
        try {
            val rpc = RpcClient(OkHttpClient(), ref.urls.first(), "test-pass", { JSONObject() }, object : RpcClient.Listener {
                override fun onOpen(rpc: RpcClient) {}
                override fun onEvent(rpc: RpcClient, name: String, payload: Any?) {}
                override fun onClosed(rpc: RpcClient, why: String, opened: Boolean, problem: LinkProblem) {}
            })
            set("rpc", rpc); set("current", Pick(ref, ref.urls.first()))
            rpc.connect()
            withTimeout(5_000) { while (!rpc.isOpen) delay(10) }
            // Nothing was heard live: a voice message still goes (its words come from the one pass).
            withContext(TakeContext(take, voice = true)) { session.sendAccepted("", emptyList(), emptyList()) }
            withTimeout(5_000) { while (frames.isEmpty()) delay(10) }
            val body = frames.single()
            assertEquals("", body.getString("text"))
            val d = body.getJSONObject("dictation")
            assertEquals(take, d.getString("id")); assertTrue(d.getBoolean("pending")); assertTrue(d.getBoolean("voice"))
            val echo = db.chat().recentTalk(10).single { it.kind == "user" }
            assertTrue("his bubble is a player from the first moment", VoiceMessage.isVoice(echo.meta))
            // A dictated text message (no voice) is unchanged on the wire.
            frames.clear()
            withContext(TakeContext("20261209-101600")) { session.sendAccepted("words", emptyList(), emptyList()) }
            withTimeout(5_000) { while (frames.isEmpty()) delay(10) }
            assertFalse(frames.single().getJSONObject("dictation").has("voice"))
        } finally {
            session.close()
            (RemoteSession::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(session) as CoroutineScope).coroutineContext[Job]?.join()
            sockets.forEach { runCatching { it.close(1000, null) } }
            // The phone's socket may still be closing: the server going down slowly is not what this test is about.
            runCatching { http.shutdown() }; db.close()
        }
    }
}
