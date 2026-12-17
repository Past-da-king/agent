package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.ui.screens.Approval
import com.past9.phoneaos.ui.screens.ApprovalsPartition
import com.past9.phoneaos.ui.screens.CardLifecycle
import com.past9.phoneaos.ui.screens.Needs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalsCleanupTest {
    private val now = 1_797_465_200_000L
    private val hour = 3_600_000L

    private fun appItem(id: Long, summary: String, createdAt: Long, meta: JSONObject = JSONObject()): ChatItem =
        ChatItem(id, "question", "APPROVAL|$summary|Details for $summary", meta.put("remoteKind", "approval").toString(), createdAt)

    @Test
    fun closedDismissedAndRoutedCardsAreNeverLivePending() {
        val live = appItem(1, "Live send", now - 2 * hour)
        val closed = appItem(2, "Already done", now - 4 * hour, JSONObject().put("closedAt", now - hour).put("closedReason", "already-done"))
        val dismissed = appItem(3, "Dismissed card", now - 5 * hour, JSONObject().put("dismissedAt", now - hour))
        val routed = appItem(4, "Main agent handling", now - hour, JSONObject().put("routedAt", now - hour))
        val escalated = appItem(5, "Escalated to user", now - hour, JSONObject().put("routedAt", now - 2 * hour).put("escalatedAt", now - hour))
        val approved = appItem(6, "Approved earlier", now - 3 * hour, JSONObject().put("answer", "Approve").put("decisionAt", now - 2 * hour))

        assertTrue(CardLifecycle.isLivePending(live))
        assertFalse(CardLifecycle.isLivePending(closed))
        assertFalse(CardLifecycle.isLivePending(dismissed))
        assertFalse(CardLifecycle.isLivePending(routed))
        assertTrue(CardLifecycle.isLivePending(escalated))
        assertFalse(CardLifecycle.isLivePending(approved))

        val needs = Needs.needs(listOf(live, closed, dismissed, routed, escalated, approved), emptyList())
        assertEquals(listOf("q1", "q5"), needs.map { it.key })

        assertFalse(Approval.of(closed).pending)
        assertEquals("Closed", Approval.of(closed).decided)
        assertFalse(Approval.of(dismissed).pending)
        assertEquals("Dismissed", Approval.of(dismissed).decided)
    }

    @Test
    fun remoteRowsIsOpenCardMatchesServerLifecycle() {
        fun row(meta: JSONObject) = JSONObject().put("kind", "approval").put("meta", meta.toString())
        assertTrue(RemoteRows.isOpenCard(row(JSONObject())))
        assertFalse(RemoteRows.isOpenCard(row(JSONObject().put("closedAt", now))))
        assertFalse(RemoteRows.isOpenCard(row(JSONObject().put("closedReason", "run-ended"))))
        assertFalse(RemoteRows.isOpenCard(row(JSONObject().put("dismissedAt", now))))
        assertFalse(RemoteRows.isOpenCard(row(JSONObject().put("routedAt", now))))
        assertTrue(RemoteRows.isOpenCard(row(JSONObject().put("routedAt", now - hour).put("escalatedAt", now))))
    }

    @Test
    fun partitionSeparatesWaitingStaleRecentDoneAndAutoArchivesOlderThan48h() {
        val freshPending = appItem(1, "Fresh pending", now - 2 * hour)
        val stalePending = appItem(2, "Stale 60h pending", now - 60 * hour)
        val recentApproved = appItem(3, "Approved 6h ago", now - 7 * hour, JSONObject().put("answer", "Approve").put("decisionAt", now - 6 * hour))
        val recentClosed = appItem(4, "Closed 10h ago", now - 12 * hour, JSONObject().put("closedAt", now - 10 * hour).put("closedReason", "already-done"))
        val oldApproved = appItem(5, "Approved 72h ago", now - 75 * hour, JSONObject().put("answer", "Approve").put("decisionAt", now - 72 * hour))
        val oldClosed = appItem(6, "Closed 96h ago", now - 100 * hour, JSONObject().put("closedAt", now - 96 * hour).put("closedReason", "run-ended"))
        val dismissedDone = appItem(7, "Cleared done", now - 3 * hour, JSONObject().put("answer", "Approve").put("dismissedAt", now - hour))
        val blocked = TaskRow(id = 10, title = "Upload Apple ID", owner = "agent", status = "blocked", blocker = "Needs passport", createdAt = now)

        val part = ApprovalsPartition.from(
            listOf(freshPending, stalePending, recentApproved, recentClosed, oldApproved, oldClosed, dismissedDone),
            listOf(blocked),
            now,
        )

        assertEquals(listOf(1L, 2L), part.waiting.map { it.id })
        assertEquals(listOf(2L), part.staleWaiting.map { it.id })
        assertEquals(listOf(3L, 4L), part.recentDone.map { it.id })
        assertEquals(listOf(5L, 6L), part.archivedDone.map { it.id })
        assertEquals(listOf(10L), part.blockedTasks.map { it.id })
    }

    @Test
    fun markDismissedNeverApprovesUndecidedCardsAndPreservesExistingDecisions() {
        val pendingMeta = CardLifecycle.markDismissed("{}", now)
        val p = JSONObject(pendingMeta)
        assertEquals(now, p.optLong("dismissedAt"))
        assertEquals("dismissed", p.optString("closedReason"))
        assertEquals("", p.optString("answer"))
        assertEquals("", p.optString("decision"))

        val approvedMeta = CardLifecycle.markDismissed(JSONObject().put("answer", "Approve").toString(), now)
        val a = JSONObject(approvedMeta)
        assertEquals("Approve", a.optString("answer"))
        assertEquals(now, a.optLong("dismissedAt"))
        assertEquals("", a.optString("closedReason"))
    }
}
