package com.past9.phoneaos.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.LinkState
import com.past9.phoneaos.remote.Outbox
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.remote.RunningFeed
import com.past9.phoneaos.remote.SendTarget
import com.past9.phoneaos.remote.SendToChat
import com.past9.phoneaos.remote.SendToState
import com.past9.phoneaos.remote.SentCopy
import com.past9.phoneaos.ui.theme.Radius
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * "Send to another chat" on one chat screen (remote/SendToChat.kt has the rules, remote/RemoteSession.kt sends): what
 * the long-press sheet, the chip under his newest message and the quiet line under a sent one all read and do. Null on a
 * phone that is not linked, which has no other chats.
 */
class SendToUi(val chat: String, val main: String, val state: SendToState, val offline: Boolean, val send: (ChatItem, SendTarget) -> Unit,
               val retry: (String) -> Unit, val openChat: (chat: String, name: String) -> Unit, val choose: (ChatItem) -> Unit) {
    val direct: SendTarget? = state.direct(main, chat)
}

/** The live [SendToUi] of a chat screen, and the picker it opens. */
@Composable
fun rememberSendTo(chat: String, main: String, openChat: (chat: String, name: String) -> Unit): SendToUi? {
    val session = RemoteHub.session.collectAsStateWithLifecycle().value ?: return null
    val store = session.sendToStore
    val state by store.state.collectAsStateWithLifecycle()
    val link by session.state.collectAsState()
    val scope = App.graph(LocalContext.current).scope
    val haptic = LocalHapticFeedback.current
    var picking by remember(chat) { mutableStateOf<ChatItem?>(null) }
    // The chip names a chat, so what it knows of his projects is read when the screen opens and when one changes.
    LaunchedEffect(session) {
        runCatching { session.refreshSendProjects() }
        session.events.filter { (e, p) -> RunningFeed.touches(e, p) == 1 }.collectLatest { delay(900); runCatching { session.refreshSendProjects() } }
    }
    val ui = remember(session, state, link, chat, main) {
        SendToUi(chat, main, state, link !is LinkState.Connected, { item, to ->
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            scope.launch { session.sendCopy(item, to) }
        }, { session.retryCopy(it) }, openChat, { picking = it })
    }
    picking?.let { item -> SendToPicker(session, ui, item) { picking = null } }
    return ui
}

