package com.past9.phoneaos

import com.past9.phoneaos.voice.Take
import com.past9.phoneaos.voice.TakeMark
import com.past9.phoneaos.ui.ComposerBox
import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two ends of a voice note that went wrong on 10 December 2026: a message that said "Refining" for ever, and a photo
 * that was silently dropped when a voice note was sent with it.
 */
class VoiceLinkTest {
    private val now = 1_796_946_642_000L

    @Test
    fun aRowWaitingOnTheComputerEndsAsRetryNotASpinnerThatNeverStops() {
        val meta = """{"dictation":{"id":"take-1","pending":true}}"""
        val fresh = TakeMark.of(meta, "the live caption", emptyMap(), now, now - 30_000L)
        assertEquals("still inside the time a pass may take: refining", TakeMark.Kind.REFINING, fresh.kind)
        // The same row an hour later: the computer never answered, so it must offer Retry instead of spinning for ever.
        val stale = TakeMark.of(meta, "the live caption", emptyMap(), now, now - 60 * 60 * 1000L)
        assertEquals(TakeMark.Kind.FAILED, stale.kind)
        assertEquals("take-1", stale.id)
    }

    @Test
    fun aRowTheComputerMarkedFailedSaysSoAtOnce() {
        val meta = """{"dictation":{"id":"take-1","pending":false,"failed":true}}"""
        val mark = TakeMark.of(meta, "the live caption", emptyMap(), now, now - 5_000L)
        assertEquals(TakeMark.Kind.FAILED, mark.kind)
    }

    @Test
    fun aRowThatWasReplacedSaysNothing() {
        val meta = """{"dictation":{"id":"take-1","pending":false,"final":true}}"""
        assertEquals(TakeMark.Kind.NONE, TakeMark.of(meta, "the clean words", emptyMap(), now, now - 5_000L).kind)
    }

    @Test
    fun aTakeThisPhoneStillHasSaysRefiningEvenWithoutARowAge() {
        val take = Take(id = "take-1", chat = null, live = "caption", state = "queued", seconds = 5, acceptedAt = now)
        val mark = TakeMark.of("""{"dictation":{"id":"take-1","pending":true}}""", "caption", mapOf("take-1" to take), now, 0L)
        assertEquals(TakeMark.Kind.REFINING, mark.kind)
    }

    @Test
    fun aVoiceNoteCarriesThePhotosThatWereAlreadyAttachedAndKeepsTheWords() {
        val box = ComposerBox(mutableStateOf(""))
        box.draft = "words I typed before I tapped the mic"
        box.addPhoto("/tmp/one.jpg")
        box.addPhoto("/tmp/two.jpg")
        val pics = box.images()
        assertEquals(listOf("/tmp/one.jpg", "/tmp/two.jpg"), pics)
        // The voice note went with them: they leave the box, the words he typed stay for later.
        box.acceptedAttachments(pics)
        assertTrue("the photos went with the voice note", box.attachments.isEmpty())
        assertEquals("the words are untouched", "words I typed before I tapped the mic", box.draft)
        assertFalse(box.attachments.isNotEmpty())
    }
}
