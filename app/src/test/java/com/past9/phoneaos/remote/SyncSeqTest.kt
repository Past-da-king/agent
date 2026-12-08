package com.past9.phoneaos.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The number a phone writes down for "my copy goes this far" (8 Dec 2026 audit): it used to save each change's number
 * even when applying it failed, so the next catch-up started past rows the phone never got.
 */
class SyncSeqTest {
    private fun own(n: Long) = SeqStamp(n, n)
    private fun stamp(n: Long) = SeqStamp(null, n)

    @Test fun aFailedChangeHoldsTheNumberBelowIt() {
        val l = SeqLedger(10)
        assertEquals(11L, l.applied(own(11), ok = true))
        assertNull("the failed change is not held", l.applied(own(12), ok = false))
        assertNull("a later change that worked must not jump over the hole", l.applied(own(13), ok = true))
        assertEquals(11L, l.saved)
        assertTrue(l.blocked)
    }

    @Test fun aCatchUpFromTheHeldNumberClearsTheHole() {
        val l = SeqLedger(10)
        l.applied(own(11), ok = false)
        l.beginSync()
        assertNull("live changes during the catch-up save nothing", l.applied(own(14), ok = true))
        assertEquals("the catch-up's cursor, then the live change above it", 14L, l.endSync(13))
        assertFalse(l.blocked)
        assertEquals(15L, l.applied(own(15), ok = true))
    }

    @Test fun aCatchUpThatDidNotApplyEverythingMovesNothing() {
        val l = SeqLedger(10)
        l.beginSync()
        assertNull(l.endSync(null))
        assertEquals(10L, l.saved)
        assertNull("still blocked until the next catch-up", l.applied(own(20), ok = true))
    }

    @Test fun anOldComputersBatchStampIsSavedOnlyOnceTheBatchHasArrived() {
        // 0.2.160 stamps every change of a batch with the batch's last number: saving it on the first change would
        // skip the rest of the batch if the link dropped in between.
        val l = SeqLedger(10)
        assertNull(l.applied(stamp(15), ok = true))
        assertNull(l.applied(stamp(15), ok = true))
        assertEquals(10L, l.saved)
        assertEquals("a higher stamp proves the batch before it all came", 15L, l.applied(stamp(18), ok = true))
        assertEquals("the stream went quiet with the socket up", 18L, l.quiet())
        assertNull(l.quiet())
    }

    @Test fun anOldComputersStampDuringACatchUpWaitsForProof() {
        val l = SeqLedger(5)
        l.beginSync()
        l.applied(stamp(30), ok = true)
        assertEquals(20L, l.endSync(20))
        assertEquals(30L, l.quiet())
    }

    @Test fun aFailureForgetsAnUnprovenStamp() {
        val l = SeqLedger(10)
        l.applied(stamp(15), ok = true)
        l.applied(stamp(16), ok = false)
        assertNull(l.quiet())
        assertEquals(10L, l.saved)
    }

    @Test fun aNewConnectionStartsFromItsOwnNumber() {
        val l = SeqLedger(10)
        l.applied(own(12), ok = false)
        l.restart(40)
        assertFalse(l.blocked)
        assertEquals(41L, l.applied(own(41), ok = true))
    }

    @Test fun eachPageOfAPagedCatchUpIsHeldAsItLands() {
        val l = SeqLedger(10)
        l.beginSync()
        assertEquals(300L, l.progress(300))
        assertNull(l.progress(200))
        assertEquals(650L, l.endSync(650))
        l.applied(own(651), ok = false)
        assertNull("not after a failure", l.progress(700))
    }

    @Test fun theNumbersAreReadFromTheWire() {
        assertEquals(SeqStamp(7, 9), SeqStamp.of(JSONObject().put("changeSeq", 7).put("seq", 9)))
        assertEquals("an older computer sends only the log's newest number", SeqStamp(null, 9), SeqStamp.of(JSONObject().put("seq", 9)))
        assertEquals(SeqStamp(null, null), SeqStamp.of(JSONObject()))
    }

    @Test fun aChangeThatKeepsFailingIsPassedOverAfterThreeTries() {
        val s = ApplyStrikes(limit = 3)
        val key = ApplyStrikes.keyOf(JSONObject().put("entity", "chat_item").put("row", JSONObject().put("id", "r1")))
        assertEquals("chat_item:r1", key)
        assertFalse(s.failed(key)); assertFalse(s.failed(key))
        assertTrue("one bad row must not hold the chat back for ever", s.failed(key))
        s.failed("other"); s.succeeded("other")
        assertFalse(s.failed("other"))
    }
}
