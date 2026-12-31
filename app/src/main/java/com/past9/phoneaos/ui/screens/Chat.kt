package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.ui.AgentText
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.past9.phoneaos.ui.composerImagePaste
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.AgentAvatar
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.MorphIconButton
import com.past9.phoneaos.ui.StatusPill
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

data class ChatActions(
    val onSend: (String) -> Unit = {},
    /** A tap on a card's button: to the agent in the background, no message from the user in the chat. Null: sent like a typed message. */
    val onAct: ((String) -> Unit)? = null,
    /** Swipe-up send: the agent answers with a voice note. */
    val onSendVoice: (String) -> Unit = {},
    val onStop: () -> Unit = {},
    val onAnswer: (Long, String) -> Unit = { _, _ -> },
    val onMenu: () -> Unit = {},
    val onBrowser: () -> Unit = {},
    val onMic: () -> Unit = {},
    val onProfile: () -> Unit = {},
    val onAttach: () -> Unit = {},
    val onAttachDoc: () -> Unit = {},
    val onCamera: (androidx.compose.ui.geometry.Rect) -> Unit = {},
    val onRemoveDoc: (String) -> Unit = {},
    val onRemoveAttachment: (String) -> Unit = {},
    val onModel: () -> Unit = {},
    /** Open a live card (by id) in its sheet. */
    val onCard: (String) -> Unit = {},
    val onCall: (() -> Unit)? = null,
    /** False when this phone can't place a call right now: the button still shows, dimmed, and a tap says why. */
    val callReady: Boolean = true,
    /** Non-null while a reply is being read aloud: tap to stop it. */
    val onStopSpeaking: (() -> Unit)? = null,
    /** Open a report by its local chat row ID in the full-screen reader. */
    val onReport: (Long) -> Unit = {},
    /** Open one of the computer's chats (a project chat an @-mention went to): its id and the project's name. */
    val onOpenChat: (String, String) -> Unit = { _, _ -> },
    /** The message box's Send: its words leave the box only once the send was accepted (ui/Composer.kt). */
    val composerSend: ((String) -> Unit)? = null,
    val composerVoice: ((String) -> Unit)? = null,
    val sending: () -> Boolean = { false },
    /** The send is waiting for the dictation to be written down from the saved audio (ui/Composer.kt). */
    val waiting: () -> Boolean = { false },
    /** The last send that did not get through, shown above the box with Retry beside it (its words are still there). */
    val composerFailed: String? = null,
    val onComposerRetry: (() -> Unit)? = null,
    val onRecordings: (() -> Unit)? = null,
    /** Send and Delete on the recording bar of a voice message (voice/VoiceMessage.kt). */
    val composerVoiceSend: (() -> Unit)? = null,
    val composerVoiceDelete: () -> Unit = {},
    val onPasteImages: ((List<android.net.Uri>, android.os.Bundle?) -> Unit)? = null,
) {
    /** The message box's part: the same [com.past9.phoneaos.ui.ComposerActions] every chat's box takes. */
    fun composer() = com.past9.phoneaos.ui.ComposerActions(onSend = composerSend ?: onSend, onSendVoice = composerVoice ?: onSendVoice, onStop = onStop, onAttach = onAttach, onAttachDoc = onAttachDoc,
        onCamera = onCamera, onMic = onMic, onRemoveAttachment = onRemoveAttachment, onRemoveDoc = onRemoveDoc, onRecordings = onRecordings,
        onVoiceSend = composerVoiceSend, onVoiceDelete = composerVoiceDelete, onPasteImages = onPasteImages)
}

/**
 * The user's message this reply answers, when that isn't obvious: the reply came later, from helpers' results,
 * or the user said something else in between (helpers keep working while they talk).
 */
fun quotedFor(item: ChatItem, items: List<ChatItem>, byId: Map<Long, ChatItem>): ChatItem? {
    val meta = JSONObject(item.meta)
    val qid = meta.optLong("replyTo").takeIf { it > 0 } ?: return null
    // His own reply (11 Dec 2026): it quotes whatever it answers, and the quote is kept on the row, so it still shows
    // after the message it answers has scrolled out of the loaded history.
    if (item.kind == "user") {
        val quoted = byId[qid]
        if (quoted != null && quoted.kind != "user") return quoted
        val stored = meta.optString("quote")
        if (stored.isNotBlank()) return quoted ?: ChatItem(id = qid, kind = "agent", text = stored, createdAt = 0)
        return null
    }
    val q = byId[qid]?.takeIf { it.kind == "user" } ?: return null
    val between = items.filter { it.id > q.id && it.id < item.id }
    val interrupted = meta.optBoolean("late") || meta.has("branch") || between.any { it.kind == "user" }
    // Quote once: the first message of a late answer carries it, the rest of that answer follows it.
    val alreadyQuoted = between.lastOrNull { it.kind == "agent" || it.kind == "report" || it.kind == "user" }
        ?.let { prev -> prev.kind != "user" && JSONObject(prev.meta).optLong("replyTo") == q.id && JSONObject(prev.meta).optBoolean("late") == meta.optBoolean("late") } == true
    return q.takeIf { interrupted && !alreadyQuoted }
}

/** Chat rows after grouping: consecutive activity lines fold into one "steps" row. */
sealed interface Row_ { val key: String
    data class Single(val item: ChatItem) : Row_ { override val key = "i${item.id}" }
    /** A voice call's back-and-forth, folded into one row so the chat stays one readable thread. */
    data class Call(val items: List<ChatItem>) : Row_ { override val key = "c${items.first().id}" }
    data class Steps(val items: List<ChatItem>) : Row_ { override val key = "s${items.first().id}" }
    /** "New messages" divider: sits above the first thing he has not seen. */
    data class NewMarker(val count: Int) : Row_ { override val key = "new" }
    /** Top of a long history that is only partly loaded. */
    data object Earlier : Row_ { override val key = "earlier" }
    /**
     * Background rows (project chats, helpers, routines, desks) left out of the thread, folded into one quiet line
     * ("6 background updates"). [expanded]: opened inline, muted, in the same spot (Ayanda, 5 Dec 2026).
     */
    data class Background(val items: List<ChatItem>, val expanded: Boolean) : Row_ { override val key = "bg${items.first().id}" }
}

/** How much of the history is drawn at once, and how much each "Earlier messages" tap adds. */
const val CHAT_PAGE = 120

/** The id of the first message after [readMark] that did not come from him, or null when nothing is unread. */
fun firstUnread(items: List<ChatItem>, readMark: Long): ChatItem? =
    com.past9.phoneaos.ui.NewBelow.unreadAfter(items, readMark).firstOrNull()

/** Rows with the "new messages" divider put above the row that holds [firstId]. */
fun withMarker(rows: List<Row_>, firstId: Long?, count: Int): List<Row_> {
    if (firstId == null) return rows
    val at = rows.indexOfFirst { r -> when (r) {
        is Row_.Single -> r.item.id >= firstId
        is Row_.Call -> r.items.any { it.id >= firstId }
        is Row_.Steps -> r.items.any { it.id >= firstId }
        else -> false } }
    return if (at < 0) rows else rows.toMutableList().apply { add(at, Row_.NewMarker(count)) }
}

/**
 * [hideHelpers]: a linked computer publishes its own helper cards (remote/LiveCards.kt), so its helper rows stay out of
 * the thread. [background]: the rows the agent's own machinery sent (remote/Background.kt); they are skipped here, in the
 * one place the chat already leaves rows out, and each unbroken run becomes one quiet line. [expanded]: the runs he has
 * opened, by the id of the run's first row.
 */
fun group(items: List<ChatItem>, hideHelpers: Boolean = false, background: Set<Long> = emptySet(), expanded: Set<Long> = emptySet(), working: Boolean = true): List<Row_> {
    val out = mutableListOf<Row_>(); val buf = mutableListOf<ChatItem>(); val call = mutableListOf<ChatItem>(); val bg = mutableListOf<ChatItem>()
    /** Whether the running step buffer is a background routine's work, so a routine's steps never inflate the main agent's count. */
    var bufRoutine: Boolean? = null
    fun flushCall() { if (call.isNotEmpty()) { out += Row_.Call(call.toList()); call.clear() } }
    fun flush() { if (buf.isNotEmpty()) { out += Row_.Steps(buf.toList()); buf.clear() }; bufRoutine = null }
    fun flushBg() { if (bg.isNotEmpty()) { out += Row_.Background(bg.toList(), bg.first().id in expanded); bg.clear() } }
    // A finished helper leaves the chat once the main agent has replied after it (its result lives in that reply).
    // If that reply never came (the turn failed), the helper stays so its result isn't lost.
    val lastAgentAt = items.filter { it.kind == "agent" }.maxOfOrNull { it.createdAt } ?: 0L
    // A helper's own steps, so HelperLive sees the newest sign of life it has (its steps are what move while it works).
    val stepsOf = items.filter { it.kind == "activity" && JSONObject(it.meta).has("helper") }.groupBy { JSONObject(it.meta).optLong("helper") }
    items.forEach {
        val m = JSONObject(it.meta)
        // A background row is not drawn: it folds into one quiet line where it was, and stays in the data either way.
        if (it.id in background) { flush(); flushCall(); bg += it; return@forEach }
        flushBg()
        if ((m.optBoolean("call") || LiveCallParts.isLiveRow(it)) && (it.kind == "user" || it.kind == "agent")) { flush(); call += it; return@forEach }
        flushCall()
        when {
            it.kind == "activity" && m.has("helper") -> {} // shown inside its helper's card
            // Old double-texting rows (before 8 Dec 2026): still in the data, never drawn.
            it.kind == "branch" || (it.kind == "activity" && m.has("branch")) -> {}
            hideHelpers && it.kind == "helper" -> {} // shown as a live card at the foot of the chat
            // A helper only shows while it works: once it's done or stopped it leaves the chat; its result lives in the agent's reply.
            it.kind == "helper" && run {
                // A helper that says working but is not live any more (HelperLive) leaves once the agent has replied
                // after it, exactly like one that finished: no ghost rows in the chat either.
                val st = com.past9.phoneaos.ui.HelperLive.shownState(com.past9.phoneaos.ui.HelperView(it, stepsOf[it.id].orEmpty()))
                st == "stopped" || (st != "working" && lastAgentAt > m.optLong("endedAt", Long.MAX_VALUE))
            } -> {}
            it.kind == "activity" && m.optString("image").isEmpty() && m.optString("file").isEmpty() -> {
                val routine = m.optString("by") == "routine"
                if (buf.isNotEmpty() && bufRoutine != routine) flush()
                bufRoutine = routine
                buf += it
            }
            else -> { flush(); out += Row_.Single(it) }
        }
    }
    flush(); flushCall(); flushBg()
    return transientSteps(out, working)
}

/**
 * The agent's step lines are live only (20 Dec 2026): while its turn runs, ONE line shows the newest step and replaces
 * the one before; once the turn is over no step row is drawn, and history never brings old ones back. Only a run of steps
 * at the very foot of the chat can be the running turn: anything with a message after it is finished.
 */
fun transientSteps(rows: List<Row_>, working: Boolean): List<Row_> {
    val live = if (working) (rows.lastOrNull() as? Row_.Steps)?.let { Row_.Steps(listOf(it.items.last())) } else null
    return rows.filter { it !is Row_.Steps }.let { kept ->
        if (live == null) kept else kept + live
    }
}

/** The chat with a fixed draft: previews and screen tests. */
@Composable
fun ChatScreen(items: List<ChatItem>, status: AgentStatus, agentName: String, userName: String, browserLive: Boolean, draft: String, onDraft: (String) -> Unit, actions: ChatActions,
               openCount: Int = 0, live: com.past9.phoneaos.remote.LiveCardsUi? = null, showBackground: Boolean = false, attachments: List<String> = emptyList(), modelLabel: String = "",
               docs: List<String> = emptyList(), morning: MorningUi? = null, listening: Boolean = false) =
    ChatScreen(items, status, agentName, userName, browserLive, { draft }, onDraft, actions, openCount, attachments, modelLabel, docs, morning, listening = listening, live = live, showBackground = showBackground)

