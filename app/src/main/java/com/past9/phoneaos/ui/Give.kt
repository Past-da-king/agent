package com.past9.phoneaos.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.past9.phoneaos.remote.Give
import com.past9.phoneaos.remote.GiveChoices
import com.past9.phoneaos.remote.GiveModel
import com.past9.phoneaos.remote.GiveState
import com.past9.phoneaos.remote.Giving
import com.past9.phoneaos.remote.HelperAnswer
import com.past9.phoneaos.remote.LinkState
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.remote.RpcException
import com.past9.phoneaos.ui.theme.Radius
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * "Give to a helper" on one chat screen (remote/Give.kt has the rules, remote/RemoteSession.kt sends): what the long-press
 * sheet, the chip under his newest message and the line under a given one read and do.
 */
class GiveUi(val choices: GiveChoices, val state: GiveState, val offline: Boolean, val give: (ChatItem, GiveModel) -> Unit, val retry: (String) -> Unit, val choose: (ChatItem) -> Unit) {
    /** One tap: straight to his default, else the list. */
    fun tap(item: ChatItem) { val d = choices.default; if (d != null) give(item, d) else choose(item) }
}

/** The helper cards of this chat that he started from a message, so one started on another device shows here too. */
val LocalGiven = compositionLocalOf<Map<String, List<ChatItem>>> { emptyMap() }

/** The live [GiveUi] of a chat, and the list it opens. Null while the computer cannot do it. */
@Composable
fun rememberGive(session: RemoteSession, chat: String): GiveUi? {
    val state by session.giveStore.state.collectAsStateWithLifecycle()
    val link by session.state.collectAsState()
    val scope = App.graph(LocalContext.current).scope
    val haptic = LocalHapticFeedback.current
    val offline = link !is LinkState.Connected
    var picking by remember(chat) { mutableStateOf<ChatItem?>(null) }
    // Read when the screen opens and when a computer answers; a default he set on another device follows by itself.
    LaunchedEffect(session, chat, offline) {
        if (offline) return@LaunchedEffect
        session.refreshGive(chat)
        session.events.filter { (e, p) -> e == RemoteSession.EVT_DATA && (p as? JSONObject)?.optString("entity") == "pref" }.collectLatest { delay(300); session.refreshGive(chat) }
    }
    val choices = state.choices ?: return null
    if (choices.models.isEmpty()) return null
    val ui = remember(session, state, offline, chat) {
        GiveUi(choices, state, offline, { item, model ->
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            // The model he picked cannot run after all: the list again, never another model in its place.
            scope.launch { if (session.give(item, model) == Giving.State.CHOOSE) picking = item }
        }, session::retryGive) { picking = it }
    }
    picking?.let { item ->
        var problem by remember(item.id) { mutableStateOf<Throwable?>(null) }
        LaunchedEffect(item.id) { session.refreshGive(chat) }
        GiveSheet(item, choices, offline, problem != null, onPick = { picking = null; ui.give(item, it) },
            onDefault = { m -> scope.launch { problem = runCatching { session.setGiveDefault(m) }.exceptionOrNull() } }, onDismiss = { picking = null }, refused = refusedBy(problem))
    }
    return ui
}

/** The computer's own words when it said no; "" when none could be asked. */
internal fun refusedBy(problem: Throwable?): String = (problem as? RpcException)?.message.orEmpty()

/** Every helper model in his settings, the last one he used first. One tap sends; the button at the end keeps one as his default. */
@Composable
fun GiveSheet(item: ChatItem, choices: GiveChoices, offline: Boolean, problem: Boolean, onPick: (GiveModel) -> Unit, onDefault: (GiveModel?) -> Unit, onDismiss: () -> Unit, refused: String = "") {
    val cs = MaterialTheme.colorScheme
    // The list keeps the order it opened with: a row must not move under his thumb.
    val order = remember { choices.models.map { it.account to it.model } }
    val models = choices.models.sortedBy { m -> order.indexOf(m.account to m.model).let { if (it < 0) order.size else it } }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().testTag("give-sheet")) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                SheetHead(Icons.Rounded.Bolt, stringResource(R.string.send_to_eyebrow), stringResource(R.string.give_title))
                val said = item.text.trim()
                if (said.isNotEmpty()) Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(Radius.sm), modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    AgentText(said, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val note = when {
                    refused.isNotBlank() -> refused
                    problem -> stringResource(R.string.give_default_failed)
                    choices.lost.isNotBlank() -> stringResource(R.string.give_lost, choices.lost)
                    offline -> stringResource(R.string.send_to_offline)
                    else -> null
                }
                if (note != null) Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (offline && !problem) Icons.Rounded.CloudOff else Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant); Spacer(Modifier.width(8.dp))
                    Text(note, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Spacer(Modifier.height(16.dp))
            }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(models, key = { it.account + " " + it.model }) { m -> ModelRow(m, choices.default?.same(m) == true, offline, { onPick(m) }) { onDefault(if (it) m else null) } }
                item(key = "foot") { Text(stringResource(R.string.give_foot), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp).navigationBarsPadding()) }
            }
        }
    }
}

