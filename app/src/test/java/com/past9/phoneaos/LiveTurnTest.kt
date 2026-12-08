package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ayanda, 5 Dec 2026: while a hand-off was out, Live went silent. The acknowledgement is its own thing, so it can be
 * sent before the computer is asked, and the answer only says what is worth saying when it comes back.
 */
class LiveTurnTest {

    @Test fun theAcknowledgementSaysStartedAndNeverWait() {
        val ack = LiveTurn.startAck()
        assertEquals("started", ack.optString("status"))
        assertTrue("tells Live to answer now: ${ack.optString("note")}", ack.optString("note").contains("one short line"))
        assertTrue("tells Live never to wait: ${ack.optString("note")}", ack.optString("note").contains("never wait"))
    }

    @Test fun aFailureIsSaidAndASentNoteIsNot() {
        assertEquals("Couldn't reach the computer: timeout",
            LiveTurn.laterText("failed", "Couldn't reach the computer: timeout", "", ""))
        assertEquals("Sent it.", LiveTurn.laterText("sent", "", "the result comes later", "Sent it."))
        assertEquals("", LiveTurn.laterText("sent", "", "", ""))
        assertEquals("which one?", LiveTurn.laterText("which_one", "", "which one?", ""))
    }
}