@Composable
fun ChatScreen(
    items: List<ChatItem>,
    status: AgentStatus,
    agentName: String,
    userName: String,
    browserLive: Boolean,
    /** Read inside the message box only: read any higher up, every letter would redraw the whole chat (30 Dec 2026). */
    draft: () -> String,
    onDraft: (String) -> Unit,
    actions: ChatActions,
    openCount: Int = 0,
    attachments: List<String> = emptyList(),
    modelLabel: String = "",
    docs: List<String> = emptyList(),
    morning: MorningUi? = null,
    /** Newest message id he had seen when he last looked at the chat (Long.MAX_VALUE: first run, nothing is unread). */
    readMark: () -> Long = { Long.MAX_VALUE },
    onRead: (Long) -> Unit = {},
    listening: Boolean = false,
    /** A linked computer's helper and project agent cards; null when the phone runs its own agent or the computer has none to give. */
    live: com.past9.phoneaos.remote.LiveCardsUi? = null,
    /** Settings' "Show background agent messages": on, the agent's own helper, project and routine rows stay in the thread, muted. */
    showBackground: Boolean = false,
    /** The rows the thread leaves out, already worked out off the UI thread (data/ChatFeed.kt); null: worked out here. */
    offThread: Set<Long>? = null,
    /** Older rows are on this phone but not in [items]: [onEarlier] brings the next stretch, [onReach] as far as one row. */
    more: Boolean = false,
    onEarlier: () -> Unit = {},
    onReach: (Long) -> Unit = {},
    /** Tests draw the chat without a linked computer. */
    sendToPreview: com.past9.phoneaos.ui.SendToUi? = null,
) {
    val byId = remember(items) { items.associateBy { it.id } }
    // The main chat is him and his main agent (ui/MainThread.kt): everything else stays in the data and out of the thread.
    // Settings' "Show background agent messages" puts it back inline, muted, exactly as the chat drew it before.
    @Suppress("NAME_SHADOWING") val offThread = offThread ?: remember(items) { com.past9.phoneaos.ui.MainThread.hidden(items) }
    val allItems = items
    @Suppress("NAME_SHADOWING") val items = remember(allItems, offThread, showBackground) { if (showBackground || offThread.isEmpty()) allItems else allItems.filter { it.id !in offThread } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Message actions (11 Dec 2026): long press for Copy / Reply / Select text, swipe to reply, Reply from a selection.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val replyTarget by com.past9.phoneaos.ui.ReplyTarget.current.collectAsStateWithLifecycle()
    var actionFor by remember { mutableStateOf<ChatItem?>(null) }
    var selecting by remember { mutableStateOf<Long?>(null) }
    // His message on to another chat, by his tap (ui/SendTo.kt).
    val sendTo = sendToPreview ?: com.past9.phoneaos.ui.rememberSendTo("main", agentName) { c, n -> actions.onOpenChat(c, n) }
    val given = remember(allItems) { allItems.filter { com.past9.phoneaos.remote.Give.givenFrom(it).isNotEmpty() }.groupBy { com.past9.phoneaos.remote.Give.givenFrom(it) } }
    val chipRow = remember(items, status.working) { com.past9.phoneaos.remote.SendToChat.chipRow(items, status.working) }
    val replyTo: (ChatItem, String?) -> Unit = { it, piece ->
        com.past9.phoneaos.ui.ReplyTarget.to(it.id, piece?.takeIf { p -> p.isNotBlank() } ?: it.text, selected = !piece.isNullOrBlank() && piece != it.text, whole = it.text)
        selecting = null
    }
    // The chat opens where he left off: at the first unread message, else at the latest. `baseline` is what he had
    // seen when he came in; it stays put while he reads so the divider does not vanish under his thumb.
    var baseline by remember { mutableLongStateOf(readMark()) }
    // 0: not placed yet, 1: divider decided (rows rebuild), 2: scrolled into place.
    var phase by remember { mutableIntStateOf(0) }
    val positioned = phase == 2
    var markerId by remember { mutableStateOf<Long?>(null) }
    var markerCount by remember { mutableIntStateOf(0) }
    var window by remember { mutableIntStateOf(CHAT_PAGE) }
    // A window onto the history: a very long chat is not all composed at once. The unread divider's message is always inside it.
    val firstShown = remember(items, window, markerId) {
        val byWindow = com.past9.phoneaos.data.ChatFeed.start(items, window)
        val byUnread = markerId?.let { u -> items.indexOfFirst { it.id == u }.let { i -> if (i < 0) byWindow else (i - 8).coerceAtLeast(0) } } ?: byWindow
        minOf(byWindow, byUnread)
    }
    val hideHelpers = live != null
    // Stop ends the main turn AND every helper, so with helpers running it asks first. Read through updated state: the
    // composer's gesture handler can hold on to an older callback. All rows count, also those off the main thread.
    var askStopAll by remember { mutableStateOf(false) }
    val stopActions by rememberUpdatedState(actions)
    val stopItems by rememberUpdatedState(allItems)
    val stopLive by rememberUpdatedState(live)
    // With a linked computer the helper rows are hidden and the live cards are what runs.
    val runningHelpers: () -> Int = {
        stopLive?.cards?.count { it.working && !it.waiting } ?: com.past9.phoneaos.ui.HelperView.from(stopItems).count { it.working }
    }
    // Rows off the main thread are not in `items` at all now, so there is no folded "N background updates" line left to draw
    // (8 Dec 2026: those lines ended up being all he saw). With the setting on they are inline and muted instead.
    val background = if (showBackground) offThread else emptySet()
    /** The runs he opened by tapping their line: the id of each run's first row (the main chat folds none now). */
    var opened by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val rows = remember(items, firstShown, more, markerId, markerCount, hideHelpers, opened, status.working) {
        val g = withMarker(group(items.drop(firstShown), hideHelpers, emptySet(), opened, status.working), markerId, markerCount)
        if (firstShown > 0 || more) listOf<Row_>(Row_.Earlier) + g else g
    }
    /** The thread as it reads: a row off the main thread is in the data, never in a count of what is new for him. */
    val counted = remember(items, background) { if (background.isEmpty()) items else items.filter { it.id !in background } }
    /** Tap a quote: jump to the message it quotes (loading earlier history first if it is not on screen). */
    val nowItems by rememberUpdatedState(items)
    val nowRows by rememberUpdatedState(rows)
    val jumpTo: (Long) -> Unit = { id ->
        if (more && items.none { it.id == id }) onReach(id)
        scope.launch {
            val idx = kotlinx.coroutines.withTimeoutOrNull(3000) { snapshotFlow { nowItems.indexOfFirst { it.id == id } }.first { it >= 0 } } ?: return@launch
            window = maxOf(window, nowItems.size - idx + 20)
            kotlinx.coroutines.withTimeoutOrNull(1500) { snapshotFlow { nowRows.indexOfFirst { it.key == "i$id" } }.first { it >= 0 } }?.let { list.animateScrollToItem(it) }
        }
    }
    val atBottom by remember { derivedStateOf { val li = list.layoutInfo; li.totalItemsCount == 0 || (li.visibleItemsInfo.lastOrNull()?.index ?: -1) >= li.totalItemsCount - 1 } }
    // Following the bottom: true while he is at the end, so new messages scroll into view; false once he scrolls up to read.
    var stick by remember { mutableStateOf(true) }
    // The "On the computer" list folds into a pill above the message box (his choice is kept; see remote/LiveCardsUi.kt).
    val fold = com.past9.phoneaos.remote.rememberAgentsFold()
    val agentsFolded = live != null && fold.folded(live.cards.count { it.working })
    // What was in the chat when he left the bottom: the pill counts the messages that are not in it (ui/NewBelow.kt).
    var seenIds by remember { mutableStateOf<Set<Long>>(items.mapTo(HashSet()) { it.id }) }
    val shownItems by rememberUpdatedState(items)
    val lastItem = items.lastOrNull()
    val lastId = lastItem?.id ?: 0L

    // A card opened from Home: scroll to it once the first open has settled.
    val focusId by ChatFocus.id.collectAsState()
    LaunchedEffect(focusId, phase) { val f = focusId; if (f != null && phase == 2) { ChatFocus.id.value = null; stick = false; jumpTo(f) } }
    // First open (and every return from the background): land on the first unread, else the latest.
    LaunchedEffect(phase, items.isNotEmpty()) {
        if (items.isEmpty()) return@LaunchedEffect
        when (phase) {
            0 -> { val u = firstUnread(counted, baseline); markerId = u?.id; markerCount = if (u == null) 0 else com.past9.phoneaos.ui.NewBelow.unreadAfter(counted, baseline).size; phase = 1 }
            1 -> { val at = rows.indexOfFirst { it is Row_.NewMarker }
                if (at >= 0) { list.scrollToItem(at); stick = false } else { list.scrollToItem(rows.size - 1); stick = true }
                phase = 2 }
        }
    }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.filter { !it }.collect { if (phase == 2) { stick = atBottom; if (atBottom) seenIds = shownItems.mapTo(HashSet()) { it.id } } } }
    // Grow with the conversation, but only while he is following it. A message of his own always brings him back down.
    LaunchedEffect(lastId, lastItem?.meta, lastItem?.text?.length) {
        if (phase != 2 || rows.isEmpty()) return@LaunchedEffect
        if (lastItem?.kind == "user") stick = true
        if (stick) { seenIds = items.mapTo(HashSet()) { it.id }; list.animateScrollToItem(rows.size - 1) }
    }
    // A card arriving or leaving at the foot of the chat stays in view while he follows the end.
    val cardKey = live?.cards?.joinToString { it.row + it.state }.orEmpty()
    LaunchedEffect(cardKey) {
        if (phase != 2 || live == null || live.cards.isEmpty() || !stick || agentsFolded) return@LaunchedEffect
        list.animateScrollToItem(rows.size)
    }
    // Reading the latest counts as having read it; leaving and coming back re-lands him on what is new.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) }
    val latestId by rememberUpdatedState(lastId)
    val latestItems by rememberUpdatedState(items)
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> resumed = true
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> resumed = false
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> { if (stick) onRead(latestId) }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    // Back from the background: if he was following the end, or something new came in, re-land; if he was reading
                    // older messages and nothing new came, leave him exactly where he was.
                    val m = readMark()
                    if (stick || latestItems.any { it.id > m && it.kind != "user" && it.id !in seenIds }) { baseline = m; phase = 0 }
                }
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(resumed, atBottom, lastId, positioned) { if (resumed && positioned && atBottom && lastId > 0) onRead(lastId) }
    val newSince = remember(counted, seenIds) { com.past9.phoneaos.ui.NewBelow.countNewMessages(counted, seenIds) }
    // The newest card he has not answered, and only while nothing was said since: an old question left open used to
    // keep the header on "Waiting for you" all afternoon (7 Dec 2026), even while the agent was working.
    val waitingOnYou = run {
        val card = items.lastOrNull { it.kind == "question" || it.kind == "approval" } ?: return@run false
        if (JSONObject(card.meta).has("answer")) return@run false
        val lastWord = items.lastOrNull { it.kind == "agent" || it.kind == "user" }
        lastWord == null || lastWord.id < card.id
    }

    val rs = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value
    val earlierMore = rs?.earlierMore?.collectAsStateWithLifecycle()?.value == true
    val earlierLoading = rs?.earlierLoading?.collectAsStateWithLifecycle()?.value == true
    // A tap on a generated UI's button (OpenUI @ToAssistant) goes to the agent quietly; a follow-up suggestion is sent like a typed message.
    androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.openui.LocalOpenUiSend provides actions.onSend, com.past9.phoneaos.ui.openui.LocalOpenUiAct provides actions.onAct) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = { ChatTopBar(if (agentName == "Your agent") stringResource(R.string.chat_your_agent) else agentName, status, browserLive, waitingOnYou, openCount, actions, modelLabel) },
        bottomBar = { Box(Modifier.fillMaxWidth().padding(horizontal = com.past9.phoneaos.ui.sidePad(0.dp, com.past9.phoneaos.ui.Readable.CHAT + 32.dp))) { Column {
            // A selection takes the bar: Copy it, or reply quoting it. Otherwise the reply he is writing shows here.
            if (com.past9.phoneaos.ui.SelectionUi.shown) com.past9.phoneaos.ui.SelectionBar(
                onCopy = { com.past9.phoneaos.ui.SelectionUi.onCopy?.invoke() },
                onReply = {
                    // The selection is read the way a person reads it: copy, then look at the clipboard.
                    com.past9.phoneaos.ui.SelectionUi.onCopy?.invoke()
                    val piece = runCatching { clip.getText()?.text }.getOrNull().orEmpty()
                    val target = items.firstOrNull { it.id == selecting }
                    if (target != null) replyTo(target, piece)
                    else { selecting = null; com.past9.phoneaos.ui.SelectionUi.end() }
                },
                onDone = { selecting = null; com.past9.phoneaos.ui.SelectionUi.end() })
            else replyTarget?.let { t -> com.past9.phoneaos.ui.ReplyBar(t, onCancel = { com.past9.phoneaos.ui.ReplyTarget.clear() }) }
            if (live != null && agentsFolded && morning == null) Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
                com.past9.phoneaos.remote.AgentsPill(live, onOpen = {
                    fold.set(true)
                    // Open where he can see it: the list comes back at the foot of the chat.
                    scope.launch { kotlinx.coroutines.delay(120); stick = true; list.animateScrollToItem(rows.size) }
                })
            }
            // Sending while a reply is open: the words go as usual, and the quote is written onto his own row once it lands,
            // so the chat shows what he answered. Nothing about the send itself changes.
            val composerBase = actions.composer()
            val composerNow = composerBase.copy(onStop = { if (runningHelpers() > 0) askStopAll = true else stopActions.onStop() }, onSend = { text ->
                val target = replyTarget
                composerBase.onSend(text)
                if (target != null) {
                    com.past9.phoneaos.ui.ReplyTarget.clear()
                    val dao = rs?.db?.chat() ?: com.past9.phoneaos.App.graph(ctx).db.chat()
                    scope.launch { runCatching { com.past9.phoneaos.ui.ReplyTarget.stamp(dao, target, text) } }
                }
            })
            ChatComposer(draft, onDraft, status.working, composerNow, attachments, docs, listening, actions) } } },
    ) { pad ->
        if (askStopAll) {
            val n = runningHelpers()
            // The turn ended or the helpers finished while he was being asked: the question no longer holds.
            if (n == 0 || !status.working) askStopAll = false
            else com.past9.phoneaos.ui.StopConfirmSheet(
                eyebrow = stringResource(R.string.stop_guard_chat_eyebrow), title = stringResource(R.string.stop_guard_all_title),
                line = pluralStringResource(R.plurals.stop_guard_all_line, n, n), confirm = stringResource(R.string.stop_guard_stop_all),
                cancel = stringResource(R.string.stop_guard_keep_going),
                onConfirm = { if (askStopAll) { askStopAll = false; stopActions.onStop() } }, onDismiss = { askStopAll = false })
        }
        actionFor?.let { item ->
            com.past9.phoneaos.ui.MessageActionSheet(item, canSelect = item.kind == "agent" || item.kind == "report",
                onAction = { id ->
                    val it2 = item
                    actionFor = null
                    when (id) {
                        "reply" -> replyTo(it2, null)
                        "select" -> { selecting = it2.id; com.past9.phoneaos.ui.SelectionUi.end() }
                    }
                }, onDismiss = { actionFor = null }, sendTo = sendTo.takeIf { item.kind == "user" })
        }
        if (items.isEmpty() || morning != null) Welcome(userName, Modifier.padding(pad), actions.onSend, morning, hasChat = items.isNotEmpty())
        else LazyColumn(
            state = list, modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp, com.past9.phoneaos.ui.Readable.CHAT), end = com.past9.phoneaos.ui.sidePad(16.dp, com.past9.phoneaos.ui.Readable.CHAT), top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "answered-for-you") { AnsweredForYou(items, agentName) }
            // The computer is asked for older messages only once this phone's own are all on screen.
            if (earlierMore && !more && firstShown == 0) item(key = "remote-earlier") {
                TextButton(onClick = { rs?.loadEarlier() }, enabled = !earlierLoading, modifier = Modifier.fillMaxWidth()) { Text(if (earlierLoading) stringResource(R.string.chat_loading) else stringResource(R.string.chat_load_earlier)) }
            }
            items(rows, key = { it.key }) { r ->
                when (r) {
                    is Row_.Earlier -> TextButton(onClick = { window += CHAT_PAGE; if (more && window >= items.size) onEarlier() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.chat_earlier_messages)) }
                    is Row_.NewMarker -> NewMarker(r.count)
                    is Row_.Steps -> StepsRow(r.items)
                    is Row_.Call -> CallRow(r.items, if (agentName == "Your agent") stringResource(R.string.chat_your_agent) else agentName)
                    is Row_.Single -> androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.LocalGiven provides given) {
                        ThreadItem(r.item, items, byId, agentName, actions, rs, jumpTo, muted = showBackground && r.item.id in background,
                            onLongPress = { actionFor = it }, onReplyTo = { item -> replyTo(item, null) }, selecting = selecting, sendTo = sendTo, newest = r.item.id == chipRow)
                    }
                    is Row_.Background -> BackgroundRun(r, items, byId, agentName, actions, rs, jumpTo) { id -> opened = if (id in opened) opened - id else opened + id }
                }
            }
            if (live != null && live.cards.isNotEmpty() && !agentsFolded) item(key = "live-cards") { com.past9.phoneaos.remote.LiveCardList(live, onCollapse = { fold.set(false) }) }
            if (status.working && !waitingOnYou) item(key = "working") { WorkingRow(status) }
        }
        // Reading older messages while new ones arrive: say so, and offer the way down.
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.BottomCenter) {
            com.past9.phoneaos.ui.NewBelowPill(!atBottom && items.isNotEmpty() && morning == null, newSince) {
                scope.launch { stick = true; seenIds = items.mapTo(HashSet()) { it.id }; list.animateScrollToItem(rows.size) }
            }
        }
    }
    }
}

