package com.past9.phoneaos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatDao
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.theme.Radius
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * What he is answering while he types, and the meta his sent message carries so the quote stays on it afterwards.
 * One at a time; cleared on send or when he takes it away.
 *
 * 11 Dec 2026 (WhatsApp-like defaults in this app's own look): swipe a message to reply, or long press it and pick
 * Reply. The quote shows above the message box while he types, and above his message once it is sent.
 */
object ReplyTarget {
    data class Target(
        val id: Long,
        /** The words quoted: what is shown in the bar and on the sent message. */
        val preview: String,
        /** True when he picked a piece of the message rather than the whole of it. */
        val selected: Boolean = false,
        /** The whole message the piece came from, for the model's context. */
        val whole: String = "",
    )

    private val _current = MutableStateFlow<Target?>(null)
    val current: StateFlow<Target?> = _current

    fun to(id: Long, text: String, selected: Boolean = false, whole: String = "") {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _current.value = Target(id, if (clean.length > 400) clean.take(400) else clean, selected, whole.ifBlank { text })
    }

    fun clear() { _current.value = null }

    /** The meta a sent message carries: which message it answers, and what was quoted on it. */
    fun meta(t: Target): JSONObject = JSONObject().put("replyTo", t.id).put("quote", t.preview)

    /**
     * Put the quote on the row he just sent. The row is written by the send path (local or through the computer), so we
     * look for it for a moment and then write the quote into its meta: nothing about sending is changed for this.
     */
    suspend fun stamp(dao: ChatDao, t: Target, sent: String, now: Long = System.currentTimeMillis()) {
        repeat(20) {
            val row = dao.recentTalk(12).firstOrNull { r -> r.text.trim() == sent.trim() && r.createdAt >= now - 5_000 }
            val stamped = stampRow(row, t, sent)
            if (stamped != null) { runCatching { dao.update(stamped) }; return }
            if (row != null) return
            delay(200)
        }
    }

    /** The row with the quote written onto it, or null when it is not his send, already carries a quote, or is not there. */
    fun stampRow(row: ChatItem?, t: Target, sent: String): ChatItem? {
        if (row == null || row.kind != "user") return null
        if (row.text.trim() != sent.trim()) return null
        val m = runCatching { JSONObject(row.meta) }.getOrDefault(JSONObject())
        if (m.has("replyTo")) return null
        return row.copy(meta = m.put("replyTo", t.id).put("quote", t.preview).toString())
    }
}

/** The bar above the message box: what he is replying to, with one tap to take it away. */
@Composable
fun ReplyBar(t: ReplyTarget.Target, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(Radius.sm), modifier = modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp).testTag("reply-bar")) {
        Row(Modifier.heightIn(min = 44.dp)) {
            Box(Modifier.width(3.dp).heightIn(min = 44.dp).background(cs.primary))
            Column(Modifier.weight(1f).padding(start = 10.dp, top = 6.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.Reply, null, Modifier.size(13.dp), tint = cs.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(androidx.compose.ui.res.stringResource(R.string.chat_replying_to_you), style = MaterialTheme.typography.labelMedium, color = cs.primary)
                }
                AgentText(t.preview, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onCancel, modifier = Modifier.testTag("reply-cancel")) {
                Icon(Icons.Rounded.Close, androidx.compose.ui.res.stringResource(R.string.chat_quote_cancelled), Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            }
        }
    }
}

/**
 * Swipe a message to the right to reply to it. The row follows the finger a little and the reply arrow shows behind it;
 * past a short distance it fires once. A vertical drag is left alone, so the list still scrolls.
 */
@Composable
fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (!enabled) { Box(modifier) { content() }; return }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val trigger = with(density) { 72.dp.toPx() }
    var dx by remember { mutableFloatStateOf(0f) }
    var fired by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        Icon(Icons.AutoMirrored.Rounded.Reply, null,
            Modifier.align(Alignment.CenterStart).padding(start = 10.dp).size(18.dp).alpha((dx / trigger).coerceIn(0f, 1f)),
            tint = MaterialTheme.colorScheme.primary)
        Box(Modifier.offset { IntOffset(dx.roundToInt(), 0) }
            .pointerInput(enabled) {
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f; fired = false },
                    onDragEnd = { val hit = dx >= trigger; dx = 0f; if (hit) onReply() },
                    onDragCancel = { dx = 0f },
                    onHorizontalDrag = { change, amount ->
                        dx = (dx + amount).coerceIn(0f, trigger * 1.3f)
                        if (dx > 6f) change.consume()
                        if (dx >= trigger && !fired) { fired = true; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                    },
                )
            }) { content() }
    }
}

