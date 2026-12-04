package com.past9.phoneaos

import com.past9.phoneaos.assist.ListenService
import com.past9.phoneaos.assist.ProjectionConsent
import com.past9.phoneaos.voice.LiveSession
import com.past9.phoneaos.voice.PlaybackMix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Live must not talk about what nobody asked about. The server starts a turn on speech it hears, or on a picture that
 * arrives on its own; so neither may reach it unless HE did something.
 */
@RunWith(RobolectricTestRunner::class)
class LiveQuietTest {
    private fun session() = LiveSession("", "gemini-4-live", "Kore", "i", tools = null, shareAudio = true, onEvent = {})

    /** 100 ms of a square wave at [amp]. */
    private fun chunk(amp: Int) = ByteArray(3200) { i ->
        val s = if ((i / 2) % 20 < 10) amp else -amp
        (s shr (8 * (i % 2))).toByte()
    }
    private val leak = chunk(500)
    private val voice = chunk(6000)
    private fun silent(b: ByteArray) = b.all { it.toInt() == 0 }

    @Test fun listeningAudioAloneNeverReachesTheModel() {
        val s = session(); val mix = PlaybackMix()
        val sent = ArrayList<ByteArray>()
        repeat(600) {
            mix.offer(chunk(9000), 3200)
            // The video also leaks from the speaker into the microphone, loud and quiet by turns.
            sent += s.outgoing(if (it % 7 == 0) chunk(900) else leak, mix, true)
        }
        assertEquals(600, sent.size)
        assertTrue("a minute of video: nothing but silence goes", sent.all(::silent))
    }

    @Test fun aVideoThatStartsSuddenlyDoesNotOpenTheMicrophone() {
        val s = session()
        assertTrue((1..100).flatMap { s.outgoing(chunk(3000), null, true) }.all(::silent))
    }

    @Test fun hisVoiceGoesThroughAndWhatWasPlayingFollowsItInTheSameTurn() {
        val s = session(); val mix = PlaybackMix()
        repeat(30) { s.outgoing(leak, mix, true) }
        mix.offer(chunk(1234), 3200)
        val sent = ArrayList<ByteArray>()
        repeat(10) { sent += s.outgoing(voice, mix, true) }
        assertTrue(sent.any { it.contentEquals(voice) })
        assertTrue("nothing of the video while he is still talking", sent.none { it.contentEquals(chunk(1234)) })
        val after = (1..12).flatMap { s.outgoing(leak, mix, true) }
        assertEquals(1, after.count { it.contentEquals(chunk(1234)) })
        assertTrue("then silence again, so his turn ends", silent(after.last()))
    }

    @Test fun withNothingElsePlayingTheMicrophoneIsUntouched() {
        val quiet = chunk(100)
        assertTrue(session().outgoing(quiet, null, false).single().contentEquals(quiet))
    }

    @Test fun theSetupLetsHisVoiceInterrupt() {
        val config = session().setupMessage().getJSONObject("setup").getJSONObject("realtimeInputConfig")
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", config.getString("activityHandling"))
        assertTrue(!config.getJSONObject("automaticActivityDetection").optBoolean("disabled"))
    }

    @Test fun noPictureIsEverSentOnATimerOrOutsideAToolCall() {
        val assist = File("src/main/java/com/past9/phoneaos/assist")
        val frames = File(assist, "LiveFrames.kt").readText()
        listOf("delay(", "launch", "while (", "announce").forEach { assertTrue("LiveFrames has no $it", !frames.contains(it)) }
        val live = File(assist, "LiveAssistant.kt").readText()
        assertEquals("only look_at_screen sends the look into the session", 1, Regex("look\\(send = true\\)").findAll(live).count())
        assertEquals("the only other picture is the answer to a screen step", 1, Regex("sendImage\\(").findAll(live).count())
    }

    @Test fun theProjectionPopUpIsAllowedForThisAppOnly() {
        assertEquals("appops set com.example.app PROJECT_MEDIA allow", ProjectionConsent.command("com.example.app").joinToString(" "))
        val day = 24 * 3_600_000L
        assertTrue(ListenService.untilMidnight(System.currentTimeMillis()) in 1..day + 3_600_000L)
    }
}