@Composable
private fun SendToPicker(session: RemoteSession, ui: SendToUi, item: ChatItem, onDismiss: () -> Unit) {
    // The list keeps the order it opened with: a row must not move under his thumb.
    var targets by remember { mutableStateOf(ui.state.targets(ui.main, ui.chat)) }
    val titles = remember { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(session) {
        runCatching { session.refreshSendProjects() }.getOrNull()?.let { fresh ->
            val now = SendToChat.targets(fresh, ui.main, ui.chat, ui.state.recent)
            if (now.map { it.project to it.name } != targets.map { it.project to it.name }) targets = now
        }
        targets.take(24).forEach { t -> if (!t.isNew) session.loadModel(t.chat) }
    }
    SendToSheet(item, targets, ui.state.models, ui.offline, titles, onMore = { t ->
        scope.launch { t.others.take(12).forEach { c -> if (c !in titles) session.chatTitle(c)?.let { titles[c] = it }; session.loadModel(c) } }
    }, onPick = { onDismiss(); ui.send(item, it) }, onDismiss = onDismiss)
}

/** His chats and projects, the last one he used first, each with what it runs on. One tap sends. */
@Composable
fun SendToSheet(item: ChatItem, targets: List<SendTarget>, models: Map<String, String>, offline: Boolean, titles: Map<String, String>,
                onMore: (SendTarget) -> Unit, onPick: (SendTarget) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    val shown = if (query.isBlank()) targets else targets.filter { it.name.contains(query.trim(), ignoreCase = true) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().imePadding().testTag("send-to-sheet")) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                SheetHead(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.send_to_eyebrow), stringResource(R.string.send_to_other))
                val said = item.text.trim()
                if (said.isNotEmpty()) Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(Radius.sm), modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    AgentText(said, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (offline) Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CloudOff, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant); Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.send_to_offline), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                if (targets.size > 8) AppTextField(query, { query = it }, singleLine = true, shape = MaterialTheme.shapes.large,
                    placeholder = { Text(stringResource(R.string.send_to_search)) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                Spacer(Modifier.height(16.dp))
            }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shown.isEmpty()) item(key = "none") {
                    Text(stringResource(if (targets.isEmpty()) R.string.send_to_empty else R.string.send_to_no_match), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                }
                items(shown, key = { it.project.ifEmpty { "main" } }) { t ->
                    Column(Modifier.navigationBarsPaddingIfLast(t == shown.last())) {
                        TargetRow(t, SendToChat.modelName(models[t.chat].orEmpty()), open == t.project, { onPick(t) }) {
                            open = if (open == t.project) null else t.project.also { onMore(t) }
                        }
                        AnimatedVisibility(open == t.project) {
                            Column { t.others.take(12).forEach { c -> OtherChat(titles[c] ?: stringResource(R.string.send_to_earlier_chat), SendToChat.modelName(models[c].orEmpty())) { onPick(t.copy(chat = c)) } } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.navigationBarsPaddingIfLast(last: Boolean): Modifier = if (last) navigationBarsPadding() else this

@Composable
private fun TargetRow(t: SendTarget, model: String, open: Boolean, onPick: () -> Unit, onMore: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val line = if (t.isNew) stringResource(R.string.send_to_new_chat) else model
    Surface(onClick = onPick, shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, contentColor = cs.onSurface,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("send-to-" + t.name)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val p = t.info
            if (p == null) Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { AgentAvatar(working = false, size = 34.dp) }
            else ProjectIconTile(p.name, p.glyph, p.color, p.image, 36.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (t.others.isNotEmpty()) {
                val cd = stringResource(R.string.send_to_others_cd, t.name)
                IconButton(onClick = onMore, modifier = Modifier.semantics { contentDescription = cd }) {
                    Icon(if (open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, null, tint = cs.onSurfaceVariant)
                }
            } else Spacer(Modifier.width(12.dp))
        }
    }
}

@Composable
private fun OtherChat(title: String, model: String, onPick: () -> Unit) {
    Surface(onClick = onPick, color = Color.Transparent, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Column(Modifier.padding(start = 66.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.Center) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (model.isNotBlank()) Text(model, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Under one of his messages: where it was sent, and on his newest one the one-tap chip. */
@Composable
fun SendToFooter(item: ChatItem, ui: SendToUi, newest: Boolean) {
    val copies = ui.state.of(SendToChat.key(item))
    val target = ui.direct
    val chip = newest && ui.state.chip && copies.none { it.chat == target?.chat } && SendToChat.payload(item) != null && Outbox.entry(item.meta) == null
    if (copies.isEmpty() && !chip) return
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        copies.forEach { c -> CopyLine(c, ui.offline) {
            when {
                c.state == SentCopy.State.SENT -> ui.openChat(c.chat, c.name)
                c.state == SentCopy.State.WAITING -> if (!ui.offline) ui.retry(c.id)
                c.why == RemoteSession.CHAT_GONE || !c.ready -> ui.choose(item)
                else -> ui.retry(c.id)
            }
        } }
        if (chip) Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Surface(onClick = { if (target != null) ui.send(item, target) else ui.choose(item) }, shape = RoundedCornerShape(50), color = Color.Transparent,
                contentColor = cs.onSurfaceVariant, border = BorderStroke(1.dp, cs.outlineVariant), modifier = Modifier.testTag("send-to-chip")) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.Send, null, Modifier.size(14.dp)); Spacer(Modifier.width(6.dp))
                    Text(if (target != null) stringResource(R.string.send_to_name, target.name) else stringResource(R.string.send_to_other), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun CopyLine(c: SentCopy, offline: Boolean, onTap: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val failed = c.state == SentCopy.State.FAILED
    val icon: ImageVector = if (failed) Icons.Rounded.ErrorOutline else if (c.state == SentCopy.State.SENT) Icons.AutoMirrored.Rounded.Send else if (offline) Icons.Rounded.CloudOff else Icons.Rounded.Schedule
    val words = when {
        c.state == SentCopy.State.SENT -> stringResource(R.string.send_to_sent, c.name)
        failed -> stringResource(R.string.send_to_failed, c.name, (c.why.trim().let { if (it.isEmpty() || it.endsWith(".")) it else "$it." } + " " +
            stringResource(if (c.why == RemoteSession.CHAT_GONE || !c.ready) R.string.send_to_failed_choose else R.string.send_to_failed_retry)).trim())
        offline -> stringResource(R.string.send_to_waiting, c.name)
        else -> stringResource(R.string.send_to_sending, c.name)
    }
    Surface(onClick = onTap, color = Color.Transparent, shape = RoundedCornerShape(Radius.sm), modifier = Modifier.testTag("sent-to-line").semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val tint = if (failed) cs.error else cs.onSurfaceVariant
            Icon(icon, null, Modifier.size(14.dp), tint = tint); Spacer(Modifier.width(6.dp))
            Text(words, style = MaterialTheme.typography.labelMedium, color = tint)
        }
    }
}