/** One row of the message action sheet: an icon, what it does, and a line of why. */
data class MessageAction(val id: String, val title: String, val line: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val enabled: Boolean = true,
                         /** A second, smaller button at the end of the row. */
                         val more: String? = null)

/**
 * The slide-up action menu for one message (never a pop-up dialog): Copy text, Reply, Select text. In this app's own
 * look, with the message quoted at the top so he knows which one he is acting on.
 */
@Composable
fun MessageActionSheet(item: ChatItem, canSelect: Boolean, onAction: (String) -> Unit, onDismiss: () -> Unit, canReply: Boolean = true,
                       /** Set where his message can go on to another chat (ui/SendTo.kt). */
                       sendTo: SendToUi? = null) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val text = remember(item.text, item.kind) {
        if (item.kind == "agent" || item.kind == "report") Md.clipboardText(item.text) else item.text
    }
    val copy = rememberExactCopy()
    var copied by remember(item.id) { mutableStateOf<Any?>(null) }
    ResetCopied(copied) { copied = null }
    val actions = buildList {
        if (text.isNotBlank()) add(MessageAction(
            "copy", ctx.getString(if (copied == null) R.string.chat_copy else R.string.chat_copied),
            ctx.getString(R.string.chat_copy_whole), if (copied == null) Icons.Rounded.ContentCopy else Icons.Rounded.Check,
        ))
        if (canReply) add(MessageAction("reply", ctx.getString(R.string.chat_reply_action), ctx.getString(R.string.chat_swipe_to_reply), Icons.AutoMirrored.Rounded.Reply))
        // His own message: to a helper of his, and lower down to another chat.
        if (sendTo != null) {
            val may = com.past9.phoneaos.remote.SendToChat.payload(item) != null
            val writing = !may && com.past9.phoneaos.remote.SendToChat.isWritingDown(item)
            if (may || writing) {
                sendTo.give?.let { g ->
                    val d = g.choices.default
                    add(MessageAction("give", ctx.getString(R.string.give_title), if (writing) ctx.getString(R.string.send_to_writing) else d?.name ?: ctx.getString(R.string.give_sub), Icons.Rounded.Bolt, enabled = may,
                        more = if (d != null) ctx.getString(R.string.give_change) else null))
                }
                add(MessageAction("send-to", ctx.getString(R.string.send_to_other), ctx.getString(if (writing) R.string.send_to_writing else R.string.send_to_other_sub), Icons.AutoMirrored.Rounded.Chat, enabled = may))
            }
        }
        if (canSelect) add(MessageAction("select", ctx.getString(R.string.chat_select_text), ctx.getString(R.string.chat_select_sub), Icons.Rounded.TextFields))
    }
    AgentSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(ctx.getString(R.string.chat_message_actions), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 10.dp))
            Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(Radius.sm), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                AgentText(item.text.trim(), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            actions.forEach { a ->
                Surface(onClick = {
                    if (a.id == "copy") {
                        copy(text)
                        copied = Any()
                    } else if (a.id == "give") {
                        onDismiss()
                        sendTo?.give?.tap(item)
                    } else if (a.id == "send-to") {
                        onDismiss()
                        sendTo?.choose?.invoke(item)
                    } else onAction(a.id)
                }, enabled = a.enabled, color = Color.Transparent, shape = RoundedCornerShape(Radius.sm),
                    modifier = Modifier.fillMaxWidth().testTag("action-" + a.id).then(
                        if (a.id == "copy") Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
                    )) {
                    Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 6.dp).alpha(if (a.enabled) 1f else 0.5f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(a.icon, null, Modifier.size(22.dp), tint = cs.primary)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                            Text(a.line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        if (a.more != null) TextButton(onClick = { onDismiss(); sendTo?.give?.choose?.invoke(item) }, enabled = a.enabled, modifier = Modifier.testTag("action-" + a.id + "-more")) { Text(a.more) }
                    }
                }
            }
        }
    }
}

