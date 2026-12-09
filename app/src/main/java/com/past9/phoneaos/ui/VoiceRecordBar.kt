package com.past9.phoneaos.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.voice.VoiceMessage

/** How many level bars the recording bar draws (one per 100 ms block: the last 3.2 s). */
private const val BARS = 32

/**
 * The recording bar of a voice message (voice/VoiceMessage.kt), in place of the message box while he records, as in
 * WhatsApp: Delete, a red dot that breathes, the time since he tapped the mic, the mic's level as it moves, and Send.
 * No words show while he talks. [levels] gives the newest loudness blocks (0..1), [now] the clock (both swappable for
 * screenshots).
 */
@Composable
fun VoiceRecordBar(startedAt: Long, onDelete: () -> Unit, onSend: () -> Unit,
                   levels: (Int) -> FloatArray = { com.past9.phoneaos.voice.DictationHub.levels(it) },
                   now: () -> Long = System::currentTimeMillis, live: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val elapsed by produceState(now() - startedAt, startedAt, live) {
        value = now() - startedAt
        while (live) { kotlinx.coroutines.delay(250); value = now() - startedAt }
    }
    val bars by produceState(VoiceMessage.bars(levels(BARS), BARS), live) {
        value = VoiceMessage.bars(levels(BARS), BARS)
        while (live) { kotlinx.coroutines.delay(100); value = VoiceMessage.bars(levels(BARS), BARS) }
    }
    val dot = if (live) rememberInfiniteTransition(label = "rec").animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot").value else 1f
    val recording = stringResource(R.string.rec_recording_now)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp).testTag("voice-record-bar"), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(com.past9.phoneaos.ui.theme.Radius.lg), color = cs.surfaceContainerHigh, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 16.dp)) {
                IconButton(onClick = onDelete, modifier = Modifier.testTag("voice-delete")) {
                    Icon(Icons.Rounded.Delete, stringResource(R.string.screen_delete_recording), tint = cs.onSurfaceVariant)
                }
                Box(Modifier.size(10.dp).alpha(dot).background(cs.error, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(VoiceMessage.timer(elapsed), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), color = cs.onSurface,
                    modifier = Modifier.semantics { contentDescription = recording; liveRegion = LiveRegionMode.Polite }.testTag("voice-timer"))
                Spacer(Modifier.width(12.dp))
                val bar = cs.primary
                Canvas(Modifier.weight(1f).height(32.dp)) {
                    val step = size.width / BARS
                    val stroke = (step * 0.55f).coerceAtMost(3.dp.toPx())
                    bars.forEachIndexed { i, v ->
                        val h = (4.dp.toPx() + v * (size.height - 4.dp.toPx())).coerceAtMost(size.height)
                        val x = step * (i + 0.5f)
                        drawLine(bar, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), strokeWidth = stroke, cap = StrokeCap.Round)
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        val send = stringResource(R.string.camera_send)
        Box(Modifier.size(56.dp).clip(CircleShape).background(cs.primary).clickable(onClickLabel = send, role = Role.Button, onClick = onSend).testTag("voice-send"),
            contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.Send, send, tint = cs.onPrimary)
        }
    }
}