/** What a message box sent up and has not seen come back: tells its own older words from a change made outside it. */
internal class OwnEchoes {
    private val sent = ArrayDeque<String>()
    fun sent(text: String) { if (sent.size >= 64) sent.removeFirst(); sent.addLast(text) }
    /** True: [draft] is the box's own words from before its latest ones, which are still on their way. */
    fun isOld(draft: String): Boolean {
        if (sent.isNotEmpty() && sent.last() != draft && draft in sent) return true
        sent.clear()
        return false
    }
}

/** The main chat's message box, in a scope of its own: the only place of the chat that reads the words he is typing. */
@Composable
private fun ChatComposer(draft: () -> String, onDraft: (String) -> Unit, working: Boolean, composer: com.past9.phoneaos.ui.ComposerActions, attachments: List<String>, docs: List<String>, listening: Boolean, actions: ChatActions) {
    MessageComposer(draft(), onDraft, working, composer, attachments, docs, listening, dictationOwner = "main",
        sending = actions.sending(), waiting = actions.waiting(), failed = actions.composerFailed, onRetry = actions.onComposerRetry)
}

/**
 * One row of the thread, drawn the way the chat has always drawn it. A background row is drawn through the very same
 * shapes, muted: opening a folded line shows what the agent's own machinery said, in place (remote/Background.kt).
 */
@Composable
private fun ThreadItem(
    item: ChatItem,
    items: List<ChatItem>,
    byId: Map<Long, ChatItem>,
    agentName: String,
    actions: ChatActions,
    rs: com.past9.phoneaos.remote.RemoteSession?,
    onJump: (Long) -> Unit,
    muted: Boolean = false,
    /** Long press on the row: the slide-up action menu (Copy, Reply, Select). */
    onLongPress: ((ChatItem) -> Unit)? = null,
    /** Swipe right on the row: reply to it. */
    onReplyTo: ((ChatItem) -> Unit)? = null,
    /** The message he is selecting text in, if any. */
    selecting: Long? = null,
    /** Under his message: where it was sent, and the one-tap chip on his newest one. */
    sendTo: com.past9.phoneaos.ui.SendToUi? = null,
    newest: Boolean = false,
) {
    val drawn: @Composable () -> Unit = {
    when (item.kind) {
                "user" -> Column {
                    // A reply he made: what it answers, above his words, exactly where WhatsApp puts it.
                    quotedFor(item, items, byId)?.let { ReplyQuote(it) { onJump(it.id) }; Spacer(Modifier.height(6.dp)) }
                    UserBubble(item)
                    if (sendTo != null && com.past9.phoneaos.remote.SendToChat.isOwn(item)) com.past9.phoneaos.ui.SendToFooter(item, sendTo, newest)
                }
                "agent" -> AgentMessage(item, quotedFor(item, items, byId), onJump, selecting == item.id)
                "report" -> {
                    Column { quotedFor(item, items, byId)?.let { ReplyQuote(it) { onJump(it.id) }; Spacer(Modifier.height(8.dp)) }; ReportCard(item) { actions.onReport(item.id) } } }
                "question" -> when {
                    item.text.startsWith("APPROVAL|") -> ApprovalCard(item, actions.onAnswer, agentName)
                    item.text.startsWith(com.past9.phoneaos.tools.ConnectRequest.PREFIX) -> ConnectCard(item, actions.onAnswer)
                    else -> QuestionCard(item, actions.onAnswer, actions.onBrowser)
                }
                "voice" -> VoiceBubble(item)
                // A call held through the computer: one tidy row (duration, last thing said, tap for the words).
                "call" -> CallLogRow(item, agentName)
                "card" -> { val id = JSONObject(item.meta).optString("card"); com.past9.phoneaos.ui.CardChatRow(LocalCards.current.firstOrNull { it.id == id }, item.text) { actions.onCard(id) } }
                // A video, picture or sound an agent showed on the computer, playing here (0.15.27).
                "media" -> com.past9.phoneaos.ui.MediaChatRow(item, rs)
                // An old double-texting row (before 8 Dec 2026): it loads, and draws nothing.
                "branch" -> {}
                "helper" -> HelperRow(item, items.filter { a -> a.kind == "activity" && JSONObject(a.meta).optLong("helper") == item.id })
                "activity" -> if (JSONObject(item.meta).has("file")) FileCard(item) else ImageActivity(item)
                else -> { val sent = com.past9.phoneaos.remote.Mentions.noticeOf(item.meta)
                    val answer = if (sent == null) com.past9.phoneaos.remote.Mentions.replyOf(item.meta) else null
                    val helper = com.past9.phoneaos.remote.Give.answerOf(item.meta)
                    val toHelper = if (helper == null) com.past9.phoneaos.remote.Give.replyTo(item.meta) else null
                    when {
                        helper != null -> com.past9.phoneaos.ui.HelperAnswerCard(item.text, helper)
                        toHelper != null -> com.past9.phoneaos.ui.ToHelperBubble(item.text, toHelper.first, toHelper.second)
                        sent != null -> MentionSent(sent) { actions.onOpenChat(sent.chat, sent.name) }
                        answer != null -> MentionReplyCard(item, answer) { actions.onOpenChat(answer.chat, answer.name) }
                        else -> Notice(item)
                    } }
    }
    }
    val body: @Composable () -> Unit = { if (muted) Box(Modifier.alpha(0.62f)) { drawn() } else drawn() }
    // A long press opens the message's actions; a swipe to the right starts a reply to it. Both are the app's own:
    // no pop-up, no stock menu (11 Dec 2026).
    val canReply = onReplyTo != null && (item.kind == "user" || item.kind == "agent")
    Box(Modifier.fillMaxWidth()
        .pointerInput(item.id) { if (onLongPress != null) detectTapGestures(onLongPress = { onLongPress(item) }) }) {
        com.past9.phoneaos.ui.SwipeToReply(canReply, { onReplyTo?.invoke(item) }) { body() }
    }
}

/**
 * The rows a folded background run stands for: its quiet line ("6 background updates"), and, tapped, the rows themselves
 * in place, muted, with the same quiet line under them to fold them away again. Nothing else: no badge, no alert colour.
 */