/**
 * The selection state, shared by the text that is being selected and the bar the chat draws at the foot of the screen.
 * Compose gives no way to read a selection, so the bar takes it the way a person would: it copies, then reads the
 * clipboard (which is exactly the selection), and quotes that.
 */
object SelectionUi {
    private var visible by mutableStateOf(false)
    val shown: Boolean get() = visible
    var onCopy: (() -> Unit)? = null
        internal set
    fun begin(copy: (() -> Unit)?) { onCopy = copy; visible = true }
    fun end() { onCopy = null; visible = false }
}

/** The system's text toolbar, replaced so selecting text offers the app's own actions in its own look. */
private class AppTextToolbar : androidx.compose.ui.platform.TextToolbar {
    private var state by mutableStateOf(androidx.compose.ui.platform.TextToolbarStatus.Hidden)
    override val status get() = state
    override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
        SelectionUi.begin(onCopyRequested)
        state = androidx.compose.ui.platform.TextToolbarStatus.Shown
    }
    override fun hide() { SelectionUi.end(); state = androidx.compose.ui.platform.TextToolbarStatus.Hidden }
}

/** Wrap text that can be selected, with the app's own selection bar instead of the stock one. */
@Composable
fun SelectionBox(content: @Composable () -> Unit) {
    val toolbar = remember { AppTextToolbar() }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalTextToolbar provides toolbar) {
        androidx.compose.foundation.text.selection.SelectionContainer { content() }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { SelectionUi.end() } }
}

/** What he can do with a selection: copy it, or reply quoting it. Dismissing the selection takes the bar away. */
@Composable
fun SelectionBar(onCopy: () -> Unit, onReply: () -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(Radius.sm), modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("selection-bar")) {
        Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onCopy, modifier = Modifier.testTag("selection-copy")) { Text(androidx.compose.ui.res.stringResource(R.string.chat_copy)) }
            TextButton(onClick = onReply, modifier = Modifier.testTag("selection-reply")) {
                Icon(Icons.AutoMirrored.Rounded.Reply, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp))
                Text(androidx.compose.ui.res.stringResource(R.string.chat_reply_with_selection))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDone, modifier = Modifier.testTag("selection-done")) { Text(androidx.compose.ui.res.stringResource(R.string.chat_selection_done)) }
        }
    }
}

/** Copy a message's text as it arrived: no markdown pass, no trimming, no ellipsis. */
@Composable
fun rememberExactCopy(): (String) -> Unit {
    val clip = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    return remember(clip, haptic) {
        { text ->
            clip.setText(AnnotatedString(text))
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
}

@Composable
private fun ResetCopied(copied: Any?, reset: () -> Unit) {
    LaunchedEffect(copied) {
        if (copied != null) {
            delay(2_000)
            reset()
        }
    }
}

@Composable
fun ChatCopyButton(text: String, modifier: Modifier = Modifier) {
    val copy = rememberExactCopy()
    var copied by remember(text) { mutableStateOf<Any?>(null) }
    ResetCopied(copied) { copied = null }
    TextButton(onClick = {
        copy(text)
        copied = Any()
    }, modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Icon(if (copied == null) Icons.Rounded.ContentCopy else Icons.Rounded.Check, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(if (copied == null) R.string.chat_copy else R.string.chat_copied))
    }
}
