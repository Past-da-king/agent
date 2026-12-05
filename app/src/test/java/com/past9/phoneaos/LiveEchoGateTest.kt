package com.past9.phoneaos

import com.past9.phoneaos.voice.LiveSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The way the stored call went wrong, replayed on the real session: the model says a line, the loudspeaker puts it back
 * into the microphone, and the server transcribes it as HIM. anchor live-d5e8f85b-d09, 5 Dec 2026 16:19 UTC.
 *
 * The session must produce no "you" row at all from its own voice, and his real words must still go through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveEchoGateTest {
    private val yous = mutableListOf<String>()

    private fun session(): LiveSession = LiveSession(
        "", "gemini-4-live", "Kore", "i", tools = null, shareAudio = false,
        onEvent = { e -> if (e is LiveSession.Event.Transcript && e.who == "in") yous += e.text }
    )

    private fun out(text: String) = JSONObject().put(
        "serverContent", JSONObject().put("outputTranscription", JSONObject().put("text", text))
    ).toString()

    private fun into(text: String) = JSONObject().put(
        "serverContent", JSONObject().put("inputTranscription", JSONObject().put("text", text))
    ).toString()

    @Test fun aCallThatOnlyHearsItsOwnVoiceProducesNoYouRows() {
        val s = session()
        // The exact pairs from the stored call: agent line, then the fragment the server heard back as him.
        listOf(
            "I'm listening, go ahead." to "Go ahead.",
            "I'm right here." to "I'm right here.",
            "Just let me know whenever you're ready" to "Just let me know.",
            "Got it, I saw your message" to "Got it.",
        ).forEach { (line, heard) ->
            s.handle(out(line))
            s.handle(into(heard))
        }
        assertEquals("the agent answered its own voice", emptyList<String>(), yous)
    }

    @Test fun hisRealWordsStillReachTheModel() {
        val s = session()
        s.handle(out("I'm listening, go ahead."))
        s.handle(into("Did we upload Thuli's PDF to NSFAS?"))
        assertEquals(listOf("Did we upload Thuli's PDF to NSFAS?"), yous)
    }
}