@Composable
private fun BackgroundRun(
    run: Row_.Background,
    items: List<ChatItem>,
    byId: Map<Long, ChatItem>,
    agentName: String,
    actions: ChatActions,
    rs: com.past9.phoneaos.remote.RemoteSession?,
    onJump: (Long) -> Unit,
    onToggle: (Long) -> Unit,
) {
    val first = run.items.first().id
    if (run.expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            run.items.forEach { ThreadItem(it, items, byId, agentName, actions, rs, onJump, muted = true) }
            BackgroundLine(stringResource(R.string.chat_background_hide), Modifier.padding(top = 2.dp)) { onToggle(first) }
        }
    } else {
        BackgroundLine(pluralStringResource(R.plurals.chat_background_updates, run.items.size, run.items.size)) { onToggle(first) }
    }
}

/** The folded line itself: quiet, in the muted tokens, one tap opens or closes what it stands for. */
@Composable
internal fun BackgroundLine(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        text, modifier.fillMaxWidth().clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp).testTag("background-line"),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The line above the first message he has not read yet. */
@Composable
private fun NewMarker(count: Int) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
        Text("  " + (if (count > 1) stringResource(R.string.chat_new_messages_count, count) else stringResource(R.string.chat_new_messages)) + "  ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
    }
}

@Composable
private fun ChatTopBar(agentName: String, status: AgentStatus, browserLive: Boolean, needsYou: Boolean, openCount: Int, actions: ChatActions, modelLabel: String = "") {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = com.past9.phoneaos.ui.sidePad(16.dp, com.past9.phoneaos.ui.Readable.CHAT) - 8.dp, end = com.past9.phoneaos.ui.sidePad(16.dp, com.past9.phoneaos.ui.Readable.CHAT) - 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions.onMenu) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.chat_back_to_home)) }
            Row(Modifier.weight(1f).clip(MaterialTheme.shapes.medium).clickable(onClick = actions.onProfile).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            AgentAvatar(working = status.working, needsYou = needsYou, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(agentName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = when {
                    // What is happening now wins: while a turn runs the header says so, never "Waiting for you".
                    status.working -> status.label + if (status.helpers > 0) " · " + pluralStringResource(R.plurals.chat_helpers_count, status.helpers, status.helpers) else ""
                    needsYou -> stringResource(R.string.chat_waiting_for_you)
                    status.helpers > 0 -> pluralStringResource(R.plurals.chat_helpers_working, status.helpers, status.helpers)
                    else -> stringResource(R.string.chat_ready)
                }
                AnimatedContent(line, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "status") {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (needsYou && !status.working) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            }
            if (modelLabel.isNotBlank()) Surface(onClick = actions.onModel, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(end = 6.dp)) {
                Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(modelLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 110.dp))
                    Icon(Icons.Rounded.ArrowDropDown, stringResource(R.string.chat_switch_model), Modifier.size(20.dp))
                }
            }
            if (actions.onStopSpeaking != null) FilledTonalIconButton(onClick = actions.onStopSpeaking) { Icon(Icons.Rounded.VolumeOff, stringResource(R.string.chat_stop_reading_aloud)) }
            if (actions.onCall != null) IconButton(onClick = actions.onCall) {
                Icon(Icons.Rounded.Call, if (actions.callReady) stringResource(R.string.chat_call_your_agent) else stringResource(R.string.chat_call_needs_setup),
                    tint = if (actions.callReady) LocalContentColor.current else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
            }
            AnimatedVisibility(browserLive, enter = scaleIn(spring(0.6f, 800f)) + fadeIn(), exit = scaleOut() + fadeOut()) {
                FilledTonalIconButton(onClick = actions.onBrowser) { Icon(Icons.Rounded.Language, stringResource(R.string.chat_watch_browser)) }
            }
        }
    }
}

/** What the night shift wrote for this morning. Null fields fall back to the first-day screen. */
data class MorningUi(
    val greeting: String = "", val line: String = "", val body: String = "",
    val ideas: List<Pair<String, String>> = emptyList(),
    /** The agent is still writing today's screen. */
    val preparing: Boolean = false,
    val onBackToChat: () -> Unit = {},
)

private fun ideaIcon(kind: String) = when (kind) {
    "browse" -> Icons.Rounded.TravelExplore; "plan" -> Icons.Rounded.EventNote; "routine" -> Icons.Rounded.Alarm
    "memory" -> Icons.Rounded.Psychology; "task" -> Icons.Rounded.TaskAlt; "mail" -> Icons.Rounded.Mail
    "call" -> Icons.Rounded.Call; else -> Icons.Rounded.Lightbulb
}

@Composable
private fun Welcome(userName: String, modifier: Modifier, onSend: (String) -> Unit, morning: MorningUi?, hasChat: Boolean) {
    val greeting = morning?.greeting?.ifBlank { null } ?: if (userName.isNotBlank()) stringResource(R.string.chat_hi_name, userName) else stringResource(R.string.chat_hi_there)
    val line = morning?.line?.ifBlank { null } ?: stringResource(R.string.chat_welcome_line)
    val body = morning?.body?.ifBlank { null } ?: stringResource(R.string.chat_welcome_body)
    val ideas = morning?.ideas?.takeIf { it.isNotEmpty() }?.map { ideaIcon(it.first) to it.second } ?: listOf(
        Icons.Rounded.TravelExplore to stringResource(R.string.chat_idea_contracts),
        Icons.Rounded.EventNote to stringResource(R.string.chat_idea_week),
        Icons.Rounded.Alarm to stringResource(R.string.chat_idea_news),
        Icons.Rounded.Psychology to stringResource(R.string.chat_idea_flights),
    )
    // Centred like the first-day screen, but it scrolls when the agent writes longer lines.
    BoxWithConstraints(modifier.fillMaxSize()) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = com.past9.phoneaos.ui.sidePad(24.dp, com.past9.phoneaos.ui.Readable.FORM + 48.dp), vertical = 16.dp), verticalArrangement = Arrangement.Center) {
        AgentAvatar(working = morning?.preparing == true, size = 88.dp)
        Spacer(Modifier.height(28.dp))
        Text(greeting, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurface)
        Text(line, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Text(if (morning?.preparing == true) stringResource(R.string.chat_try_thinking) else stringResource(R.string.chat_try), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ideas.forEach { (icon, text) ->
                Surface(onClick = { onSend(text) }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        if (morning != null && hasChat) {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = morning.onBackToChat, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Rounded.History, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.chat_pick_up))
            }
        }
    }
}
}

