package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.Row_
import com.past9.phoneaos.ui.screens.group
import org.junit.Assert.assertEquals
import org.junit.Test

class TransientStepsTest {
    private fun item(id: Long, kind: String) = ChatItem(id = id, kind = kind, text = "t$id", meta = "{}")
    private fun steps(rows: List<Row_>) = rows.filterIsInstance<Row_.Steps>()

    @Test fun finishedTurnLeavesNoStepRows() {
        val chat = listOf(item(1, "user"), item(2, "activity"), item(3, "activity"), item(4, "agent"))
        assertEquals(0, steps(group(chat, working = false)).size)
    }

    @Test fun historyStepsNeverComeBackEvenWhileWorking() {
        val chat = listOf(item(1, "user"), item(2, "activity"), item(3, "agent"), item(4, "user"), item(5, "activity"), item(6, "activity"))
        val s = steps(group(chat, working = true))
        assertEquals(1, s.size)
        assertEquals(listOf(6L), s.single().items.map { it.id })
    }

    @Test fun stepsAreGoneAsSoonAsTheTurnStops() {
        val chat = listOf(item(1, "user"), item(2, "activity"), item(3, "activity"))
        assertEquals(1, steps(group(chat, working = true)).size)
        assertEquals(0, steps(group(chat, working = false)).size)
    }
}
