package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.ui.AgentText
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.RestartAlt

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.past9.phoneaos.R
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.ProjectIconTile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * One of the computer's project chats, opened from a "Sent to ..." line (29 Oct 2026, @-mentions). It reads that chat's
 * newest messages by index (data.where), follows it live from the events the link already carries (its rows changing,
 * its run starting and ending), and sends what he types into it. Nothing is kept on the phone: it is a window.
 */
@Composable
fun ProjectChatScreen(chat: String, name: String, onBack: () -> Unit,
                      /** The computer's cards; only this project's show here (the main thread shows them all). */
                      live: com.past9.phoneaos.remote.LiveCardsUi? = null,
                      /** Settings' "Show background agent messages": on, the agent's own helper/routine rows stay inline, muted. */
                      showBackground: Boolean = false) {
    val session = RemoteHub.session.collectAsStateWithLifecycle().value
    val project = session?.mentions?.collectAsStateWithLifecycle()?.value?.firstOrNull { it.name == name }
    // System back goes to the main thread too, the same as the arrow.
    androidx.activity.compose.BackHandler { onBack() }
    val mine = remember(live, chat, project?.id, name) { live?.scoped(chat, project?.id.orEmpty(), name) }
    // The same fold as the main chat (one choice for the whole app, kept): folded, this chat's list becomes the small
    // bubbles above the message box, one per project with its count, exactly like the main chat's. It starts folded
    // when the list is long.
    val fold = com.past9.phoneaos.remote.rememberAgentsFold()
    val agentsFolded = live != null && com.past9.phoneaos.remote.pillGroups(live.cards).isNotEmpty() && fold.folded(maxOf(mine?.cards?.size ?: 0, live.cards.count { it.working }))
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val box = remember(chat) { com.past9.phoneaos.ui.ComposerBoxes.box("chat:$chat") }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val appScope = com.past9.phoneaos.App.graph(androidx.compose.ui.platform.LocalContext.current).scope
    val tools = com.past9.phoneaos.ui.LocalComposerTools.current
    var more by remember { mutableStateOf(false) }
    var loadingOlder by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val mainName = com.past9.phoneaos.App.graph(ctx).settings.state.collectAsStateWithLifecycle().value.agentName
    val sendTo = com.past9.phoneaos.ui.rememberSendTo(chat, mainName) { c, n -> if (c == "main") onBack() else live?.openChat?.invoke(c, n) }
    var actionFor by remember(chat) { mutableStateOf<com.past9.phoneaos.data.ChatItem?>(null) }
    var askNewChat by remember(chat) { mutableStateOf(false) }
    // Stop with this chat's agents running asks first. Updated state, not the value: the composer's gesture handler can
    // hold on to an older callback.
    var askStop by remember { mutableStateOf(false) }
    LaunchedEffect(chat) { askStop = false }
    val latestMine by rememberUpdatedState(mine)
    val agentsRunning = { latestMine?.cards.orEmpty().any { it.working && !it.waiting } }
    val stopChat: () -> Unit = { session?.let { s -> scope.launch { runCatching { s.call("chat.stop", listOf(chat), 15_000) } } } }
    // Background rows (what the agent's own helpers, routines and projects sent it) fold into one quiet line each run, the
    // same rule as the main chat (remote/Background.kt); switched on in Settings they stay inline, muted.
    val background = remember(rows) { com.past9.phoneaos.remote.Background.hiddenRows(rows) }
    var opened by remember(chat) { mutableStateOf<Set<String>>(emptySet()) }
    val folded = if (showBackground) emptySet<String>() else background
    val parts = remember(rows, folded, opened) { projectParts(rows, folded, opened) }

    // Mobile-data rules: the newest PAGE messages, older ones a page at a time as he scrolls up (data.where before).
    suspend fun page(s: RemoteSession, before: Long?): List<JSONObject> {
        val a = s.call("data.where", listOf("chat_item", com.past9.phoneaos.remote.Mentions.pageWhere(chat, PAGE, before)), 30_000) as? org.json.JSONArray ?: return emptyList()
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        // A New chat in this chat on the computer closes what came before its divider without deleting it, and this
        // window reads the rows themselves: hide the closed ones here, or a chat cleared there comes back here.
        return RemoteRows.openIn(rows, chat)
    }
    suspend fun load(s: RemoteSession) {
        runCatching { page(s, null) to s.chatRunning(chat) }
            // Merged, then closed again by the newest divider in the lot (8 Dec 2026): a read that started before a New chat and
            // landed after it used to merge the old conversation straight back into the chat that had just opened clean.
            .onSuccess { (r, w) -> if (!loaded) more = r.size >= PAGE; rows = RemoteRows.openIn(com.past9.phoneaos.remote.Mentions.merge(rows, r), chat); working = w; problem = ""; loaded = true }
            .onFailure { problem = ctx.getString(R.string.proj_chat_read_failed, it.message); loaded = true }
    }
    suspend fun loadOlder(s: RemoteSession) {
        if (loadingOlder || !more) return
        loadingOlder = true
        val oldest = rows.minOfOrNull { it.optLong("createdAt") } ?: 0L
        runCatching { page(s, oldest) }
            .onSuccess { r -> more = r.size >= PAGE; rows = com.past9.phoneaos.remote.Mentions.merge(rows, r); android.util.Log.i("Mentions", "older page: ${r.size} rows") }
            .onFailure { problem = ctx.getString(R.string.proj_chat_older_failed, it.message) }
        loadingOlder = false
    }
    // Scrolled up to the top: the page above.
    val atTop by remember { derivedStateOf { list.firstVisibleItemIndex == 0 && list.layoutInfo.totalItemsCount > 0 } }
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(atTop, more, session, settled) { if (atTop && more && loaded && settled) session?.let { loadOlder(it) } }
    LaunchedEffect(session, chat) {
        val s = session ?: return@LaunchedEffect
        load(s)
        // Follow it: a row of this chat changed, or its run started or ended. A burst of changes is read once.
        s.events.filter { (event, payload) -> concerns(event, payload, chat) }.collectLatest { delay(if (s.metered) 900 else 400); load(s) }
    }
    // Follow the newest message (not when a page above arrives).
    val newestKey = rows.lastOrNull()?.let { it.optString("id") + it.optString("text").length }
    // Only while he is at the end: reading older messages, he stays put and the pill says what came in (ui/NewBelow.kt).
    val atBottom by remember { derivedStateOf { val li = list.layoutInfo; li.totalItemsCount == 0 || (li.visibleItemsInfo.lastOrNull()?.index ?: -1) >= li.totalItemsCount - 1 } }
    var stick by remember(chat) { mutableStateOf(true) }
    var seenIds by remember(chat) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(list) { androidx.compose.runtime.snapshotFlow { list.isScrollInProgress }.filter { !it }.collect { if (settled) stick = atBottom } }
    LaunchedEffect(stick, rows) { if (stick) seenIds = rows.mapTo(HashSet()) { it.optString("id") } }
    LaunchedEffect(newestKey) {
        if (rows.isNotEmpty()) {
            if (stick || !settled || rows.last().optString("kind") == "user") { stick = true; list.scrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
            delay(300); settled = true
        }
    }
    val mineRows = remember(rows) { rows.map(::itemOf) }
    val chipRow = remember(mineRows, working) { com.past9.phoneaos.remote.SendToChat.chipRow(mineRows, working)?.let { id -> mineRows.firstOrNull { it.id == id }?.let(com.past9.phoneaos.remote.SendToChat::key) } }
    val newBelow = remember(rows, seenIds, stick) { if (stick) 0 else com.past9.phoneaos.ui.NewBelow.countNewRows(rows, seenIds) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.proj_back_to_chat)) }
                // The title opens the project switcher (ui/ProjectSwitcher.kt): the main chat, or another project's newest chat.
                com.past9.phoneaos.ui.SwitcherTitle(chat, { c, n -> if (c == com.past9.phoneaos.remote.RunningList.MAIN) onBack() else live?.openChat?.invoke(c, n) }, Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (project != null) ProjectIconTile(project.name, project.glyph, project.color, project.image, 32.dp, working = working)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (working) stringResource(R.string.svc_work_on_it) else stringResource(R.string.proj_chat_on_computer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                }
                }
                IconButton(onClick = { askNewChat = true }) { Icon(Icons.Rounded.RestartAlt, stringResource(R.string.proj_new_chat_here_cd)) }
            }
            }
        },
        bottomBar = {
            // THE message box (the main chat's): photos, documents, camera, mic, '@' another project. Its sends carry
            // their pictures (sendTo uploads each first; before 0.15.11 this box was text only and sent none).
            val acts = com.past9.phoneaos.ui.composerActionsFor(box, tools, working, appScope, send = { text, pics, files ->
                val s = session ?: throw java.io.IOException(ctx.getString(R.string.chat_not_linked))
                s.sendTo(chat, text, pics, files)
                scope.launch { load(s) }
            }, stop = { if (agentsRunning()) askStop = true else stopChat() },
                onFailed = { problem = ctx.getString(R.string.proj_send_failed, it) })
            Column {
            if (live != null && agentsFolded) Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
                com.past9.phoneaos.remote.AgentsPill(live, onOpen = {
                    fold.set(true)
                    scope.launch { delay(120); list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
                })
            }
            MessageComposer(box.draft, { box.draft = it }, working, acts, box.attachments, box.docs.keys.toList(), tools?.listening(box) == true, placeholder = stringResource(R.string.proj_message_to, name), dictationOwner = box, sending = box.sending, waiting = box.finishing,
                failed = box.failed, onRetry = box.retry)
            }
        },
    ) { pad ->
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (more) item(key = "older") { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TextButton(onClick = { session?.let { s -> scope.launch { loadOlder(s) } } }, enabled = !loadingOlder) { Text(if (loadingOlder) stringResource(R.string.chat_loading) else stringResource(R.string.chat_earlier_messages)) } } }
            if (problem.isNotEmpty()) item(key = "problem") { Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (!loaded) item(key = "loading") { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingIndicator() } }
            else if (rows.isEmpty() && problem.isEmpty()) item(key = "empty") { Text(stringResource(R.string.proj_chat_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(parts, key = { it.key }) { part ->
                when (part) {
                    is ProjectPart.One -> ProjectRowView(part.row, session, muted = showBackground && part.row.optString("id") in background, sendTo = sendTo, chipRow = chipRow) { actionFor = it }
                    is ProjectPart.Folded -> if (part.expanded) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        part.rows.forEach { ProjectRowView(it, session, muted = true) }
                        BackgroundLine(stringResource(R.string.chat_background_hide), Modifier.padding(top = 2.dp)) { opened = opened - part.firstId }
                    } else BackgroundLine(pluralStringResource(R.plurals.chat_background_updates, part.rows.size, part.rows.size)) { opened = opened + part.firstId }
                }
            }
            if (mine != null && mine.cards.isNotEmpty() && !agentsFolded) item(key = "live-cards") { com.past9.phoneaos.remote.LiveCardList(mine, onCollapse = { fold.set(false) }) }
            if (working) item(key = "working") {
                Row(verticalAlignment = Alignment.CenterVertically) { LoadingIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.proj_working), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.BottomCenter) {
            com.past9.phoneaos.ui.NewBelowPill(settled && !atBottom && rows.isNotEmpty(), newBelow) {
                stick = true; scope.launch { list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
            }
        }
    }
    actionFor?.let { com.past9.phoneaos.ui.MessageActionSheet(it, canSelect = false, onAction = {}, onDismiss = { actionFor = null }, canReply = false, sendTo = sendTo) }
    // The agents or the run ended while he was being asked: the question no longer holds.
    if (askStop && (!working || !agentsRunning())) askStop = false
    if (askStop) com.past9.phoneaos.ui.StopConfirmSheet(
        eyebrow = stringResource(R.string.ui_project_eyebrow), title = stringResource(R.string.stop_guard_project_title),
        line = stringResource(R.string.stop_guard_project_line, name), confirm = stringResource(R.string.stop_guard_stop_agents),
        cancel = stringResource(R.string.stop_guard_keep_going),
        onConfirm = { if (askStop) { askStop = false; stopChat() } }, onDismiss = { askStop = false })
    // A slide-up sheet, never a pop-up: what New chat in this chat does, said before it does it.
    if (askNewChat) com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.RestartAlt, name, stringResource(R.string.proj_new_chat_q),
        stringResource(R.string.proj_new_chat_line), stringResource(R.string.proj_new_chat),
        onConfirm = {
            askNewChat = false
            val s = session
            if (s == null) problem = ctx.getString(R.string.proj_not_linked_now)
            else scope.launch {
                problem = when (s.newChat(chat)) {
                    com.past9.phoneaos.remote.NewChatOutcome.STARTED -> { rows = emptyList(); more = false; loaded = true; load(s); "" }
                    com.past9.phoneaos.remote.NewChatOutcome.COMPUTER_OLDER -> ctx.getString(R.string.proj_computer_older)
                    com.past9.phoneaos.remote.NewChatOutcome.UNREACHABLE -> ctx.getString(R.string.proj_unreachable)
                    com.past9.phoneaos.remote.NewChatOutcome.NOT_LINKED -> ctx.getString(R.string.proj_not_linked_now)
                }
            }
        },
        onDismiss = { askNewChat = false })
}

