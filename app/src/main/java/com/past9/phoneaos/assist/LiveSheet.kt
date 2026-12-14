package com.past9.phoneaos.assist

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.AgentAvatar
import com.past9.phoneaos.ui.MorphIconButton
import com.past9.phoneaos.ui.screens.QuestionCard
import com.past9.phoneaos.ui.theme.Radius

/** What the live sheet's buttons do. */
data class LiveActions(
    val onEnd: () -> Unit = {},
    val onMute: (Boolean) -> Unit = {},
    /** Wait-for-me: Tap to talk, then I'm done. */
    val onTurn: () -> Unit = {},
    val onOpenApp: () -> Unit = {},
    val onAnswer: (Long, String) -> Unit = { _, _ -> },
    /** Shrink the sheet to a floating bubble; the session keeps going. */
    val onMinimise: () -> Unit = {},
    /** "Listen with me" on or off. */
    val onListen: (Boolean) -> Unit = {},
    /** He picked which waiting question his words answer (the choice sheet), or closed it. */
    val onPickAsk: (CtxAsk, String) -> Unit = { _, _ -> },
    val onDismissChoice: () -> Unit = {},
    /** Real-time seeing: he allowed (or wants to allow) the screen share, or the camera. */
    val onShareScreen: () -> Unit = {},
    val onShareCamera: () -> Unit = {},
    /** One tap to stop watching and stop the share. */
    val onWatchStop: () -> Unit = {},
)

object LiveWords {
    @Composable
    fun caption(v: LiveView): String = when (v.phase) {
        LivePhase.CONNECTING -> stringResource(R.string.voice_connecting_short)
        LivePhase.LISTENING -> if (v.muted) stringResource(R.string.voice_muted) else stringResource(R.string.voice_listening)
        LivePhase.SPEAKING -> stringResource(R.string.live_speaking)
        LivePhase.WORKING -> stringResource(R.string.svc_work_on_it)
        LivePhase.NEEDS_YOU -> stringResource(R.string.chat_needs_you_title)
        LivePhase.ERROR -> stringResource(R.string.live_stopped)
    }
}

/**
 * The assist sheet while Live voice is on: the agent's face and a small LIVE indicator, a short live caption of the
 * last thing each side said, the app's own approval or question card when the agent needs him, and Mute, End and Open.
 * It only draws [view]; the activity owns the session.
 */
