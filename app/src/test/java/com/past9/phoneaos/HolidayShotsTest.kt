package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.Outbox
import com.past9.phoneaos.remote.OutboxMark
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.SendFlow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ApprovalsActions
import com.past9.phoneaos.ui.screens.ApprovalsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 0.15.132 holiday polish: Approve all and the queued-message line, at 390 wide, light and dark. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class HolidayShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private val now = 1_797_465_200_000L
    private val outDir = File("/home/impetix/out/android-holiday-132").apply { mkdirs() }

    private fun start(content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark, accent = "lime", mascot = "ghost", dynamicColor = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
    }
    private fun cap(name: String) = rule.onRoot().captureRoboImage(File(outDir, "$name-${if (dark) "dark" else "light"}.png").path)

    private fun approval(id: Long, text: String, by: String, ago: Long) =
        ChatItem(id, "question", text, JSONObject().put("remoteKind", "approval").put("by", by).toString(), now - ago)

    @Test fun approveAllAnswersEveryWaitingApprovalAfterOneLook() {
        val answered = mutableListOf<Pair<Long, String>>()
        val items = listOf(
            approval(1, "APPROVAL|Send December invoice to Ben|To: ben@guavas.co.za", "Guavas Desk", 15 * 60_000L),
            approval(2, "APPROVAL|Delete 4 old preview deployments|Vercel personal team", "Cleanup helper", 40 * 60_000L),
            approval(3, "APPROVAL|Restart agent-node on impetix|systemctl --user restart agent-node", "Release owner", 2 * 3_600_000L),
            ChatItem(4, "question", "Which branch should the release build target?", JSONObject().put("options", org.json.JSONArray(listOf("main", "release"))).put("by", "Release Helper").toString(), now - 25 * 60_000L),
        )
        start { ApprovalsScreen(items, emptyList(), "Hina", ApprovalsActions(onAnswer = { id, a -> answered += id to a }), now = now) }
        cap("approvals-approve-all")
        rule.onNodeWithTag("approvals-approve-all").performClick()
        rule.mainClock.advanceTimeBy(900)
        cap("approvals-approve-all-sheet")
        assertEquals(0, answered.size)
    }

    @Test fun queuedMessageSaysItLeavesWhenTheSignalIsBack() {
        val ids = RemoteIds()
        val sending = Outbox.echo("s1", "On my way to the Eastern Cape", now, emptyList(), emptyList(), null, ids)
        val queued = Outbox.echo("s2", "Check the LondaCorp tender pack", now, emptyList(), emptyList(), null, ids)
            .let { it.copy(meta = Outbox.failed(it.meta, SendFlow.NO_BRAIN), createdAt = System.currentTimeMillis()) }
            .let { it.copy(meta = JSONObject(it.meta).apply { getJSONObject("outbox").put("sentAt", System.currentTimeMillis()) }.toString()) }
        val refused = Outbox.echo("s3", "Hi", now, emptyList(), emptyList(), null, ids).let { it.copy(meta = Outbox.failed(it.meta, "Disk full")) }
        start {
            Column(Modifier.padding(16.dp)) {
                Text(sending.text); OutboxMark(sending)
                Text(queued.text); OutboxMark(queued)
                Text(refused.text); OutboxMark(refused)
            }
        }
        rule.onNodeWithTag("outbox-queued").assertExists()
        rule.onNodeWithTag("outbox-failed").assertExists()
        cap("outbox-marks")
    }
}
