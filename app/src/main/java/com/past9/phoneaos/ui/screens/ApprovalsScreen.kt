package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.AgentText
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.CollapsibleBody
import com.past9.phoneaos.ui.CollapsibleSectionHeader
import com.past9.phoneaos.ui.ConfirmSheet
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.relativeTimeL
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import com.past9.phoneaos.ui.theme.Radius
import org.json.JSONObject

enum class ApprovalFilter { WAITING, DONE }

/** Pure data split for the Approvals screen, shared by UI and tests. */
data class ApprovalsPartition(
    /** Only truly live pending approvals, questions, and connect requests, newest first. */
    val waiting: List<ChatItem>,
    /** Live pending cards older than 48 h (eligible for "Dismiss stale", never auto-approved). */
    val staleWaiting: List<ChatItem>,
    /** Blocked agent steps that wait on the user, kept separate from live approvals. */
    val blockedTasks: List<TaskRow>,
    /** Non-pending cards resolved within the last 48 h and not dismissed, newest first. */
    val recentDone: List<ChatItem>,
    /** Non-pending cards older than 48 h (auto-archived out of the active Done list). */
    val archivedDone: List<ChatItem>,
) {
    companion object {
        fun from(items: List<ChatItem>, tasks: List<TaskRow>, now: Long): ApprovalsPartition {
            val cards = items.filter { CardLifecycle.isCard(it) }
            val waiting = cards.filter { CardLifecycle.isLivePending(it) }.sortedByDescending { it.createdAt }
            val stale = waiting.filter { CardLifecycle.isStalePending(it, now) }
            val nonPending = cards.filter { !CardLifecycle.isLivePending(it) && !CardLifecycle.isRoutedPending(CardLifecycle.meta(it)) }
            val recentDone = nonPending
                .filter { !CardLifecycle.isArchivedDone(it, now) }
                .sortedByDescending { CardLifecycle.resolvedAt(it) }
            val archivedDone = nonPending
                .filter { CardLifecycle.isArchivedDone(it, now) && !CardLifecycle.isDismissed(CardLifecycle.meta(it)) }
                .sortedByDescending { CardLifecycle.resolvedAt(it) }
            val blocked = tasks.filter { it.status == "blocked" && it.blocker.isNotBlank() && it.owner == "agent" }
                .sortedByDescending { it.updatedAt }
            return ApprovalsPartition(waiting, stale, blocked, recentDone, archivedDone)
        }
    }
}

data class ApprovalsActions(
    val onBack: () -> Unit = {},
    val onAnswer: (Long, String) -> Unit = { _, _ -> },
    /** Dismisses one or more approval/question cards without EVER approving them; syncs to the node when linked. */
    val onDismissCards: (List<Long>) -> Unit = {},
    val onOpenChatAt: (Long) -> Unit = {},
    val onOpenTask: (Long) -> Unit = {},
)