/** A voice note: play it, or tap "Read it" to scan the words instead. */
@Composable
internal fun VoiceBubble(item: ChatItem) {
    val cs = MaterialTheme.colorScheme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val meta = remember(item.meta) { JSONObject(item.meta) }
    val notes = remember(ctx) { com.past9.phoneaos.App.graph(ctx).voiceNotes }
    val playback = remember(item.id) { notes.get(item.id) }
    val playing = playback.playing
    var playError by remember { mutableStateOf<String?>(null) }
    // A note from the computer is read LIVE from the link (on its way, here, on the computer, failed), never from the
    // row's stored "audio": 29 Oct 2026, on mobile data a note stored "loading" spun forever and could not be tapped.
    val remoteName = meta.optString("remoteNote")
    val rs = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value
    val tick = rs?.noteTick?.collectAsStateWithLifecycle()?.value ?: 0
    val state = if (remoteName.isBlank()) null else remember(item.meta, rs, tick) { com.past9.phoneaos.remote.RemoteRows.noteState(meta, rs?.notes) }
    val path = when (state) {
        is com.past9.phoneaos.remote.RemoteRows.NoteState.Ready -> state.file.path
        null -> meta.optString("path")
        else -> ""
    }
    val hasAudio = remember(path, tick, item.meta) { path.isNotBlank() && java.io.File(path).exists() }
    val loading = state is com.past9.phoneaos.remote.RemoteRows.NoteState.Fetching
    val onComputer = state is com.past9.phoneaos.remote.RemoteRows.NoteState.OnComputer
    val failedWhy = (state as? com.past9.phoneaos.remote.RemoteRows.NoteState.Failed)?.why
    // One tap: get it from the computer (Wi-Fi or mobile data), then it plays by itself the moment it lands.
    var wantPlay by remember { mutableStateOf(false) }
    val canGet = rs != null && (onComputer || failedWhy != null)
    fun play() {
        playError = null
        notes.play(item.id, path) { playError = ctx.getString(R.string.chat_audio_cant_play) }
    }
    DisposableEffect(playback) {
        notes.attach(item.id)
        onDispose { notes.detach(item.id) }
    }
    LaunchedEffect(playback, path, hasAudio) {
        if (hasAudio) runCatching { notes.prepare(item.id, path) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; playError = ctx.getString(R.string.chat_audio_cant_play) }
    }
    LaunchedEffect(hasAudio, wantPlay) { if (hasAudio && wantPlay) { wantPlay = false; play() } }
    LaunchedEffect(failedWhy) { if (failedWhy != null) wantPlay = false }
    val why = playError ?: if (playback.error || playback.focusBlocked) stringResource(R.string.chat_audio_cant_play) else when {
        hasAudio || loading || onComputer -> null
        failedWhy != null -> failedWhy
        state is com.past9.phoneaos.remote.RemoteRows.NoteState.NoAudio -> state.why
        else -> meta.optString("audioError").ifBlank { stringResource(R.string.chat_no_voice_setup) }
    }
    val spinning = !hasAudio && (loading || wantPlay)
    val tappable = hasAudio || canGet
    var showText by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // A live note sounding now (LiveNoteStream): Pause and Play here too (9 Dec 2026).
    val liveNow = com.past9.phoneaos.voice.LiveNoteStream.now.collectAsStateWithLifecycle().value
    val liveHere = remoteName.isNotBlank() && liveNow?.file == remoteName
    Column(Modifier.fillMaxWidth().padding(end = 48.dp)) {
        if (liveHere) Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.primaryContainer) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val paused = liveNow?.paused == true
                MorphIconButton(onClick = { com.past9.phoneaos.voice.LiveNoteStream.toggle() }, size = 48.dp, container = cs.primary) {
                    Icon(if (paused) Icons.Rounded.PlayArrow else androidx.compose.material.icons.Icons.Rounded.Pause,
                        stringResource(if (paused) R.string.note_play else R.string.note_pause), tint = cs.onPrimary)
                }
                Spacer(Modifier.width(10.dp))
                TextButton(onClick = { showText = !showText }) { Text(if (showText) stringResource(R.string.chat_hide) else stringResource(R.string.chat_read_it), color = cs.onPrimaryContainer) }
            }
        }
        else if (hasAudio) VoiceNoteControls(playing, playback.duration, { playback.position }, playback.started, showText,
            onPlay = { if (playing) playback.pause() else play() }, onSeek = playback::seek, onRead = { showText = !showText }, failed = playback.error)
        else Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.primaryContainer) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MorphIconButton(onClick = {
                    if (canGet) { playError = null; wantPlay = true; rs?.getNote(item.id) }
                }, size = 48.dp, container = if (tappable) cs.primary else cs.surfaceContainerHigh, enabled = tappable && !spinning) {
                    if (spinning) LoadingIndicator(Modifier.size(24.dp))
                    else Icon(Icons.Rounded.PlayArrow, if (tappable) stringResource(R.string.note_play) else stringResource(R.string.chat_audio_unavailable), tint = if (tappable) cs.onPrimary else cs.onSurfaceVariant) }
                Spacer(Modifier.width(10.dp))
                if (spinning) Text(stringResource(R.string.chat_getting_audio), style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer)
                else if (onComputer) Text(com.past9.phoneaos.remote.RemoteRows.noteSizeLabel(meta).let { if (it.isBlank()) stringResource(R.string.chat_tap_to_play) else stringResource(R.string.chat_tap_to_play_size, it) }, style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer)
                else Text(stringResource(R.string.chat_audio_unavailable), style = MaterialTheme.typography.labelLarge, color = cs.error)
                Spacer(Modifier.width(10.dp))
                TextButton(onClick = { showText = !showText }) { Text(if (showText) stringResource(R.string.chat_hide) else stringResource(R.string.chat_read_it), color = cs.onPrimaryContainer) }
            }
        }
        if (why != null && !spinning) Row(Modifier.padding(top = 6.dp, start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = cs.error); Spacer(Modifier.width(6.dp))
            Text(why, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
            if (remoteName.isNotBlank() && playError == null && rs != null)
                TextButton(onClick = { wantPlay = true; rs.retryNote(item.id) }) { Text(stringResource(R.string.sub_try_again)) }
        }
        AnimatedVisibility(showText) { Markdown(item.text, Modifier.padding(top = 8.dp, start = 4.dp), style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
internal fun UserBubble(item: ChatItem) {
    val text = item.text
    // Not his: a project, the main agent, a call or a helper wrote it (meta.via, as the computer marks it). It says who,
    // in a neutral bubble, never his own colour (22 Oct 2026: other agents' messages showed as if he sent them).
    val sender = com.past9.phoneaos.remote.Sender.of(item.meta, item.text)
    if (sender != null) {
        AgentSenderCard(sender, com.past9.phoneaos.remote.Sender.body(text))
    }
    val rowMeta = runCatching { JSONObject(item.meta) }.getOrDefault(JSONObject())
    val images = rowMeta.optJSONArray("images")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    if (images.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(start = 64.dp, bottom = 6.dp), contentAlignment = Alignment.CenterEnd) {
        com.past9.phoneaos.ui.ImageStrip(images.map { com.past9.phoneaos.ui.ChatImage(java.io.File(it).toURI().toString(), stringResource(R.string.chat_your_photo)) })
    }
    val files = rowMeta.optJSONArray("files")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    if (files.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 48.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
        files.forEach { f ->
            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Description, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(6.dp))
                    Text(f, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                }
            }
        }
    }
    if (sender != null) return
    // A voice message (voice/VoiceMessage.kt): his recording to play, the words behind "Read it".
    if (com.past9.phoneaos.voice.VoiceMessage.isVoice(item.meta)) {
        VoiceMessageBubble(item)
        TakeMarkRow(item)
        com.past9.phoneaos.remote.OutboxMark(item)
        return
    }
    // Photos or files sent with no words are the whole message: no bubble, and no words put in his mouth.
    if (text.substringBefore("\n\n[Attached document:").substringBefore("\n\n[Shared with you").substringBefore(com.past9.phoneaos.assist.AssistMessage.MARK).isBlank() && (images.isNotEmpty() || files.isNotEmpty())) { com.past9.phoneaos.remote.OutboxMark(item); return }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg, com.past9.phoneaos.ui.theme.Radius.lg, com.past9.phoneaos.ui.theme.Radius.xs, com.past9.phoneaos.ui.theme.Radius.lg), modifier = Modifier.widthIn(max = 320.dp).padding(start = 48.dp).testTag("own-message-bubble")) {
            Text(text.substringBefore("\n\n[Attached document:").substringBefore("\n\n[Shared with you").substringBefore(com.past9.phoneaos.assist.AssistMessage.MARK).ifBlank { stringResource(R.string.chat_heres_a_document) }, Modifier.padding(horizontal = 16.dp, vertical = 11.dp), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
    TakeMarkRow(item)
    // Still in the outbox: Sending, or Not sent with tap-to-retry (remote/Outbox.kt).
    com.past9.phoneaos.remote.OutboxMark(item)
}

/**
 * His voice message (voice/VoiceMessage.kt), on his side in his colour: play it, and "Read it" shows the words written
 * down from it (the caption until the one pass replaces it; the marker under it says while that is still running).
 * The audio is the phone's own copy while it has one (the dictation's tape, or the take still queued), else the
 * computer's (`take-<id>.wav` through voice.noteAudio), fetched when he taps play.
 */
@Composable
internal fun VoiceMessageBubble(item: ChatItem) {
    val cs = MaterialTheme.colorScheme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val take = remember(item.meta) { com.past9.phoneaos.voice.VoiceMessage.takeIdOf(item.meta) }
    val name = remember(item.meta) { com.past9.phoneaos.voice.VoiceMessage.fileNameOf(item.meta) }
    val notes = remember(ctx) { com.past9.phoneaos.App.graph(ctx).voiceNotes }
    val playback = remember(item.id) { notes.get(item.id) }
    val rs = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value
    var path by remember(take, name) { mutableStateOf<String?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var playError by remember { mutableStateOf<String?>(null) }
    var showText by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(take, name) {
        path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.past9.phoneaos.voice.VoiceMessage.localFile(ctx.filesDir, ctx.cacheDir, take, name)?.path
        }
    }
    DisposableEffect(playback) {
        notes.attach(item.id)
        onDispose { notes.detach(item.id) }
    }
    LaunchedEffect(playback, path) {
        val p = path ?: return@LaunchedEffect
        runCatching { notes.prepare(item.id, p) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; playError = ctx.getString(R.string.chat_audio_cant_play) }
    }
    fun play(p: String) { playError = null; notes.play(item.id, p) { playError = ctx.getString(R.string.chat_audio_cant_play) } }
    val onPlay: () -> Unit = {
        val p = path
        when {
            p != null -> if (playback.playing) playback.pause() else play(p)
            rs != null && name != null && !fetching -> {
                fetching = true; playError = null
                scope.launch {
                    val f = rs.fetchVoiceMessage(name)
                    fetching = false
                    if (f != null) { path = f.path; play(f.path) } else playError = ctx.getString(R.string.chat_audio_unavailable)
                }
            }
            else -> playError = ctx.getString(R.string.chat_audio_unavailable)
        }
    }
    val words = item.text.substringBefore("\n\n[Attached document:").trim()
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(Modifier.widthIn(max = 320.dp).padding(start = 48.dp).testTag("own-voice-message"), horizontalAlignment = Alignment.End) {
            VoiceNoteControls(playback.playing, playback.duration, { playback.position }, playback.started, showText,
                onPlay = onPlay, onSeek = playback::seek, onRead = { showText = !showText }, failed = playback.error || (path == null && !fetching))
            val why = playError ?: if (playback.error || playback.focusBlocked) stringResource(R.string.chat_audio_cant_play) else null
            if (why != null) Row(Modifier.padding(top = 6.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = cs.error); Spacer(Modifier.width(6.dp))
                Text(why, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            AnimatedVisibility(showText && words.isNotBlank()) {
                Surface(color = cs.primaryContainer, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg, com.past9.phoneaos.ui.theme.Radius.lg, com.past9.phoneaos.ui.theme.Radius.xs, com.past9.phoneaos.ui.theme.Radius.lg),
                    modifier = Modifier.padding(top = 6.dp)) {
                    AgentText(words, Modifier.padding(horizontal = 16.dp, vertical = 11.dp), style = MaterialTheme.typography.bodyLarge, color = cs.onPrimaryContainer)
                }
            }
        }
    }
}

/** Agent-to-agent messages have their own left-aligned card, distinct from the person's bubble. */
@Composable
internal fun AgentSenderCard(sender: com.past9.phoneaos.remote.Sender, text: String) {
    // Folded by default (27 Nov 2026): the card shows who sent it and the first two lines; a tap opens the whole message.
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(end = 16.dp).testTag("agent-sender-card"),
        color = cs.surfaceContainerLow,
        shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg),
        border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(
            Modifier
                .clickable(onClickLabel = if (open) "Collapse" else "Expand") { open = !open }
                .animateContentSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sender.glyph.isNotBlank()) com.past9.phoneaos.ui.ProjectIconTile(sender.name, sender.glyph, sender.color, "", 22.dp)
                else Icon(senderIcon(sender), null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(sender.line, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(
                    if (open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, null,
                    Modifier.padding(start = 4.dp).size(20.dp).testTag("agent-sender-chevron"), tint = cs.onSurfaceVariant,
                )
            }
            AgentText(
                text, Modifier.testTag("agent-sender-body"), style = MaterialTheme.typography.bodyLarge, color = cs.onSurface,
                maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * A dictated message whose whole take is still being written down says so ("Refining", instant send, 19 Nov 2026) and, when
 * that failed, offers Retry. A small line under the bubble in the app's own tokens; nothing pops up.
 */
@Composable
private fun TakeMarkRow(item: ChatItem) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val flow = remember { com.past9.phoneaos.voice.Takes.of(ctx) }
    val takes by flow.states.collectAsStateWithLifecycle()
    var mark = com.past9.phoneaos.voice.TakeMark.of(item.meta, item.text, takes, System.currentTimeMillis(), item.createdAt)
    // Only a message that is still being refined needs a clock: a marker for a take nobody answers goes away by itself.
    if (mark.kind == com.past9.phoneaos.voice.TakeMark.Kind.REFINING) {
        val now by produceState(System.currentTimeMillis()) { while (true) { kotlinx.coroutines.delay(5_000); value = System.currentTimeMillis() } }
        mark = com.past9.phoneaos.voice.TakeMark.of(item.meta, item.text, takes, now, item.createdAt)
    }
    val scope = rememberCoroutineScope()
    TakeMarkLine(mark.kind) { scope.launch { flow.retry(mark.id) } }
}

/** The marker under a dictated message: "Refining" while its whole take is being written down, "Couldn't refine" with Retry when it failed. */
@Composable
internal fun TakeMarkLine(kind: com.past9.phoneaos.voice.TakeMark.Kind, onRetry: () -> Unit) {
    when (kind) {
        com.past9.phoneaos.voice.TakeMark.Kind.NONE -> {}
        com.past9.phoneaos.voice.TakeMark.Kind.REFINING -> Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 6.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text("Refining", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        com.past9.phoneaos.voice.TakeMark.Kind.FAILED -> Row(Modifier.fillMaxWidth().padding(top = 2.dp, end = 2.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text("Sent as heard", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.heightIn(min = 32.dp)) {
                Text("Retry", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun senderIcon(s: com.past9.phoneaos.remote.Sender): ImageVector = when (s.from) {
    "call" -> Icons.Rounded.Call
    "main" -> Icons.Rounded.Person
    "routine" -> Icons.Rounded.Schedule
    "helper", "worker", "system" -> Icons.Rounded.AutoAwesome
    else -> Icons.Rounded.Folder
}

@Composable
private fun AgentMessage(item: ChatItem, quoted: ChatItem? = null, onQuote: (Long) -> Unit = {}, selecting: Boolean = false) {
    val routine = JSONObject(item.meta).optString("routine")
    Column(Modifier.fillMaxWidth().padding(end = 12.dp, top = 2.dp)) {
        if (quoted != null) { ReplyQuote(quoted) { onQuote(quoted.id) }; Spacer(Modifier.height(8.dp)) }
        if (routine.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                Icon(Icons.Rounded.Schedule, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.chat_routine_eyebrow, routine.uppercase()), style = Eyebrow, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Selecting text is a deliberate step (long press > Select text), so a long press on a message opens the menu
        // instead of starting a selection by accident. While selecting, the app's own bar offers Copy and Reply.
        val body = com.past9.phoneaos.voice.Tts.stripEmoji(item.text)
        if (selecting) com.past9.phoneaos.ui.SelectionBox { Markdown(body) } else Markdown(body)
        // A reply that links a mini-app (agent://miniapp/<id>, from miniapp_open): a card that opens it on this phone.
        com.past9.phoneaos.miniapps.MiniAppRules.linksIn(item.text).forEach { id -> Spacer(Modifier.height(8.dp)); com.past9.phoneaos.miniapps.MiniAppCard(id) }
    }
}

/** What this reply answers, like a quoted message on WhatsApp: a bar in the accent, who said it, and the first lines. */
@Composable
fun ReplyQuote(quoted: ChatItem, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm), color = cs.surfaceContainerLow, modifier = Modifier.widthIn(max = 340.dp)) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(cs.primary))
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.Reply, null, Modifier.size(14.dp), tint = cs.primary); Spacer(Modifier.width(4.dp))
                    Text(com.past9.phoneaos.remote.Sender.of(quoted.meta, quoted.text)?.let { stringResource(R.string.chat_replying_to, it.line.removePrefix("From ")) } ?: stringResource(R.string.chat_replying_to_you), style = MaterialTheme.typography.labelMedium, color = cs.primary)
                }
                AgentText(quoted.text.substringBefore("\n\n[Attached document:").trim().ifBlank { stringResource(R.string.chat_photo_or_document) }, style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A long answer, kept out of the chat: what it is, the takeaway, and one way in. */
@Composable
fun ReportCard(item: ChatItem, onOpen: () -> Unit) {
    val meta = JSONObject(item.meta)
    val cs = MaterialTheme.colorScheme
    val minutes = (meta.optInt("words") / 220).coerceAtLeast(1)
    Surface(onClick = onOpen, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.Article, null, tint = cs.onPrimaryContainer)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.chat_report_eyebrow, minutes), style = Eyebrow, color = cs.primary)
                    Text(meta.optString("title").ifBlank { stringResource(R.string.chat_report) }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (item.text.isNotBlank()) AgentText(item.text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
            Spacer(Modifier.height(14.dp))
            Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.chat_read_the_report)); Spacer(Modifier.width(8.dp)); Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp))
            }
        }
    }
}

fun iconFor(tool: String): ImageVector = when (tool) {
    "browser" -> Icons.Rounded.Language; "memory" -> Icons.Rounded.Psychology; "tasks" -> Icons.Rounded.TaskAlt
    "apps" -> Icons.Rounded.Apps; "routines" -> Icons.Rounded.Schedule; "web" -> Icons.Rounded.Public
    "machine" -> Icons.Rounded.Dns; "files" -> Icons.Rounded.Description; "agent" -> Icons.Rounded.Replay; "cards" -> Icons.Rounded.Dashboard
    else -> Icons.Rounded.Bolt
}

/** A voice call in the chat: one line ("Voice call · 12 messages · last thing said"), tap for the whole conversation. */
@Composable
internal fun CallRow(items: List<ChatItem>, agentName: String, startOpen: Boolean = false) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(startOpen) }
    val live = LiveCallParts.isLive(items)
    val hands = LiveCallParts.handoffs(items)
    val cs = MaterialTheme.colorScheme
    Surface(onClick = { open = !open }, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.md), color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Call, null, Modifier.size(16.dp), tint = cs.onPrimaryContainer)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(LiveCallParts.title(com.past9.phoneaos.voice.CallCore.rowTitle(items.size, items.first().createdAt, items.last().createdAt), live, hands.size), style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                    if (!open) AgentText(LiveCallParts.summary(items.last().text, hands), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) stringResource(R.string.chat_hide_call) else stringResource(R.string.chat_show_call), tint = cs.onSurfaceVariant)
            }
            if (open) Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEach { i ->
                    val h = LiveCallParts.handoffOf(i)
                    if (h != null) HandoffEntry(h.request, h.spoken) else {
                    val me = i.kind == "user"
                    Text(if (me) stringResource(R.string.chat_you) else agentName, style = MaterialTheme.typography.labelMedium, color = if (me) cs.onSurfaceVariant else cs.primary)
                    AgentText(i.text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                    }
                }
            }
        }
    }
}