@Composable
private fun ModelRow(m: GiveModel, chosen: Boolean, offline: Boolean, onPick: () -> Unit, onDefault: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val line = if (m.ready) m.under else m.why
    Surface(onClick = onPick, enabled = m.ready, shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, contentColor = cs.onSurface,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("give-" + m.model)) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).alpha(if (m.ready) 1f else 0.6f)) {
                Text(m.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            // A project's own model runs his message, but the computer keeps only a general one as the default.
            if (!m.general && !chosen) return@Row
            Spacer(Modifier.width(8.dp))
            val cd = stringResource(if (chosen) R.string.give_default_cd else R.string.give_set_default_cd, m.name)
            val button = Modifier.heightIn(min = 48.dp).testTag("default-" + m.model).semantics { contentDescription = cd }
            if (chosen) FilledTonalButton(onClick = { onDefault(false) }, enabled = !offline, modifier = button, contentPadding = PaddingValues(horizontal = 14.dp)) {
                Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.give_default))
            } else TextButton(onClick = { onDefault(true) }, enabled = !offline && m.ready, modifier = button) { Text(stringResource(R.string.give_set_default)) }
        }
    }
}

/** Under one of his messages: the helpers it went to, and on his newest one the chip. */
@Composable
internal fun GiveFooter(item: ChatItem, ui: GiveUi, newest: Boolean) {
    val source = Give.source(item)
    val mine = ui.state.of(source)
    // Helpers started from it on another device of his; this phone's own are in [mine] already.
    val others = LocalGiven.current[source].orEmpty().filter { row -> mine.none { it.id == Give.source(row) } }
    var opened by remember(item.id) { mutableStateOf<String?>(null) }
    others.forEach { row -> GiveLine(Icons.Rounded.Check, stringResource(R.string.give_done, modelOf(row)), false) { opened = Give.source(row) } }
    mine.forEach { g ->
        val (icon, words) = when (g.state) {
            Giving.State.DONE -> Icons.Rounded.Check to stringResource(R.string.give_done, g.name)
            Giving.State.FAILED -> Icons.Rounded.ErrorOutline to stringResource(R.string.give_failed, g.name, g.why)
            Giving.State.CHOOSE -> Icons.Rounded.ErrorOutline to stringResource(R.string.give_choose, g.name)
            Giving.State.WAITING -> if (ui.offline) Icons.Rounded.CloudOff to stringResource(R.string.give_waiting, g.name) else Icons.Rounded.Schedule to stringResource(R.string.give_sending, g.name)
        }
        GiveLine(icon, words, g.state == Giving.State.FAILED || g.state == Giving.State.CHOOSE) {
            when (g.state) { Giving.State.DONE -> opened = g.id; Giving.State.CHOOSE -> ui.choose(item); else -> ui.retry(g.id) }
        }
    }
    if (newest && mine.isEmpty() && others.isEmpty() && Give.mayGive(item)) GiveChip(ui, item)
    opened?.let { GivenSheet(it) { opened = null } }
}

private fun modelOf(row: ChatItem): String = runCatching { JSONObject(row.meta) }.getOrNull()?.let { it.optString("modelName").ifBlank { it.optString("model") } }.orEmpty()

@Composable
private fun GiveChip(ui: GiveUi, item: ChatItem) {
    val cs = MaterialTheme.colorScheme
    val direct = ui.choices.default
    val change = stringResource(R.string.give_change_cd)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f, fill = false).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Surface(onClick = { ui.tap(item) }, shape = RoundedCornerShape(50), color = Color.Transparent, contentColor = cs.onSurfaceVariant,
                border = BorderStroke(1.dp, cs.outlineVariant), modifier = Modifier.testTag("give-chip")) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, null, Modifier.size(14.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.give_title) + if (direct != null) " · " + direct.title else "", style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (direct != null) IconButton(onClick = { ui.choose(item) }, modifier = Modifier.size(48.dp).testTag("give-change").semantics { contentDescription = change }) {
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun GiveLine(icon: ImageVector, words: String, failed: Boolean, onTap: () -> Unit) {
    val tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(onClick = onTap, color = Color.Transparent, shape = RoundedCornerShape(Radius.sm), modifier = Modifier.testTag("give-line").semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(14.dp), tint = tint); Spacer(Modifier.width(6.dp))
            Text(words, style = MaterialTheme.typography.labelMedium, color = tint)
        }
    }
}

