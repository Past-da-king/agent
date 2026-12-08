package com.past9.phoneaos

import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.voice.LiveNoteStream
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 9 Dec 2026: a voice note spoken by the computer's Live model plays here while it is still being spoken. It plays only
 * when a note may play by itself, and one heard live is never played again from its saved copy.
 */
@RunWith(RobolectricTestRunner::class)
class LiveNoteStreamTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun piece(file: String, seq: Int) = JSONObject().put("file", file).put("seq", seq).put("rate", 24_000)
        .put("data", Base64.encodeToString(ByteArray(960), Base64.NO_WRAP))

    @After fun reset() { LiveNoteStream.stop(); LiveNoteStream.mayPlay = { false }; LiveNoteStream.beforePlay = {} }

    @Test fun aNoteThatMayPlayIsPlayedAsItComesAndCountsAsHeard() {
        var stoppedOthers = 0
        LiveNoteStream.mayPlay = { true }
        LiveNoteStream.beforePlay = { stoppedOthers++ }
        LiveNoteStream.feed(ctx, piece("1-a.wav", 0))
        LiveNoteStream.feed(ctx, piece("1-a.wav", 1))
        assertTrue(LiveNoteStream.heard("1-a.wav"))
        assertTrue("anything else speaking stopped once", stoppedOthers == 1)
        LiveNoteStream.feed(ctx, JSONObject().put("file", "1-a.wav").put("seq", 2).put("done", true))
    }

    // 9 Dec 2026: "the ability to pause it". Pause holds it where it is; Play carries on.
    @Test fun aLiveNoteCanBePausedAndCarriedOn() {
        LiveNoteStream.mayPlay = { true }
        LiveNoteStream.feed(ctx, piece("4-d.wav", 0))
        assertTrue(LiveNoteStream.isCurrent("4-d.wav"))
        assertFalse(LiveNoteStream.now.value!!.paused)
        LiveNoteStream.toggle()
        assertTrue(LiveNoteStream.now.value!!.paused)
        // More of it keeps coming while paused, and it stays paused.
        LiveNoteStream.feed(ctx, piece("4-d.wav", 1))
        assertTrue(LiveNoteStream.now.value!!.paused)
        LiveNoteStream.toggle()
        assertFalse(LiveNoteStream.now.value!!.paused)
        LiveNoteStream.stop()
        assertTrue(LiveNoteStream.now.value == null)
    }

    @Test fun onACallOrWithAutoplayOffItIsNotPlayedAndItsSavedCopyStillCan() {
        LiveNoteStream.mayPlay = { false }
        LiveNoteStream.feed(ctx, piece("2-b.wav", 0))
        assertFalse(LiveNoteStream.heard("2-b.wav"))
        assertFalse(LiveNoteStream.playing)
        // Later pieces of a skipped note never start it half way.
        LiveNoteStream.mayPlay = { true }
        LiveNoteStream.feed(ctx, piece("2-b.wav", 1))
        assertFalse(LiveNoteStream.heard("2-b.wav"))
    }

    @Test fun aDoneWithNoAudioOrAnUnnamedPieceStartsNothing() {
        LiveNoteStream.mayPlay = { true }
        LiveNoteStream.feed(ctx, JSONObject().put("file", "3-c.wav").put("done", true))
        LiveNoteStream.feed(ctx, JSONObject().put("data", "AAAA"))
        assertFalse(LiveNoteStream.heard("3-c.wav"))
    }
}