/** The transparent activity log: what the agent did, folded to one line, tap for every step. */
/**
 * A step's line as the collapsed row says it (7 Dec 2026): "Ran wsl -d Ubuntu -- bash -lc \"ssh ...\"" as the title of
 * a row was a wall of commands where an answer belonged. The whole text is still there when he opens the row.
 */
internal fun stepLabel(text: String, max: Int = 44): String {
    val t = text.trim()
    if (t.length <= max) return t
    return when {
        t.startsWith("Ran ") && (t.contains("bash") || t.contains("powershell") || t.contains("cmd")) -> "Ran a command"
        t.startsWith("Ran ") -> t.take(t.indexOf(' ').let { if (it < 0) t.length else it }).trim() + " a command"
        t.startsWith("Read ") -> "Read a file"
        t.startsWith("Searched ") -> "Searched"
        else -> t.take(max - 1).trimEnd() + "\u2026"
    }
}

@Composable
private fun StepsRow(items: List<ChatItem>) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val last = items.last()
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { open = !open }.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(iconFor(JSONObject(last.meta).optString("tool")), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Spacer(Modifier.width(10.dp))
            AgentText(stepLabel(last.text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (items.size > 1) {
                val routine = items.all { JSONObject(it.meta).optString("by") == "routine" }
                Text(if (routine) pluralStringResource(R.plurals.chat_routine_steps_count, items.size, items.size) else pluralStringResource(R.plurals.chat_steps_count, items.size, items.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp))
            }
            if (items.size > 1) Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) stringResource(R.string.chat_hide_steps) else stringResource(R.string.chat_show_steps), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open && (items.size > 1 || JSONObject(last.meta).has("result")), enter = expandVertically(spring(0.8f, 380f)) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(start = 38.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { a ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(iconFor(JSONObject(a.meta).optString("tool")), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(8.dp))
                        val by = JSONObject(a.meta).optString("by").takeIf { it.isNotBlank() && it != "main" }
                        AgentText((by?.let { "$it: " } ?: "") + a.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // A command on a machine: its last lines of output, terminal style.
                    JSONObject(a.meta).optString("result").takeIf { it.isNotBlank() && JSONObject(a.meta).optString("tool") == "machine" }?.let { out ->
                        Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm), color = com.past9.phoneaos.ui.theme.Media.terminal, modifier = Modifier.fillMaxWidth().padding(start = 22.dp)) {
                            Text(out.trim().lines().takeLast(8).joinToString("\n"), Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = com.past9.phoneaos.ui.theme.Media.onTerminal)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageActivity(item: ChatItem) {
    val path = JSONObject(item.meta).optString("image")
    val picture = com.past9.phoneaos.ui.rememberChatPicture(path, item.meta)
    val bmp = picture.image
    AppCard(padding = PaddingValues(10.dp)) {
        AgentText(item.text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 6.dp, bottom = 8.dp, top = 2.dp))
        if (bmp != null) androidx.compose.foundation.Image(bmp, item.text, Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(MaterialTheme.shapes.medium), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        // On its way: the room it will take, so the chat does not jump when it lands.
        else if (picture.aspect > 0f) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) { Box(Modifier.fillMaxWidth().height(minOf(420.dp, maxWidth / picture.aspect))) }
        else {
            Text(stringResource(R.string.chat_screenshot_gone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(6.dp))
            val rs = com.past9.phoneaos.remote.RemoteHub.session.value
            if (rs != null && rs.metered) TextButton(onClick = { rs.fetchMediaFor(item.id) }) { Text(stringResource(R.string.chat_load_picture)) }
        }
    }
}

/** A helper agent: one calm row in the chat; tap it for the full sheet (brief, live step, steps, result). */
@Composable
private fun HelperRow(item: ChatItem, steps: List<ChatItem>) {
    var open by remember { mutableStateOf(false) }
    val h = com.past9.phoneaos.ui.HelperView(item, steps)
    val onStop = LocalStopHelper.current
    com.past9.phoneaos.ui.HelperCard(h, onClick = { open = true })
    if (open) com.past9.phoneaos.ui.HelperSheet(h, onStop, onDismiss = { open = false })
}

/** The user's cards, so a card in the chat can show its live headline. */
val LocalCards = androidx.compose.runtime.staticCompositionLocalOf<List<com.past9.phoneaos.cards.Card>> { emptyList() }

/** How a helper row reaches the runtime to stop its helper. */
val LocalStopHelper = androidx.compose.runtime.staticCompositionLocalOf<((Long) -> Unit)?> { null }

/** How a helper row he swipes away reaches the runtime: stopped if it runs, and gone from every list. */
val LocalDismissHelper = androidx.compose.runtime.staticCompositionLocalOf<((Long) -> Unit)?> { null }

@Composable
fun QuestionCard(item: ChatItem, onAnswer: (Long, String) -> Unit, onBrowser: () -> Unit) {
    val meta = JSONObject(item.meta); val answer = meta.optString("answer")
    val opts = meta.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
    if (answer.isEmpty()) {
        // Waiting on you: an OpenUI card with one button per answer, and always a No.
        val why = meta.optString("why").takeIf { it.isNotBlank() }?.let { "${meta.optString("whyBy").ifBlank { stringResource(R.string.chat_your_agent) }}: $it" }
        com.past9.phoneaos.ui.openui.AskCard(stringResource(R.string.chat_needs_you_title), why, item.text, opts, { o -> if (o == "Open browser") onBrowser() else onAnswer(item.id, o) })
        return
    }
    AppCard(container = MaterialTheme.colorScheme.surfaceContainerLow) {
        Text(stringResource(R.string.chat_you_answered), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        AgentText(item.text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(14.dp))
        StatusChip(answer)
    }
}

/**
 * A helper's request the main agent passed on: its one line on why the user is needed ("Nova: X wants a code
 * sent to your phone"), so a forwarded card never arrives without a reason.
 */
@Composable
private fun WhyLine(meta: JSONObject, color: androidx.compose.ui.graphics.Color) {
    val why = meta.optString("why").takeIf { it.isNotBlank() } ?: return
    Text("${meta.optString("whyBy").ifBlank { stringResource(R.string.chat_your_agent) }}: $why", style = MaterialTheme.typography.bodyMedium, color = color.copy(alpha = 0.85f))
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun StatusChip(text: String) {
    val no = text == com.past9.phoneaos.agent.AskOptions.NO
    val tint = if (no) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (no) Icons.Rounded.Close else Icons.Rounded.Check, null, Modifier.size(18.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint)
    }
}

/**
 * The agent needs an app connected: the app's logo and name, why, and Connect / Decline.
 * Connect opens the app's sign-in; the agent waits and carries on once it's connected.
 */
@Composable
fun ConnectCard(item: ChatItem, onAnswer: (Long, String) -> Unit) {
    val req = com.past9.phoneaos.tools.ConnectRequest.parse(item.text) ?: return
    val answer = JSONObject(item.meta).optString("answer")
    val cs = MaterialTheme.colorScheme
    if (answer.isNotEmpty()) {
        // Settled: a quiet one-liner so the chat isn't full of old cards.
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            AppLogo(req.name, req.logo, 32.dp)
            Spacer(Modifier.width(12.dp))
            Text(req.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            val ok = answer == "Connect"
            StatusPill(if (ok) stringResource(R.string.chat_opened_sign_in) else if (answer == "Decline") stringResource(R.string.chat_declined) else stringResource(R.string.chat_answered), if (ok) cs.secondaryContainer else cs.surfaceContainerHigh, if (ok) cs.onSecondaryContainer else cs.onSurfaceVariant)
        }
        return
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppLogo(req.name, req.logo, 56.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.chat_connect_an_app), style = Eyebrow, color = cs.primary)
                    Spacer(Modifier.height(2.dp))
                    Text(req.name, style = MaterialTheme.typography.headlineSmall, color = cs.onSurface, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(14.dp))
            WhyLine(JSONObject(item.meta), cs.onSurfaceVariant)
            val why = req.reason.removePrefix("so I can ").removePrefix("So I can ").trim().trimEnd('.', '?')
            Text(if (why.isNotBlank()) stringResource(R.string.chat_connect_why, why) else stringResource(R.string.chat_connect_needs, req.name), style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Lock, null, Modifier.size(16.dp).padding(top = 2.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_connect_privacy, req.name), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { onAnswer(item.id, "Decline") }, modifier = Modifier.weight(1f).heightIn(min = 52.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.chat_decline)) }
                Button(onClick = { onAnswer(item.id, "Connect") }, modifier = Modifier.weight(1.4f).heightIn(min = 52.dp), shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.Link, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.chat_connect))
                }
            }
        }
    }
}


/** App-action JSON as label/value pairs a person can read: "to" -> "To", nested tool calls become headed groups. "#" marks a heading. */
@Composable
fun readableFields(o: JSONObject): List<Pair<String, String>> {
    val none = stringResource(R.string.chat_field_none); val yes = stringResource(R.string.chat_field_yes); val no = stringResource(R.string.chat_field_no)
    val actionWord = stringResource(R.string.chat_field_action); val accountWord = stringResource(R.string.chat_field_account)
    fun label(k: String) = k.replace('_', ' ').replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().replaceFirstChar { it.uppercase() }
    fun value(v: Any?): String = when (v) {
        null, JSONObject.NULL -> none
        is org.json.JSONArray -> (0 until v.length()).joinToString(", ") { value(v.opt(it)) }
        is JSONObject -> v.keys().asSequence().joinToString(" · ") { "${label(it)}: ${value(v.opt(it))}" }
        is Boolean -> if (v) yes else no
        else -> v.toString()
    }
    val out = mutableListOf<Pair<String, String>>()
    val tools = o.optJSONArray("tools")
    if (tools != null) {
        for (i in 0 until tools.length()) {
            val t = tools.optJSONObject(i) ?: continue
            out += ("#" + label(t.optString("tool_slug").substringAfter('_')).ifBlank { actionWord } + (t.optString("tool_slug").substringBefore('_').takeIf { it.isNotBlank() }?.let { " · ${label(it)}" } ?: "")) to ""
            t.optString("account").takeIf { it.isNotBlank() }?.let { out += accountWord to it }
            t.optJSONObject("arguments")?.let { a -> a.keys().forEach { k -> out += label(k) to value(a.opt(k)) } }
        }
        return out
    }
    o.keys().forEach { k -> if (k != "thought") out += label(k) to value(o.opt(k)) }
    return out
}

