package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.*
import com.past9.phoneaos.miniapps.MiniAppInfo
import com.past9.phoneaos.people.Person
import com.past9.phoneaos.tools.Connection
import com.past9.phoneaos.tools.Toolkit
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.*
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class CleanupAfterShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val now = 1_797_465_200_000L // 16 Dec 2026
    private val hour = 3_600_000L
    private val outDir = File("/home/impetix/out/android-cleanup-1217/after").apply { mkdirs() }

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
    private fun cap(name: String) {
        rule.onRoot().captureRoboImage(File(outDir, "$name-${if (dark) "dark" else "light"}.png").path)
    }
    private fun scrollDown() {
        rule.onRoot().performTouchInput { swipeUp(startY = 1800f, endY = 300f, durationMillis = 300) }
        rule.mainClock.advanceTimeBy(1200)
    }

    private fun sampleHome(): HomeState {
        val items = listOf(
            ChatItem(1, "question", "APPROVAL|Send December invoice to Ben|To: ben@guavas.co.za\nAmount: R40,000", JSONObject().put("remoteKind", "approval").put("by", "Guavas Desk").toString(), now - 15 * 60_000L),
            // Already closed on server: must NOT appear as live waiting on Home or Approvals Waiting!
            ChatItem(2, "question", "APPROVAL|Publish Day of Reconciliation LinkedIn post|Strat Edge Solutions page", JSONObject().put("remoteKind", "approval").put("closedAt", now - 2 * hour).put("closedReason", "already-done").toString(), now - 4 * hour),
            // Older than 48h closed: must auto-archive out of Done!
            ChatItem(3, "question", "APPROVAL|Clean temporary StudyCanvas scripts|3 files in /tmp", JSONObject().put("remoteKind", "approval").put("closedAt", now - 72 * hour).put("closedReason", "expired").toString(), now - 76 * hour),
            ChatItem(4, "question", "Which branch should the release build target?", JSONObject().put("options", JSONArray(listOf("main", "release"))).put("by", "Release Helper").toString(), now - 25 * 60_000L),
            // Stale pending approval (>48h old): eligible for Dismiss stale
            ChatItem(6, "question", "APPROVAL|Approve staging DNS record update|staging.impetix.co.za", JSONObject().put("remoteKind", "approval").put("by", "Infra Helper").toString(), now - 60 * hour),
            // Recent approved (<48h)
            ChatItem(7, "question", "APPROVAL|Send Creek Meta pack to Neesha|PDF attached", JSONObject().put("remoteKind", "approval").put("answer", "Approve").put("decisionAt", now - 3 * hour).toString(), now - 4 * hour),
            ChatItem(5, "agent", "Build 10 finished and passed all checks. Ready for your review whenever you have a minute.", "{}", now - 10 * 60_000L),
        )
        val goals = listOf(
            GoalRow(1, "LondaCorp tender pack released with no drafts", "Release ready for client review", "open", now - 24 * hour),
            GoalRow(2, "Agent app stable on PC, server, Android and iPhone", "Runs cleanly over holiday", "open", now - 48 * hour),
            GoalRow(3, "Move into mom's house by March 2027", "Extension completed", "open", now - 120 * hour),
            GoalRow(4, "Cosmiprint content machine live", "Daily shorts and posters", "open", now - 168 * hour),
        )
        val tasks = listOf(
            TaskRow(id = 10, goalId = 1, title = "Confirm Mthashana/DTPC MoU signature", owner = "agent", status = "blocked", blocker = "Waiting for signed PDF from client", dueAt = now + hour, createdAt = now),
            TaskRow(id = 11, goalId = 2, title = "Upload Apple Developer ID verification", owner = "agent", status = "blocked", blocker = "Requires Ayanda's passport photo in Apple portal", dueAt = now + 2 * hour, createdAt = now),
            TaskRow(id = 12, goalId = 1, title = "Turn off WordPress fallback before 18 Dec", owner = "user", status = "todo", dueAt = now + 8 * hour, createdAt = now),
            TaskRow(id = 13, goalId = 2, title = "Sideload iOS build 10 and confirm impetix link", owner = "user", status = "todo", dueAt = now + 12 * hour, createdAt = now),
            TaskRow(id = 14, goalId = 1, title = "Chase TFG refund", owner = "user", status = "todo", dueAt = now - hour, createdAt = now),
            TaskRow(id = 15, goalId = 2, title = "Send Vuyisani follow-up draft", owner = "user", status = "todo", dueAt = now + 24 * hour, createdAt = now),
            TaskRow(id = 16, goalId = 3, title = "Confirm December R40,000 invoice sent", owner = "user", status = "todo", dueAt = now + 48 * hour, createdAt = now),
            TaskRow(id = 17, goalId = 1, title = "Fix 13 DRAFT sections in tender pack", owner = "agent", status = "doing", createdAt = now),
            TaskRow(id = 18, goalId = 1, title = "Generate final compliance checklist", owner = "agent", status = "done", createdAt = now),
        )
        val routines = listOf(
            TriggerRow(1, "Morning brief", "daily", "07:00", "Brief me on today", true, now - 24 * hour, "Sent 3 items"),
            TriggerRow(2, "Strat Edge Slack desk", "interval", "60", "Check deltas", true, now - hour, "Quiet"),
            TriggerRow(3, "Guavas mail watch", "email", "from:ben@guavas.co.za", "Watch for urgent mail", true, now - 2 * hour, "None"),
        )
        val minis = listOf(
            MiniAppInfo("cal", "Week calendar", "Every calendar in one view", "clock", 1, 3, true, now - hour),
            MiniAppInfo("ten", "Tender desk", "Readiness and deadlines", "grid", 2, 12, true, now - 2 * hour),
        )
        val people = listOf(
            Person(id = 1, name = "Mana (Mom)", note = "Hammarsdale", lastLogAt = now - 18 * 24 * hour),
            Person(id = 2, name = "Ben van Rooyen", note = "Guavas", lastLogAt = now - 2 * 24 * hour),
        )
        return HomeState(
            agentName = "Hina",
            userName = "Ayanda",
            status = AgentStatus(working = true, label = "Reviewing tender pack", helpers = 3),
            items = items,
            goals = goals,
            tasks = tasks,
            routines = routines,
            notifications24h = 18,
            notifApps = 4,
            browserLive = true,
            now = now,
            miniApps = minis,
            people = people,
            nodeName = "impetix",
            nodeOnline = true,
        )
    }

    @Test fun homeAfter() {
        val s = sampleHome()
        start {
            Box(Modifier.fillMaxSize()) {
                HomeScreen(s, HomeActions(onCall = {}))
                HomeBar("home", {}, {}, Modifier.align(Alignment.BottomCenter))
            }
        }
        cap("01-home-top")
        scrollDown()
        cap("02-home-bottom")
    }

    @Test fun approvalsWaitingAndDismissStale() {
        val s = sampleHome()
        val dismissed = mutableListOf<List<Long>>()
        val answered = mutableListOf<Pair<Long, String>>()
        start {
            ApprovalsScreen(
                items = s.items,
                tasks = s.tasks,
                agentName = s.agentName,
                now = now,
                actions = ApprovalsActions(
                    onAnswer = { id, ans -> answered += id to ans },
                    onDismissCards = { ids -> dismissed += ids },
                ),
            )
        }
        cap("03-approvals-waiting")
        // Tap "Dismiss stale" -> opens slide-up ConfirmSheet -> confirm dismisses ONLY stale ID 6, NEVER approves.
        rule.onNodeWithTag("approvals-dismiss-stale").performClick()
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("Dismiss stale").performClick()
        rule.mainClock.advanceTimeBy(600)
        assertEquals(listOf(listOf(6L)), dismissed)
        assertTrue(answered.isEmpty())
    }

    @Test fun approvalsDoneAfter() {
        val s = sampleHome()
        start {
            ApprovalsScreen(
                items = s.items,
                tasks = s.tasks,
                agentName = s.agentName,
                now = now,
                initialFilter = ApprovalFilter.DONE,
                actions = ApprovalsActions(),
            )
        }
        cap("04-approvals-done")
    }

    @Test fun profileAfter() {
        val s = sampleHome()
        val mems = listOf(
            MemoryRow(1, "How Ayanda wants his agent to work", "preference", "Decide it, do it, finish it.", "rules", true, "user", now, now),
            MemoryRow(2, "Where we are", "project", "LondaCorp tender pack and holiday prep.", "daily", true, "agent", now, now),
        )
        start { ProfileScreen(s, mems, ProfileActions()) }
        cap("05-profile-top")
        scrollDown()
        cap("06-profile-bottom")
    }

    @Test fun tasksAgentAfter() {
        val s = sampleHome()
        start { TasksScreen(s.goals, s.tasks, TaskActions(), startTab = 1) }
        cap("07-tasks-agent")
    }

    @Test fun connectionsAfter() {
        start {
            ConnectionsScreen(
                ConnectionsState(
                    hasKey = true,
                    remote = true,
                    connected = listOf(Connection("c1", "gmail", "ACTIVE", "ayanda@example.com"), Connection("c2", "slack", "ACTIVE", "Strat Edge")),
                    toolkits = listOf(Toolkit("gmail", "Gmail", "", "", 0, false, true), Toolkit("slack", "Slack", "", "", 0, false, true)),
                ),
                ConnectionsActions(),
            )
        }
        cap("08-connections")
    }
}