@Composable
fun LiveSheetBody(
    view: LiveView,
    agentName: String,
    screen: ScreenLine?,
    actions: LiveActions,
    modifier: Modifier = Modifier,
    /** Real-time seeing: armed ("watch for X"), sharing, or waiting on his OK to share. */
    see: SeeView = SeeView(),
) {
    val cs = MaterialTheme.colorScheme
    val speaking = view.phase == LivePhase.SPEAKING
    val minimiseDesc = stringResource(R.string.live_minimise); val endDesc = stringResource(R.string.voice_end)
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp, bottom = 14.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).width(36.dp).height(4.dp).clip(CircleShape).background(cs.outlineVariant))
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AgentAvatar(working = speaking || view.phase == LivePhase.WORKING || view.phase == LivePhase.LISTENING && !view.muted, size = 44.dp, needsYou = view.phase == LivePhase.NEEDS_YOU)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(agentName, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(LiveWords.caption(view), style = MaterialTheme.typography.bodySmall, color = if (view.phase == LivePhase.ERROR) cs.error else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (view.phase != LivePhase.ERROR) LiveBadge(view.phase != LivePhase.CONNECTING)
            if (view.phase != LivePhase.ERROR) {
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = actions.onMinimise, modifier = Modifier.size(44.dp).semantics { contentDescription = minimiseDesc }) {
                    Icon(Icons.Rounded.CloseFullscreen, null, tint = cs.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (view.phase != LivePhase.ERROR && (see.armed || see.sharing || see.needSource || see.problem.isNotBlank() || see.caught > 0)) {
            SeeBar(see, actions)
            Spacer(Modifier.height(12.dp))
        }
        if (view.phase != LivePhase.ERROR) {
            ContextStrip(view.context, agentName)
            if (view.context != null && (view.context.asks.isNotEmpty() || view.context.agents.isNotEmpty())) Spacer(Modifier.height(12.dp))
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).heightIn(min = 72.dp)) {
            if (view.phase == LivePhase.ERROR) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), tint = cs.error); Spacer(Modifier.width(8.dp))
                    Text(view.problem.ifBlank { stringResource(R.string.live_stopped_retry) }, style = MaterialTheme.typography.bodyLarge, color = cs.error)
                }
            } else {
                if (view.you.isNotBlank()) YouSaid(LiveAssistCore.tail(view.you, 140))
                if (view.agent.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(LiveAssistCore.tail(view.agent), style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 4, overflow = TextOverflow.Ellipsis)
                } else if (view.you.isBlank()) {
                    Text(if (view.phase == LivePhase.CONNECTING) stringResource(R.string.live_getting_ready) else stringResource(R.string.live_go_ahead), style = MaterialTheme.typography.headlineSmall, color = cs.onSurfaceVariant)
                }
                view.card?.let { card ->
                    Spacer(Modifier.height(12.dp))
                    if (com.past9.phoneaos.ui.screens.Approval.isApproval(card)) ApprovalInSheet(card, actions.onAnswer) else QuestionCard(card, actions.onAnswer, onBrowser = actions.onOpenApp)
                }
                if (view.routed.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = cs.primary); Spacer(Modifier.width(8.dp))
                        Text(view.routed, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (view.phase == LivePhase.WORKING) {
                    Spacer(Modifier.height(12.dp))
                    Surface(shape = RoundedCornerShape(Radius.md), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text(view.label.ifBlank { stringResource(R.string.svc_work_on_it) }, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
                        }
                    }
                }
            }
        }
        if (view.seeing != Seeing.OFF && view.phase != LivePhase.ERROR) {
            // Live is looking at the screen (or cannot, because it is private): said plainly, so nothing is hidden.
            Spacer(Modifier.height(10.dp))
            // The pulse is a receipt, not decoration: it fires once for every frame that actually reached Live, and
            // never on a timer. No frames, no pulse.
            val beat = remember { androidx.compose.animation.core.Animatable(0.35f) }
            LaunchedEffect(view.frames) {
                if (view.frames > 0) {
                    beat.snapTo(1f)
                    beat.animateTo(0.35f, androidx.compose.animation.core.tween(700))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).alpha(beat.value).clip(CircleShape).background(cs.primary))
                Spacer(Modifier.width(6.dp))
                Icon(if (view.seeing == Seeing.SEEING) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, null, Modifier.size(16.dp), tint = if (view.seeing == Seeing.SEEING) cs.primary else cs.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(if (view.seeing == Seeing.SEEING) "Live can see your screen" else "Private screen: Live can't see it", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (screen != null && view.phase != LivePhase.ERROR) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (screen.reading) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(screen.text, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (view.manual && view.phase != LivePhase.ERROR) {
            // Wait for me: Live answers only after this is tapped again, so a long pause can never end his turn.
            Spacer(Modifier.height(12.dp))
            val turnLabel = if (view.talking) "I'm done" else "Tap to talk"
            Button(onClick = actions.onTurn, enabled = view.phase != LivePhase.CONNECTING, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { contentDescription = turnLabel },
                colors = if (view.talking) ButtonDefaults.buttonColors(containerColor = cs.primary) else ButtonDefaults.filledTonalButtonColors()) {
                Icon(if (view.talking) Icons.Rounded.Check else Icons.Rounded.Mic, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(turnLabel)
            }
        }
        // Listen with me: Live also hears what he is playing, and stays quiet unless asked.
        if (android.os.Build.VERSION.SDK_INT >= 29 && view.phase != LivePhase.CONNECTING && view.phase != LivePhase.ERROR) {
            val listening by ListenService.on.collectAsState()
            val listenLabel = stringResource(R.string.live_listen)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(listening, role = androidx.compose.ui.semantics.Role.Switch) { actions.onListen(it) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(listenLabel, style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.live_listen_hint), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = listening, onCheckedChange = null)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            MorphIconButton(onClick = { actions.onMute(!view.muted) }, size = 52.dp, enabled = view.phase != LivePhase.ERROR && view.phase != LivePhase.CONNECTING) {
                Icon(if (view.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (view.muted) stringResource(R.string.voice_unmute) else stringResource(R.string.voice_mute), tint = if (view.muted) cs.error else cs.onSurface)
            }
            FilledIconButton(onClick = actions.onEnd, modifier = Modifier.size(68.dp).semantics { contentDescription = endDesc },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = cs.errorContainer, contentColor = cs.onErrorContainer)) {
                Icon(Icons.Rounded.CallEnd, null, Modifier.size(30.dp))
            }
            MorphIconButton(onClick = actions.onOpenApp, size = 52.dp) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.share_open_app), tint = cs.onSurface) }
        }
    }
    // More than one waiting question could take his words: a slide-up sheet, never a centred dialog.
    view.choice?.let { c -> AskChoiceSheet(c, agentName, onPick = { k -> actions.onPickAsk(k, c.answer) }, onDismiss = actions.onDismissChoice) }
}