/** A row of the computer's as the send rules read it: the id is only a place in this list, never a row of the phone's. */
internal fun itemOf(row: JSONObject) = com.past9.phoneaos.data.ChatItem(row.optString("id").hashCode().toLong(), row.optString("kind"), row.optString("text"),
    RemoteRows.withRid(row.optString("meta").ifBlank { "{}" }, row.optString("id")), row.optLong("createdAt"))

/** Messages read at a time on the phone (mobile-data rules). */
internal const val PAGE = 20

/** Whether a link event is about this chat: one of its rows, or its run starting or ending. */
internal fun concerns(event: String, payload: Any?, chat: String): Boolean {
    val p = payload as? JSONObject ?: return false
    return when (event) {
        RemoteSession.EVT_CHAT -> p.optString("chat") == chat && p.optString("type") in setOf("run_started", "run_finished", "chat_changed")
        RemoteSession.EVT_DATA -> p.optString("entity") == "chat_item" && (p.optJSONObject("row")?.let { RemoteRows.chatOf(it) == chat } ?: false)
        else -> false
    }
}

/**
 * A project chat message's pictures (its attachments and images on the computer), drawn under the bubble. On Wi-Fi they
 * come at once; on mobile data a tap brings them (the same rule as the main chat).
 */
@Composable
private fun RowPictures(row: JSONObject, session: RemoteSession?) {
    val meta = remember(row.optString("id"), row.optString("meta")) { runCatching { JSONObject(row.optString("meta").ifBlank { "{}" }) }.getOrNull() ?: JSONObject() }
    val count = remember(meta) { RemoteRows.mediaPaths(meta).size }
    if (count == 0 || session == null) return
    var local by remember(meta) { mutableStateOf<List<String>>(emptyList()) }
    var asked by remember(meta) { mutableStateOf(false) }
    LaunchedEffect(meta, asked) { local = runCatching { session.picturesOf(meta, force = asked).values.toList() }.getOrDefault(emptyList()) }
    Spacer(Modifier.height(6.dp))
    val sentAlt = stringResource(R.string.proj_photo_you_sent)
    if (local.isNotEmpty()) com.past9.phoneaos.ui.ImageStrip(local.map { com.past9.phoneaos.ui.ChatImage(java.io.File(it).toURI().toString(), sentAlt) }, Modifier.widthIn(max = 320.dp))
    else Surface(onClick = { asked = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(androidx.compose.material.icons.Icons.Rounded.Image, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(pluralStringResource(R.plurals.proj_photos_tap, count, count), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * A project chat's rows as it is drawn: every row, except the background ones, which fold into one quiet line per unbroken
 * run (the same rule and the same words as the main chat, remote/Background.kt).
 */
internal sealed interface ProjectPart {
    val key: String
    val firstId: String
    data class One(val row: JSONObject) : ProjectPart {
        override val key = "p" + row.optString("id")
        override val firstId = row.optString("id")
    }
    data class Folded(val rows: List<JSONObject>, val expanded: Boolean) : ProjectPart {
        override val key = "bgp" + (rows.firstOrNull()?.optString("id") ?: "")
        override val firstId = rows.firstOrNull()?.optString("id") ?: ""
    }
}

/** [folded]: the background rows still hidden. [opened]: the runs he opened, by the run's first row id. */
internal fun projectParts(rows: List<JSONObject>, folded: Set<String>, opened: Set<String>): List<ProjectPart> {
    val out = mutableListOf<ProjectPart>()
    var run = mutableListOf<JSONObject>()
    fun flushRun() { if (run.isNotEmpty()) { out += ProjectPart.Folded(run.toList(), run.first().optString("id") in opened); run.clear() } }
    rows.forEach { row ->
        if (row.optString("id") in folded) run += row
        else { flushRun(); out += ProjectPart.One(row) }
    }
    flushRun()
    return out
}

/** One row of a project chat, drawn as it always was; a background row goes through the same drawing, muted. */
@Composable
private fun ProjectRowView(row: JSONObject, session: RemoteSession?, muted: Boolean = false, sendTo: com.past9.phoneaos.ui.SendToUi? = null, chipRow: String? = null,
                           onLongPress: (com.past9.phoneaos.data.ChatItem) -> Unit = {}) {
    val drawn: @Composable () -> Unit = {
        when (row.optString("kind")) {
            "user" -> {
                val via = runCatching { JSONObject(row.optString("meta").ifBlank { "{}" }).optJSONObject("via") }.getOrNull()
                val item = remember(row) { itemOf(row) }
                val his = sendTo != null && com.past9.phoneaos.remote.SendToChat.isOwn(item)
                Column(Modifier.fillMaxWidth().then(if (his) Modifier.pointerInput(item.meta) { detectTapGestures(onLongPress = { onLongPress(item) }) } else Modifier), horizontalAlignment = Alignment.End) {
                    if (via != null) Text(stringResource(R.string.proj_from, via.optString("name").ifBlank { stringResource(R.string.proj_another_chat) }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (row.optString("text").isNotBlank()) Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.md), color = if (via == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.widthIn(max = 320.dp)) {
                        AgentText(row.optString("text"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                    // The pictures he sent with it (paths on the computer, fetched here once; on mobile data on a tap).
                    RowPictures(row, session)
                    if (his && sendTo != null) com.past9.phoneaos.ui.SendToFooter(item, sendTo, newest = chipRow != null && chipRow == com.past9.phoneaos.remote.SendToChat.key(item))
                }
            }
            "agent" -> Markdown(row.optString("text"), Modifier.fillMaxWidth().padding(end = 12.dp))
            else -> { val helper = com.past9.phoneaos.remote.Give.answerOf(row.optString("meta")); val toHelper = com.past9.phoneaos.remote.Give.replyTo(row.optString("meta"))
            if (helper != null) com.past9.phoneaos.ui.HelperAnswerCard(row.optString("text"), helper)
            else if (toHelper != null) com.past9.phoneaos.ui.ToHelperBubble(row.optString("text"), toHelper.first, toHelper.second)
            else AgentText(row.optString("text"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth()) }
        }
    }
    if (muted) Box(Modifier.alpha(0.62f)) { drawn() } else drawn()
}