@Composable
fun ApprovalsScreen(
    items: List<ChatItem>,
    tasks: List<TaskRow>,
    agentName: String,
    actions: ApprovalsActions,
    now: Long = System.currentTimeMillis(),
    initialFilter: ApprovalFilter = ApprovalFilter.WAITING,
    bottomPadding: Dp = 48.dp,
) {
    val cs = MaterialTheme.colorScheme
    val part = remember(items, tasks, now) { ApprovalsPartition.from(items, tasks, now) }
    var filter by remember { mutableStateOf(initialFilter) }
    var reviewItem by remember { mutableStateOf<ChatItem?>(null) }
    var showBlocked by remember { mutableStateOf(false) }
    var showArchived by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<String?>(null) } // "stale" | "clear-waiting" | "clear-done"

    /** Live approvals (not questions or app connects) that one Approve all may answer. */
    val approvable = remember(part) { part.waiting.filter { Approval.isApproval(it) && com.past9.phoneaos.tools.ConnectRequest.parse(it.text) == null } }
    val subtitle = when {
        part.waiting.isEmpty() -> "All caught up"
        part.waiting.size == 1 -> "1 waiting for your decision"
        else -> "${part.waiting.size} waiting for your decision"
    }

    SubScreen(
        title = "Approvals",
        subtitle = subtitle,
        onBack = actions.onBack,
        actions = {
            if (filter == ApprovalFilter.WAITING && part.waiting.isNotEmpty()) {
                TextButton(onClick = { confirmAction = "clear-waiting" }, modifier = Modifier.testTag("approvals-clear-all")) {
                    Text("Clear all")
                }
            } else if (filter == ApprovalFilter.DONE && part.recentDone.isNotEmpty()) {
                TextButton(onClick = { confirmAction = "clear-done" }, modifier = Modifier.testTag("approvals-clear-done")) {
                    Text("Clear all")
                }
            }
        },
    ) { pad ->
        val side = com.past9.phoneaos.ui.sidePad(16.dp)
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = side, end = side, top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "filters") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = filter == ApprovalFilter.WAITING,
                        onClick = { filter = ApprovalFilter.WAITING },
                        label = { Text(if (part.waiting.isEmpty()) "Waiting" else "Waiting (${part.waiting.size})") },
                        leadingIcon = if (filter == ApprovalFilter.WAITING) ({ Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp)) }) else null,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.testTag("approvals-filter-waiting"),
                    )
                    FilterChip(
                        selected = filter == ApprovalFilter.DONE,
                        onClick = { filter = ApprovalFilter.DONE },
                        label = { Text(if (part.recentDone.isEmpty()) "Done" else "Done (${part.recentDone.size})") },
                        leadingIcon = if (filter == ApprovalFilter.DONE) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.testTag("approvals-filter-done"),
                    )
                    if (filter == ApprovalFilter.WAITING && approvable.size >= 2) {
                        // "You can't ask me one by one" (11 Dec 2026): every waiting approval in one tap, after one look.
                        AssistChip(
                            onClick = { confirmAction = "approve-all" },
                            label = { Text("Approve all (${approvable.size})") },
                            leadingIcon = { Icon(Icons.Rounded.DoneAll, null, Modifier.size(16.dp)) },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.testTag("approvals-approve-all"),
                        )
                    }
                    if (filter == ApprovalFilter.WAITING && part.staleWaiting.isNotEmpty()) {
                        AssistChip(
                            onClick = { confirmAction = "stale" },
                            label = { Text("Dismiss stale (${part.staleWaiting.size})") },
                            leadingIcon = { Icon(Icons.Rounded.CleaningServices, null, Modifier.size(16.dp)) },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.testTag("approvals-dismiss-stale"),
                        )
                    }
                }
            }

            if (filter == ApprovalFilter.WAITING) {
                if (part.waiting.isEmpty()) {
                    item(key = "waiting-empty") {
                        EmptyState(
                            title = "Nothing waiting",
                            line = "Live approvals and questions from your agent appear here.",
                            shape = MaterialShapes.Cookie9Sided,
                        )
                    }
                } else {
                    items(part.waiting, key = { "w-${it.id}" }) { item ->
                        WaitingApprovalRow(
                            item = item,
                            now = now,
                            onReview = { reviewItem = item },
                            onAnswer = { opt -> actions.onAnswer(item.id, opt) },
                            onDismiss = { actions.onDismissCards(listOf(item.id)) },
                            onOpenChat = { actions.onOpenChatAt(item.id) },
                        )
                    }
                }

                if (part.blockedTasks.isNotEmpty()) {
                    item(key = "blocked-header") {
                        CollapsibleSectionHeader(
                            eyebrow = "Blocked steps",
                            summary = "${part.blockedTasks.size} agent ${if (part.blockedTasks.size == 1) "step needs" else "steps need"} input",
                            expanded = showBlocked,
                            onToggle = { showBlocked = !showBlocked },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    item(key = "blocked-body") {
                        CollapsibleBody(showBlocked) {
                            AppCard(padding = PaddingValues(vertical = 4.dp)) {
                                part.blockedTasks.forEachIndexed { idx, t ->
                                    Surface(onClick = { actions.onOpenTask(t.id) }, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Rounded.PauseCircle, null, Modifier.size(20.dp), tint = cs.tertiary)
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(t.blocker, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                            Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = cs.onSurfaceVariant)
                                        }
                                    }
                                    if (idx < part.blockedTasks.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = cs.outlineVariant.copy(alpha = 0.5f))
                                }
                            }
                        }
                    }
                }
            } else {
                item(key = "done-auto-note") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Last 48 hours · older items auto-archive", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                        AnsweredForYou(items, agentName)
                    }
                }
                if (part.recentDone.isEmpty()) {
                    item(key = "done-empty") {
                        EmptyState(
                            title = "No recent decisions",
                            line = "Decisions from the last 48 hours appear here. Older ones archive automatically.",
                            shape = MaterialShapes.Clover4Leaf,
                        )
                    }
                } else {
                    item(key = "done-list") {
                        AppCard(padding = PaddingValues(vertical = 4.dp)) {
                            part.recentDone.forEachIndexed { idx, item ->
                                DoneApprovalRow(item, now) { reviewItem = item }
                                if (idx < part.recentDone.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = cs.outlineVariant.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
                if (part.archivedDone.isNotEmpty()) {
                    item(key = "archived-header") {
                        CollapsibleSectionHeader(
                            eyebrow = "Archived",
                            summary = "${part.archivedDone.size} older than 48 hours",
                            expanded = showArchived,
                            onToggle = { showArchived = !showArchived },
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    item(key = "archived-body") {
                        CollapsibleBody(showArchived) {
                            AppCard(padding = PaddingValues(vertical = 4.dp), container = cs.surfaceContainerLowest) {
                                part.archivedDone.take(40).forEachIndexed { idx, item ->
                                    DoneApprovalRow(item, now) { reviewItem = item }
                                    if (idx < minOf(part.archivedDone.size, 40) - 1) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = cs.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    reviewItem?.let { item ->
        if (Approval.isApproval(item)) {
            ApprovalSheet(item, onAnswer = { id, ans -> actions.onAnswer(id, ans); reviewItem = null }, onDismiss = { reviewItem = null }, agentName = agentName)
        } else {
            QuestionReviewSheet(item, onAnswer = { opt -> actions.onAnswer(item.id, opt); reviewItem = null }, onOpenChat = { reviewItem = null; actions.onOpenChatAt(item.id) }, onDismiss = { reviewItem = null })
        }
    }

    when (confirmAction) {
        "approve-all" -> ConfirmSheet(
            icon = Icons.Rounded.DoneAll,
            eyebrow = "Approvals",
            title = "Approve all ${approvable.size}?",
            line = approvable.take(4).joinToString("\n") { "· " + (runCatching { Approval.of(it).summary }.getOrNull() ?: it.text).lineSequence().firstOrNull().orEmpty().take(80) } +
                (if (approvable.size > 4) "\n· and ${approvable.size - 4} more" else ""),
            confirm = "Approve all",
            onConfirm = { confirmAction = null; approvable.forEach { actions.onAnswer(it.id, "Approve") } },
            onDismiss = { confirmAction = null },
        )
        "stale" -> ConfirmSheet(
            icon = Icons.Rounded.CleaningServices,
            eyebrow = "Approvals",
            title = "Dismiss ${part.staleWaiting.size} stale ${if (part.staleWaiting.size == 1) "request" else "requests"}?",
            line = "Requests older than 48 hours will be closed as dismissed across your devices. Nothing will be approved.",
            confirm = "Dismiss stale",
            onConfirm = { confirmAction = null; actions.onDismissCards(part.staleWaiting.map { it.id }) },
            onDismiss = { confirmAction = null },
        )
        "clear-waiting" -> ConfirmSheet(
            icon = Icons.Rounded.DoneAll,
            eyebrow = "Approvals",
            title = "Dismiss all ${part.waiting.size} waiting?",
            line = "Every waiting card will be closed as dismissed and synced across your devices. Nothing will be approved.",
            confirm = "Dismiss all",
            onConfirm = { confirmAction = null; actions.onDismissCards(part.waiting.map { it.id }) },
            onDismiss = { confirmAction = null },
            destructive = true,
        )
        "clear-done" -> ConfirmSheet(
            icon = Icons.Rounded.ClearAll,
            eyebrow = "Approvals",
            title = "Clear ${part.recentDone.size} completed ${if (part.recentDone.size == 1) "item" else "items"}?",
            line = "Completed cards will be archived out of this list across your devices. Chat history stays intact.",
            confirm = "Clear list",
            onConfirm = { confirmAction = null; actions.onDismissCards(part.recentDone.map { it.id }) },
            onDismiss = { confirmAction = null },
        )
    }
}

@Composable
private fun WaitingApprovalRow(
    item: ChatItem,
    now: Long,
    onReview: () -> Unit,
    onAnswer: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenChat: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isApproval = Approval.isApproval(item)
    val a = remember(item.id, item.text, item.meta) { if (isApproval) Approval.of(item) else null }
    val stale = CardLifecycle.isStalePending(item, now)
    val connect = remember(item.text) { com.past9.phoneaos.tools.ConnectRequest.parse(item.text) }
    val meta = remember(item.meta) { CardLifecycle.meta(item) }
    val opts = remember(item.meta) { meta.optJSONArray("options")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }.orEmpty() }

    Surface(
        onClick = if (isApproval) onReview else onOpenChat,
        shape = MaterialTheme.shapes.large,
        color = if (stale) cs.surfaceContainerLow else cs.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            val fg = if (stale) cs.onSurface else cs.onTertiaryContainer
            val subFg = if (stale) cs.onSurfaceVariant else cs.onTertiaryContainer.copy(alpha = 0.8f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when {
                        connect != null -> Icons.Rounded.Link
                        a?.isCommand == true -> Icons.Rounded.Terminal
                        isApproval -> Icons.Rounded.Shield
                        else -> Icons.Rounded.HelpOutline
                    },
                    null,
                    Modifier.size(16.dp),
                    tint = subFg,
                )
                Spacer(Modifier.width(6.dp))
                val label = when {
                    connect != null -> stringResource(R.string.home_connect_app)
                    isApproval -> a?.askedBy?.ifBlank { "Approval" } ?: "Approval"
                    else -> meta.optString("by").ifBlank { meta.optString("whyBy").ifBlank { "Question" } }
                }
                Text(label.uppercase(), style = Eyebrow, color = subFg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (stale) StatusPill("Stale", cs.surfaceContainerHighest, cs.onSurfaceVariant)
                else if (item.createdAt > 0L) Text(relativeTimeL(item.createdAt, now), style = MaterialTheme.typography.labelSmall, color = subFg)
            }
            Spacer(Modifier.height(6.dp))
            val title = when {
                connect != null -> connect.summary
                a != null -> a.summary
                else -> item.text
            }
            AgentText(title, style = MaterialTheme.typography.titleMedium, color = fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detailLine = when {
                a != null && a.target.isNotBlank() -> a.target
                a != null && a.details.isNotBlank() -> plainStart(a.details).lineSequence().firstOrNull().orEmpty()
                else -> ""
            }
            if (detailLine.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(detailLine, style = MaterialTheme.typography.bodySmall, color = subFg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    connect != null -> {
                        Button(onClick = { onAnswer("Connect") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 44.dp)) {
                            Text(stringResource(R.string.home_connect))
                        }
                        OutlinedButton(onClick = { onAnswer("Decline") }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 44.dp)) {
                            Text(stringResource(R.string.home_decline), color = fg)
                        }
                    }
                    isApproval -> {
                        Button(onClick = onReview, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 44.dp)) {
                            Text(stringResource(R.string.chat_review))
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, "Dismiss without approving", tint = subFg)
                        }
                    }
                    opts.isNotEmpty() -> {
                        opts.take(2).forEach { opt ->
                            FilledTonalButton(onClick = { onAnswer(opt) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 44.dp)) {
                                Text(opt, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, "Dismiss", tint = subFg)
                        }
                    }
                    else -> {
                        Button(onClick = onOpenChat, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 44.dp)) {
                            Text(stringResource(R.string.ui_open))
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, "Dismiss", tint = subFg)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DoneApprovalRow(item: ChatItem, now: Long, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val extra = LocalExtra.current
    val isApproval = Approval.isApproval(item)
    val a = remember(item.id, item.text, item.meta) { if (isApproval) Approval.of(item) else null }
    val meta = remember(item.meta) { CardLifecycle.meta(item) }
    val title = a?.summary ?: item.text.lineSequence().firstOrNull().orEmpty()
    val statusText = when {
        a != null -> a.decided
        CardLifecycle.isDismissed(meta) -> "Dismissed"
        CardLifecycle.isClosed(meta) -> "Closed"
        else -> "Answered"
    }
    val approved = a?.approved == true
    val at = CardLifecycle.resolvedAt(item, meta)
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(Radius.sm)).background(if (approved) extra.successContainer else cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (approved) Icons.Rounded.Check else if (a?.closed == true || CardLifecycle.isClosed(meta)) Icons.Rounded.Schedule else Icons.Rounded.Close,
                    null,
                    Modifier.size(16.dp),
                    tint = if (approved) extra.success else cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                AgentText(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(
                    statusText,
                    if (at > 0L) relativeTimeL(at, now) else null,
                ).joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodySmall, color = if (approved) extra.success else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun QuestionReviewSheet(item: ChatItem, onAnswer: (String) -> Unit, onOpenChat: () -> Unit, onDismiss: () -> Unit) {
    val meta = remember(item.meta) { CardLifecycle.meta(item) }
    val opts = remember(item.meta) { meta.optJSONArray("options")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }.orEmpty() }
    val pending = CardLifecycle.isLivePending(item)
    com.past9.phoneaos.ui.AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            com.past9.phoneaos.ui.SheetHead(Icons.Rounded.HelpOutline, if (pending) "Question" else "Answered", item.text.lineSequence().firstOrNull().orEmpty())
            val answer = meta.optString("answer")
            if (!pending) {
                Text(answer.ifBlank { meta.optString("closedWhy").ifBlank { "Closed" } }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (opts.isNotEmpty()) {
                opts.forEach { opt ->
                    Button(onClick = { onAnswer(opt) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(opt) }
                }
            }
            OutlinedButton(onClick = onOpenChat, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text("Open in chat")
            }
        }
    }
}