/**
 * Real-time seeing, said plainly and stoppable in one tap: a warm pill while something is being watched (with what, and
 * how many times it has spoken up), a button when he still has to allow the share, and a quiet line when the screen is
 * shared but nothing is being watched. Only the app's own tokens: a 20 dp radius, the scheme's container and label type.
 */
@Composable
private fun SeeBar(see: SeeView, actions: LiveActions) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val cs = MaterialTheme.colorScheme
    val label = MaterialTheme.typography.labelLarge
    val pulse = rememberInfiniteTransition(label = "see")
    val dot by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "dot")

    if (see.needSource) {
        // He asked for something to be watched, but the screen (or camera) is not shared yet: only he can allow it.
        Surface(shape = RoundedCornerShape(Radius.md), color = cs.primaryContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp)) {
                Text(
                    stringResource(R.string.see_need_screen).let { if (see.source == SeeSource.CAMERA) it.replace("screen", "camera") else it },
                    style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = if (see.source == SeeSource.CAMERA) actions.onShareCamera else actions.onShareScreen) {
                        Icon(if (see.source == SeeSource.CAMERA) Icons.Rounded.PhotoCamera else Icons.Rounded.ScreenShare, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(if (see.source == SeeSource.CAMERA) R.string.see_share_camera else R.string.see_share_screen), style = label)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        val text = LiveDiag.summary().ifBlank { "No call notes yet." }
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_SUBJECT, "Agent call notes")
                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                        }
                        runCatching { context.startActivity(android.content.Intent.createChooser(send, "Send call notes")) }
                    }) { Text("Call notes", style = label, color = cs.onSurfaceVariant) }
                    TextButton(onClick = actions.onWatchStop) { Text(stringResource(R.string.see_stop_watching), style = label, color = cs.onPrimaryContainer) }
                }
            }
        }
        return
    }

    if (!see.armed && see.sharing) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ScreenShare, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.see_sharing_idle), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = actions.onWatchStop) { Text(stringResource(R.string.see_stop), style = label, color = cs.error) }
        }
        return
    }

    if (!see.armed) {
        if (see.problem.isBlank()) return
        Text(see.problem, style = MaterialTheme.typography.labelMedium, color = cs.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
        return
    }

    Surface(shape = RoundedCornerShape(Radius.md), color = cs.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).alpha(dot).clip(CircleShape).background(if (see.source == SeeSource.CAMERA) cs.tertiary else cs.primary))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (see.condition.isNotBlank()) stringResource(R.string.see_watching, see.condition) else stringResource(R.string.see_watching_generic),
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSecondaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (see.caught > 0) Text(
                    if (see.caught == 1) stringResource(R.string.see_caught_once) else stringResource(R.string.see_caught, see.caught),
                    style = MaterialTheme.typography.labelSmall, color = cs.onSecondaryContainer,
                )
            }
            TextButton(onClick = actions.onWatchStop) { Text(stringResource(R.string.see_stop_watching), style = label, color = cs.onSecondaryContainer) }
        }
    }
}

@Composable
private fun YouSaid(words: String) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(color = cs.primaryContainer, shape = RoundedCornerShape(Radius.md)) {
            com.past9.phoneaos.ui.AgentText(words, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The small indicator that a live session is open: a pulsing dot and the word LIVE. */
@Composable
fun LiveBadge(on: Boolean) {
    val cs = MaterialTheme.colorScheme
    val t = rememberInfiniteTransition(label = "live")
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a")
    val desc = if (on) stringResource(R.string.live_session_open) else stringResource(R.string.voice_connecting_short)
    Surface(shape = CircleShape, color = cs.errorContainer, modifier = Modifier.semantics { contentDescription = desc }) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).alpha(if (on) a else 0.5f).clip(CircleShape).background(cs.error))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.live_badge), style = MaterialTheme.typography.labelSmall, color = cs.onErrorContainer)
        }
    }
}