/** The helper's own view, read from the computer: its job, its steps and what it came to. */
@Composable
internal fun GivenSheet(id: String, onDismiss: () -> Unit) {
    val session = RemoteHub.session.collectAsStateWithLifecycle().value
    var view by remember(id) { mutableStateOf<HelperView?>(null) }
    var gone by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, session) {
        suspend fun read() { runCatching { session?.helperView(id) }.getOrNull().let { if (it != null) { view = it; gone = false } else gone = view == null } }
        read()
        session?.events?.filter { (e, p) -> e == RemoteSession.EVT_DATA && (p as? JSONObject)?.toString().orEmpty().contains(id) }?.collectLatest { delay(600); read() }
    }
    val scope = App.graph(LocalContext.current).scope
    val v = view
    if (v != null) HelperSheet(v, onStop = { scope.launch { runCatching { session?.call("helpers.stop", listOf(id)) } } }, onDismiss = onDismiss)
    else if (gone) AgentSheet(onDismiss) { Text(stringResource(R.string.give_gone), Modifier.padding(horizontal = 24.dp).padding(bottom = 40.dp), style = MaterialTheme.typography.bodyLarge) }
}

/** A helper's message to him, in the chat he started it from, with a reply that goes back to that same helper. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HelperAnswerCard(text: String, answer: HelperAnswer) {
    val session = RemoteHub.session.collectAsStateWithLifecycle().value
    val waiting = session?.giveStore?.state?.collectAsStateWithLifecycle()?.value?.replies(answer.id).orEmpty()
    val cs = MaterialTheme.colorScheme
    var opened by remember(answer.id) { mutableStateOf(false) }
    val key = "helper:" + answer.id
    val replying = ReplyDrafts.isOpen(key)
    val box = ReplyDrafts.box(key)
    val said = stringResource(when (answer.state) { "failed" -> R.string.give_said_failed; "stopped" -> R.string.give_said_stopped; "working" -> R.string.give_said_working; else -> R.string.give_said_done })
    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerLow, border = BorderStroke(1.dp, cs.outlineVariant), modifier = Modifier.fillMaxWidth().testTag("helper-answer")) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, null, Modifier.size(18.dp), tint = if (answer.state == "failed") cs.error else cs.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(answer.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(said, answer.model).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(10.dp))
            Markdown(text, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { ReplyDrafts.setOpen(key, !replying) }, enabled = session != null, modifier = Modifier.heightIn(min = 48.dp).testTag("helper-reply")) { Text(stringResource(R.string.chat_reply)) }
                OutlinedButton(onClick = { opened = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.give_see_work)) }
            }
            if (replying) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
                val send = stringResource(R.string.give_reply_to, answer.name)
                AppTextField(box.draft, { box.draft = it }, Modifier.weight(1f).testTag("helper-reply-box"), placeholder = { Text(send, maxLines = 1, overflow = TextOverflow.Ellipsis) }, maxLines = 6)
                IconButton(onClick = { session?.replyToHelper(answer.id, answer.name, box.draft); ReplyDrafts.sent(key) }, enabled = box.draft.isNotBlank(),
                    modifier = Modifier.size(56.dp).testTag("helper-reply-send").semantics { contentDescription = send }) { Icon(Icons.AutoMirrored.Rounded.Send, null, tint = if (box.draft.isNotBlank()) cs.primary else cs.onSurfaceVariant) }
            }
            waiting.forEach { r -> GiveLine(if (r.state == Giving.State.WAITING) Icons.Rounded.Schedule else Icons.Rounded.ErrorOutline,
                stringResource(if (r.state == Giving.State.WAITING) R.string.give_reply_waiting else R.string.give_reply_failed, r.text.take(80)), r.state != Giving.State.WAITING) { session?.retryGive(r.id) } }
        }
    }
    if (opened) GivenSheet(answer.id) { opened = false }
}

/** His own words to a helper: his bubble, with who they went to. */
@Composable
fun ToHelperBubble(text: String, id: String, name: String) {
    var opened by remember(id) { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(shape = RoundedCornerShape(Radius.md), color = cs.primaryContainer, contentColor = cs.onPrimaryContainer, modifier = Modifier.widthIn(max = 320.dp)) {
            AgentText(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
        }
        GiveLine(Icons.Rounded.Bolt, stringResource(R.string.give_to, name), false) { opened = true }
    }
    if (opened) GivenSheet(id) { opened = false }
}