/** A file the agent handed over (e.g. from one of your machines): what it is, and Open or Save it to Downloads. */
@Composable
private fun FileCard(item: ChatItem) {
    val meta = JSONObject(item.meta)
    val file = java.io.File(meta.optString("file"))
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cs = MaterialTheme.colorScheme
    var saved by remember { mutableStateOf<String?>(null) }
    val savedMsg = stringResource(R.string.chat_saved_to_downloads)
    val ext = file.extension.lowercase()
    val icon = when (ext) {
        "pdf" -> Icons.Rounded.PictureAsPdf; "png", "jpg", "jpeg", "webp", "gif" -> Icons.Rounded.Image; "mp4", "mov", "mkv" -> Icons.Rounded.Movie
        "mp3", "wav", "m4a" -> Icons.Rounded.AudioFile; "zip", "tar", "gz", "7z" -> Icons.Rounded.FolderZip; "apk" -> Icons.Rounded.Android
        else -> Icons.Rounded.Description
    }
    val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm)).background(cs.primaryContainer), contentAlignment = Alignment.Center) { Icon(icon, null, tint = cs.onPrimaryContainer) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(humanSize(file.length()), meta.optString("from").takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_file_from, it) }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
            if (!file.exists()) { Text(stringResource(R.string.chat_file_gone), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp)); return@Column }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = {
                    saved = runCatching { saveToDownloads(ctx, file, mime) }.fold({ savedMsg }, { ctx.getString(R.string.chat_couldnt_save, it.message) })
                }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                    Icon(if (saved == savedMsg) Icons.Rounded.Check else Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (saved == savedMsg) stringResource(R.string.chat_saved) else stringResource(R.string.chat_save))
                }
                Button(onClick = {
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                        ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime)
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), file.name).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { saved = ctx.getString(R.string.chat_no_app_opens, ext) }
                }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                    Icon(com.past9.phoneaos.ui.OpenInNewIcon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.chat_open))
                }
            }
            saved?.takeIf { it != savedMsg }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(top = 8.dp)) }
        }
    }
}

private fun humanSize(b: Long) = when { b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0); b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0); b >= 1024 -> "${b / 1024} KB"; else -> "$b B" }

private fun saveToDownloads(ctx: android.content.Context, file: java.io.File, mime: String) {
    val values = android.content.ContentValues().apply {
        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, file.name); put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
    }
    val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no Downloads folder")
    ctx.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
}

