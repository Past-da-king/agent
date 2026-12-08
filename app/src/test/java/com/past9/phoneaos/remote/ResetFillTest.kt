package com.past9.phoneaos.remote

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * After a sync reset the phone read only the newest 20 (mobile data) or 400 (Wi-Fi) messages and kept its old rows:
 * whatever lay between stayed missing for ever, since Load earlier pages back from the oldest row held (8 Dec 2026).
 */
class ResetFillTest {
    /** The computer's main chat: one message a minute, times 1..[count]. */
    private class Computer(count: Int) {
        val rows = (1..count).map { JSONObject().put("id", "r$it").put("createdAt", it * 60_000L).put("kind", "agent") }
        var asked = 0
        fun page(before: Long, limit: Int): ResetFill.Page {
            asked++
            val older = rows.filter { it.getLong("createdAt") < before }
            return ResetFill.Page(older.takeLast(limit), older.size > limit)
        }
    }

    @Test fun onWifiItPagesBackUntilTheReadMeetsWhatThePhoneHeld() = runBlocking {
        val c = Computer(1000)
        val kept = ArrayList<JSONObject>()
        // The phone held up to minute 500; the fresh read brought minutes 601..1000.
        val out = ResetFill({ b, n, _ -> c.page(b, n) }, { kept += it }, pageRows = 50, maxPages = 8)
            .run(heldNewestAt = 500 * 60_000L, loadedOldestAt = 601 * 60_000L, more = true, fetch = true)
        assertTrue("no hole: the read reaches back to minute 500", out.joined)
        assertEquals(3, out.pages)
        assertTrue(kept.any { it.getString("id") == "r550" } && kept.any { it.getString("id") == "r501" })
        assertTrue(out.oldestAt <= 500 * 60_000L)
    }

    @Test fun aHoleTooBigToFillIsNotLeftSilentlyTheCallerDropsTheStaleTail() = runBlocking {
        val c = Computer(5000)
        val out = ResetFill({ b, n, _ -> c.page(b, n) }, {}, pageRows = 100, maxPages = 2)
            .run(heldNewestAt = 100 * 60_000L, loadedOldestAt = 4601 * 60_000L, more = true, fetch = true)
        assertFalse(out.joined)
        assertEquals(2, out.pages)
        assertEquals("Load earlier goes on from the edge of what was read", 4401 * 60_000L, out.oldestAt)
        assertTrue(out.more)
    }

    @Test fun onMobileDataNothingIsFetchedUpFront() = runBlocking {
        val c = Computer(1000)
        val out = ResetFill({ b, n, _ -> c.page(b, n) }, {})
            .run(heldNewestAt = 500 * 60_000L, loadedOldestAt = 981 * 60_000L, more = true, fetch = false)
        assertEquals(0, c.asked)
        assertFalse("the gap is not joined: the stale tail goes so Load earlier fetches it on scroll", out.joined)
    }

    @Test fun aReadThatAlreadyOverlapsNeedsNothing() = runBlocking {
        val c = Computer(1000)
        val out = ResetFill({ b, n, _ -> c.page(b, n) }, {}).run(heldNewestAt = 990 * 60_000L, loadedOldestAt = 981 * 60_000L, more = true, fetch = true)
        assertTrue(out.joined); assertEquals(0, c.asked)
    }

    @Test fun aPhoneThatHeldNothingOrAChatWithNothingOlderIsJoined() = runBlocking {
        val c = Computer(10)
        assertTrue(ResetFill({ b, n, _ -> c.page(b, n) }, {}).run(null, 1L, more = true, fetch = true).joined)
        assertTrue(ResetFill({ b, n, _ -> c.page(b, n) }, {}).run(5L, 600_000L, more = false, fetch = true).joined)
        assertEquals(0, c.asked)
    }

    @Test fun aNewerComputerBoundsThePageAtTheJoinAndSaysWhereToGoOn() = runBlocking {
        // 0.2.169: data.page(before, limit, after) stops at what the phone held, and `next` passes over helper steps.
        val c = Computer(1000)
        val asks = ArrayList<Triple<Long, Int, Long>>()
        val out = ResetFill({ b, n, after ->
            asks += Triple(b, n, after)
            if (asks.size == 1) ResetFill.Page(emptyList(), true, next = 900 * 60_000L)
            else ResetFill.Page(c.rows.filter { it.getLong("createdAt") in (after + 1) until b }.takeLast(n), false)
        }, {}, pageRows = 500).run(heldNewestAt = 500 * 60_000L, loadedOldestAt = 981 * 60_000L, more = true, fetch = true)
        assertEquals("the bound is the newest row held", 500 * 60_000L, asks[0].third)
        assertEquals("an empty page with next goes on from next", 900 * 60_000L, asks[1].first)
        assertTrue("more false at the bound: joined", out.joined)
    }

    @Test fun aPageThatBringsNothingStopsTheWalk() = runBlocking {
        var asked = 0
        val out = ResetFill({ _, _, _ -> asked++; ResetFill.Page(emptyList(), true) }, {}).run(10L, 1_000L, more = true, fetch = true)
        assertEquals(1, asked)
        assertTrue("an empty page means there is nothing older", out.joined)
    }
}