@Composable
fun HoldToApprove(onDone: () -> Unit) {
    var holding by remember { mutableStateOf(false) }
    val p by animateFloatAsState(if (holding) 1f else 0f, if (holding) tween(900) else spring(1f, 1600f), label = "hold")
    LaunchedEffect(holding) { if (holding) { delay(900); if (holding) { holding = false; onDone() } } }
    val fill = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f)
    val approveLabel = stringResource(R.string.chat_approve)
    Surface(
        color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(50),
        // A screen reader or a switch cannot press and hold: for them it is a button that approves (audit C-12).
        modifier = Modifier.fillMaxWidth().height(56.dp).graphicsLayer { val s = 1f - 0.03f * p; scaleX = s; scaleY = s }
            .semantics(mergeDescendants = true) { role = androidx.compose.ui.semantics.Role.Button; onClick(approveLabel) { onDone(); true } }
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); holding = true; waitForUpOrCancellation(); holding = false } },
    ) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(fill, size = size.copy(width = size.width * p)) }, contentAlignment = Alignment.Center) {
            Text(if (holding) stringResource(R.string.chat_keep_holding) else stringResource(R.string.chat_hold_to_approve), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

@Composable
private fun Notice(item: ChatItem) {
    val err = JSONObject(item.meta).optBoolean("error")
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (err) { Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(6.dp)) }
        AgentText(item.text, style = MaterialTheme.typography.bodySmall, color = if (err) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Sent to Acme": an @-mention went to that project's chat on the computer; a tap opens it. */
@Composable
fun MentionSent(sent: com.past9.phoneaos.remote.MentionNotice, onOpen: () -> Unit) {
    val project = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value?.mentions?.collectAsStateWithLifecycle()?.value?.firstOrNull { it.id == sent.project }
    val sentTo = if (sent.fresh) stringResource(R.string.chat_sent_to_new, sent.name) else stringResource(R.string.share_sent_to, sent.name)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(onClick = onOpen, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.heightIn(min = 40.dp)) {
            Row(Modifier.padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (project != null) com.past9.phoneaos.ui.ProjectIconTile(project.name, project.glyph, project.color, project.image, 24.dp)
                else Icon(Icons.Rounded.ChatBubble, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(buildString { append(sentTo); if (sent.said.isNotBlank()) { append(": "); append(sent.said) } }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_open_chat), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/**
 * A project's answer to what he sent it with '@' (the computer copies it here when that chat has answered): the
 * project's tile and colour, the answer, a way into the chat, and a reply that goes back to that same project chat
 * (its answer comes back here as another card).
 */
@Composable
fun MentionReplyCard(item: ChatItem, reply: com.past9.phoneaos.remote.MentionReply, onOpen: () -> Unit) {
    val session = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value
    val image = session?.mentions?.collectAsStateWithLifecycle()?.value?.firstOrNull { it.id == reply.project }?.image.orEmpty()
    val (toneBg, toneFg) = profileTones(reply.color)
    // Kept outside the list item (ReplyDrafts): scrolling, the keyboard or the picker must not lose the reply.
    val drafts = com.past9.phoneaos.ui.ReplyDrafts
    val draftKey = item.id.toString()
    val replying = drafts.isOpen(draftKey)
    val box = drafts.box(draftKey)
    val tools = com.past9.phoneaos.ui.LocalComposerTools.current
    var problem by remember(item.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val long = item.text.length > 600 && !com.past9.phoneaos.ui.VaultRef.contains(item.text)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.past9.phoneaos.ui.ProjectIconTile(reply.name, reply.glyph, reply.color, image, 28.dp)
                Spacer(Modifier.width(10.dp))
                Surface(shape = RoundedCornerShape(50), color = toneBg, modifier = Modifier.weight(1f, fill = false)) {
                    Text(reply.name, style = MaterialTheme.typography.labelLarge, color = toneFg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.chat_replied), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Markdown(if (long) item.text.take(600).trimEnd() + "…" else item.text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onOpen, modifier = Modifier.heightIn(min = 44.dp)) { Text(stringResource(R.string.chat_open_named_chat, reply.name), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(onClick = { drafts.setOpen(draftKey, !replying) }, modifier = Modifier.heightIn(min = 44.dp)) { Text(stringResource(R.string.chat_reply)) }
            }
            if (replying) {
                Spacer(Modifier.height(6.dp))
                // The same message box as every chat: photos, documents, camera, mic.
                val acts = com.past9.phoneaos.ui.composerActionsFor(box, tools, working = false, scope = com.past9.phoneaos.App.graph(androidx.compose.ui.platform.LocalContext.current).scope, send = { text, pics, files ->
                    val s = session ?: throw java.io.IOException(ctx.getString(R.string.chat_not_linked))
                    problem = ""
                    s.replyTo(reply.chat, text, pics, files)
                    drafts.sent(draftKey)
                }, onFailed = { problem = ctx.getString(R.string.chat_send_failed, it) })
                MessageComposer(box.draft, { box.draft = it }, false, acts, box.attachments, box.docs.keys.toList(), tools?.listening(box) == true,
                    placeholder = stringResource(R.string.chat_reply_to, reply.name), inset = false, dictationOwner = box, sending = box.sending, waiting = box.finishing,
                    failed = box.failed, onRetry = box.retry)
            }
            if (problem.isNotEmpty()) Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** The invisible mark the message box keeps right after a project chip (Backspace on it takes the chip away). */
internal const val CHIP_MARK = "\u200B"

/** The field with the chip's mark first, and the caret and the keyboard's word kept after it. */
internal fun afterMark(v: androidx.compose.ui.text.input.TextFieldValue): androidx.compose.ui.text.input.TextFieldValue {
    if (!v.text.startsWith(CHIP_MARK)) { val t = CHIP_MARK + v.text.replace(CHIP_MARK, ""); return androidx.compose.ui.text.input.TextFieldValue(t, androidx.compose.ui.text.TextRange(t.length)) }
    fun c(r: androidx.compose.ui.text.TextRange) = androidx.compose.ui.text.TextRange(r.start.coerceAtLeast(1), r.end.coerceAtLeast(1))
    if (v.selection.min >= 1 && (v.composition?.min ?: 1) >= 1) return v
    return v.copy(selection = c(v.selection), composition = v.composition?.let { c(it) })
}

/** The project a message goes to, in front of the words: its tile, name and colour; the x takes it away. */
@Composable
fun MentionChip(p: com.past9.phoneaos.remote.MentionProject, onRemove: () -> Unit) {
    // The app's own tones for that colour (container and on-container, tuned for light and dark), as a profile tag.
    val (bg, fg) = profileTones(p.color)
    val goesTo = stringResource(R.string.chat_goes_to, p.name); val dontSend = stringResource(R.string.chat_dont_send_to, p.name)
    Surface(shape = RoundedCornerShape(50), color = bg,
        modifier = Modifier.height(32.dp).widthIn(max = 200.dp).semantics { contentDescription = goesTo }) {
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            com.past9.phoneaos.ui.ProjectIconTile(p.name, p.glyph, p.color, p.image, 24.dp)
            Spacer(Modifier.width(8.dp))
            Text(p.name, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(onClickLabel = dontSend, onClick = onRemove), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, dontSend, Modifier.size(18.dp), tint = fg)
            }
        }
    }
}

/** The '@' list above the message box: the computer's projects that fit what he typed. */
@Composable
private fun MentionList(items: List<com.past9.phoneaos.remote.MentionProject>, onPick: (com.past9.phoneaos.remote.MentionProject) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
        Column(Modifier.padding(vertical = 8.dp).heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.chat_send_to_project), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 6.dp))
            items.forEach { p ->
                // Picked the moment the finger goes down: a pick on release was lost on his phone (29 Oct 2026), and
                // the message box keeps its focus and keyboard.
                Surface(color = androidx.compose.ui.graphics.Color.Transparent, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                    .semantics { role = androidx.compose.ui.semantics.Role.Button; onClick(label = "Send to ${p.name}") { onPick(p); true } }
                    .pointerInput(p.id) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume(); onPick(p) } }) {
                    Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        com.past9.phoneaos.ui.ProjectIconTile(p.name, p.glyph, p.color, p.image, 36.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (p.aliases.isNotEmpty()) Text(p.aliases.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkingRow(status: AgentStatus) {
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(32.dp))
        Spacer(Modifier.width(8.dp))
        Text(status.label.ifBlank { stringResource(R.string.chat_working) } + "…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * THE message box: the main chat's, and every project or helper chat's on the phone (29 Oct 2026: one component, not a
 * copy). Attach a photo or a document, the camera, the mic, '@' a project, send (swipe up for a voice reply where the
 * chat has one). Each chat passes its own words, pictures and documents, so nothing leaks between chats.
 */
@Composable
fun MessageComposer(draft: String, onDraft: (String) -> Unit, working: Boolean, actions: com.past9.phoneaos.ui.ComposerActions, attachments: List<String>, docs: List<String> = emptyList(),
                    listening: Boolean = false, placeholder: String? = null, inset: Boolean = true, dictationOwner: Any? = null, sending: Boolean = false, waiting: Boolean = false,
                    failed: String? = null, onRetry: (() -> Unit)? = null) {
    var attachMenu by remember { mutableStateOf(false) }
    var attachBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    if (attachMenu) com.past9.phoneaos.ui.ChoiceSheet(Icons.Rounded.AttachFile, stringResource(R.string.chat_attach_title), stringResource(R.string.chat_attach_sub), listOfNotNull(
        com.past9.phoneaos.ui.SheetChoice("photo", stringResource(R.string.chat_attach_photo), stringResource(R.string.chat_attach_photo_sub), Icons.Rounded.Image),
        com.past9.phoneaos.ui.SheetChoice("camera", stringResource(R.string.chat_take_photo), stringResource(R.string.chat_attach_camera_sub), Icons.Rounded.PhotoCamera),
        com.past9.phoneaos.ui.SheetChoice("doc", stringResource(R.string.chat_attach_document), stringResource(R.string.chat_attach_document_sub), Icons.Rounded.Description),
        actions.onRecordings?.let { com.past9.phoneaos.ui.SheetChoice("rec", stringResource(R.string.chat_recordings), stringResource(R.string.chat_recordings_sub), Icons.Rounded.Mic) }),
        onPick = { c -> attachMenu = false; when (c.id) { "photo" -> actions.onAttach(); "camera" -> actions.onCamera(attachBounds); "doc" -> actions.onAttachDoc(); else -> actions.onRecordings?.invoke() } }, onDismiss = { attachMenu = false })
    // The box keeps its caret here, so the '@' word at the caret can be found and replaced (an outside change to the
    // draft, a dictation or a send, puts the caret at the end).
    // '@' offers the computer's projects (remote/Mentions.kt); only while linked to a computer, which routes the message.
    val session = com.past9.phoneaos.remote.RemoteHub.session.collectAsStateWithLifecycle().value
    val known = session?.mentions?.collectAsStateWithLifecycle()?.value.orEmpty()
    val M = com.past9.phoneaos.remote.Mentions
    // The draft stays '@Name words' (what the computer routes); the box shows the project as a chip in front of the
    // words. The field then starts with one invisible mark: Backspace right after the chip deletes it, and the chip goes.
    val chip = if (session == null) null else M.chipOf(draft, known)
    val words = chip?.second ?: draft
    val lead = if (chip != null) CHIP_MARK else ""
    val fieldText = lead + words
    val field = remember { TextFieldState(fieldText, TextRange(fieldText.length)) }
    val syncedText = remember { mutableStateOf(fieldText) }
    // What the box itself sent up and has not seen come back yet. On a busy phone a letter's own echo can arrive after the
    // next letter was typed; taken for a change from outside, it put the older words back and swallowed the new letter.
    val echoes = remember { OwnEchoes() }
    fun sendUp(text: String) { echoes.sent(text); onDraft(text) }
    fun setField(value: TextFieldValue) {
        syncedText.value = value.text
        if (field.text.toString() == value.text && field.selection == value.selection) return
        field.edit {
            if (asCharSequence().toString() != value.text) replace(0, length, value.text)
            selection = value.selection
        }
    }
    LaunchedEffect(fieldText, draft) {
        if (echoes.isOld(draft)) return@LaunchedEffect
        if (syncedText.value != fieldText) setField(TextFieldValue(fieldText, TextRange(fieldText.length)))
    }
    val caretInWords = (field.selection.start - lead.length).coerceIn(0, words.length)
    val typing = if (session == null) null else M.atCaret(words, caretInWords)
    var dismissedAt by remember { mutableIntStateOf(-1) }
    LaunchedEffect(typing != null, session) { if (typing != null) session?.refreshMentions() }
    val picks = if (typing == null || typing.first == dismissedAt || M.done(typing.second, known)) emptyList() else M.rank(typing.second, known)
    if (picks.isNotEmpty()) androidx.activity.compose.BackHandler { dismissedAt = typing?.first ?: -1 }
    val setChip: (com.past9.phoneaos.remote.Mentions.Chip) -> Unit = { c ->
        setField(TextFieldValue(CHIP_MARK + c.rest, TextRange(1 + c.caret)))
        sendUp(M.withChip(c.project, c.rest))
    }
    val onField: (androidx.compose.ui.text.input.TextFieldValue) -> Unit = { v ->
        if (chip != null && !v.text.contains(CHIP_MARK)) {
            // Backspace right after the chip: the whole chip goes in one press, the words stay.
            sendUp(v.text)
            android.util.Log.i("Mentions", "chip removed")
        } else {
            val raw = v.text.replace(CHIP_MARK, "")
            val at = (v.selection.start - (if (chip != null) 1 else 0)).coerceIn(0, raw.length)
            val made = if (session == null) null else M.chipFromTyping(raw, at, known)
            if (made != null) {
                setChip(made)
                android.util.Log.i("Mentions", "chip from typing: ${made.project.name}")
            } else {
                // Nothing goes in front of the mark: the caret stays after it.
                if (chip != null) setField(afterMark(v))
                val next = if (chip != null) M.withChip(chip.first, raw) else raw
                sendUp(next)
            }
            if (dismissedAt >= 0 && M.atCaret(raw, at)?.first != dismissedAt) dismissedAt = -1
        }
    }
    val currentOnField by rememberUpdatedState(onField)
    LaunchedEffect(field) {
        snapshotFlow { TextFieldValue(field.text.toString(), field.selection, field.composition) }
            .collect { value ->
                if (value.text != syncedText.value) {
                    syncedText.value = value.text
                    currentOnField(value)
                } else if (value.text.startsWith(CHIP_MARK)) {
                    setField(afterMark(value))
                }
            }
    }
    // inset: the box sits at the bottom of a screen (system bars and keyboard); false inside a card.
    Surface(color = if (inset) MaterialTheme.colorScheme.surface else androidx.compose.ui.graphics.Color.Transparent) {
      Column(if (inset) Modifier.navigationBarsPadding().imePadding() else Modifier) {
        if (picks.isNotEmpty()) MentionList(picks) { p ->
            setChip(M.chipFromPick(words, caretInWords, p))
            android.util.Log.i("Mentions", "picked ${p.name}")
        }
        // A send that did not get through: said plainly, with the words still in the box and one tap to try again.
        if (!failed.isNullOrBlank()) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg),
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(failed, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                if (onRetry != null) TextButton(onClick = onRetry) { Text(stringResource(R.string.ui_retry), style = MaterialTheme.typography.labelLarge) }
            }
        }
        if (docs.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            docs.forEach { name ->
                InputChip(selected = false, onClick = { actions.onRemoveDoc(name) }, label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) },
                    leadingIcon = { Icon(Icons.Rounded.Description, null, Modifier.size(18.dp)) }, trailingIcon = { Icon(Icons.Rounded.Close, stringResource(R.string.chat_remove), Modifier.size(16.dp)) }, shape = RoundedCornerShape(50))
            }
        }
        // The photos to send (camera, gallery), each with an X; a send that failed shows on them with a tap to try again.
        com.past9.phoneaos.ui.ComposerPhotos(attachments, actions.onRemoveAttachment, failed = !failed.isNullOrBlank(), onRetry = onRetry)
        // A voice message being recorded into this box (voice/VoiceMessage.kt): the recording bar stands in for the box.
        val voiceRec = com.past9.phoneaos.voice.VoiceMessage.rec.collectAsStateWithLifecycle().value
        val recordingHere = dictationOwner != null && voiceRec != null && voiceRec.owner == dictationOwner && actions.onVoiceSend != null
        if (recordingHere && voiceRec != null) com.past9.phoneaos.ui.VoiceRecordBar(voiceRec.startedAt, onDelete = actions.onVoiceDelete, onSend = { actions.onVoiceSend?.invoke() })
        else {
        // While he dictates into this box: listening, reconnecting, paused, writing down the rest, or Retry.
        com.past9.phoneaos.ui.DictationStatus(dictationOwner)
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
            Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 4.dp)) {
                    IconButton(onClick = { attachMenu = true }, modifier = Modifier.onGloballyPositioned { attachBounds = it.boundsInRoot() }) { Icon(Icons.Rounded.AttachFile, stringResource(R.string.chat_attach), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    var camBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
                    IconButton(onClick = { actions.onCamera(camBounds) }, modifier = Modifier.onGloballyPositioned { camBounds = it.boundsInRoot() }) { Icon(Icons.Rounded.PhotoCamera, stringResource(R.string.chat_take_photo), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    // The chip sits on its own line above the words, so the words keep the full width of the box.
                    Column(Modifier.weight(1f).padding(vertical = if (chip != null) 8.dp else 16.dp)) {
                        if (chip != null) {
                            MentionChip(chip.first) { sendUp(words); setField(TextFieldValue(words, TextRange(words.length))) }
                            Spacer(Modifier.height(6.dp))
                        }
                        Box(Modifier.fillMaxWidth()) {
                            // Inside the field, so a tap on any line of a hint that wraps (large text) opens the keyboard.
                            val hint: @Composable () -> Unit = { if (draft.isEmpty()) Text(placeholder ?: if (session != null) stringResource(R.string.chat_ask_or_mention) else stringResource(R.string.chat_ask_for_anything), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            // While the mic is on, what is in the box is only the live caption: faint and slanted until the whole take replaces it.
                            BasicTextField(field, textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (listening) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface, fontStyle = if (listening) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                                decorator = { inner -> Box(Modifier.fillMaxWidth()) { hint(); inner() } },
                                modifier = Modifier.fillMaxWidth().composerImagePaste(actions.onPasteImages))
                        }
                    }
                    IconButton(onClick = actions.onMic) { Icon(if (listening) Icons.Rounded.Stop else Icons.Rounded.Mic, if (listening) stringResource(R.string.chat_stop_listening) else stringResource(R.string.chat_speak), tint = if (listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            Spacer(Modifier.width(8.dp))
            // The words stay in the box until the send is accepted; the caller empties it then (ui/Composer.kt).
            // His message going out is never a reason he cannot send the next one: only the Send button's own progress moves.
            val canSend = draft.isNotBlank() || attachments.isNotEmpty() || docs.isNotEmpty()
            // Swipe up on Send = "answer me with a voice note" (for walking). A tap sends as usual.
            var lift by remember { mutableFloatStateOf(0f) }
            val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
            val density = androidx.compose.ui.platform.LocalDensity.current
            val threshold = with(density) { 56.dp.toPx() }
            val voiceMode = canSend && lift > threshold && actions.onSendVoice != null
            LaunchedEffect(voiceMode) { if (voiceMode) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
            // The button never moves (moving it clipped it against the composer); it grows a little and
            // turns into headphones once the swipe is far enough.
            Box(Modifier.graphicsLayer { val sc = 1f + 0.12f * (lift / threshold).coerceIn(0f, 1f); scaleX = sc; scaleY = sc }
                .pointerInput(canSend, working, draft) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var dy = 0f; lift = 0f
                        try {
                            while (true) {
                                val e = awaitPointerEvent()
                                val c = e.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                dy = down.position.y - c.position.y; lift = dy.coerceAtLeast(0f)
                                if (dy > 8f) c.consume()
                            }
                        } finally { lift = 0f }
                        val wasVoice = canSend && dy > threshold && actions.onSendVoice != null
                        when {
                            wasVoice -> (actions.onSendVoice ?: actions.onSend)(draft)
                            dy < 24f && working && !canSend && !sending -> actions.onStop()
                            dy < 24f && canSend -> actions.onSend(draft)
                        }
                    }
                }) {
                val bg = if (voiceMode) MaterialTheme.colorScheme.tertiary else if (canSend || working || sending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh
                val tint = if (voiceMode) MaterialTheme.colorScheme.onTertiary else if (canSend || working || sending) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                Box(Modifier.size(56.dp).clip(if (working && !canSend && sending.not()) RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.sm) else CircleShape).background(bg), contentAlignment = Alignment.Center) {
                    when {
                        voiceMode -> Icon(Icons.Rounded.Headphones, stringResource(R.string.chat_send_voice), tint = tint)
                        // Words in the box: Send, always, even while the agent is busy or another message is on its way.
                        // His words are being written down from the whole recording: the message goes the moment they are.
                        waiting -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), color = tint, strokeWidth = 2.dp)
                        canSend -> Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.chat_send), tint = tint)
                        // Nothing to send: a send still on its way shows here, and Stop while the agent works.
                        sending -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), color = tint, strokeWidth = 2.dp)
                        working -> Icon(Icons.Rounded.Stop, stringResource(R.string.chat_stop), tint = tint)
                        else -> Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.chat_send), tint = tint)
                    }
                }
            }
        }
        }
      }
    }
}
