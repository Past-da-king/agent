package com.past9.phoneaos.remote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.ChatItem

/**
 * The line under his message while it is in the outbox (Outbox.kt): "Sending" while it is on its way to a computer,
 * "Not sent · Tap to retry" when none took it. Nothing once a computer has it. A small line in the app's own tokens,
 * like the dictation marker under the same bubble.
 */
@Composable
fun OutboxMark(item: ChatItem) {
    when (Outbox.state(item.meta)) {
        Outbox.State.NONE -> {}
        Outbox.State.SENDING -> {
            // No link right now (a dead spot): say it is queued, not "Sending" for minutes.
            val link = RemoteHub.session.value?.state?.collectAsState()?.value
            val offline = link != null && link !is LinkState.Connected && link !is LinkState.Connecting
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp, end = 6.dp).testTag(if (offline) "outbox-waiting" else "outbox-sending"),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (offline) Icons.Rounded.CloudOff else Icons.Rounded.Schedule, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text(if (offline) "Waiting for signal" else "Sending", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Outbox.State.FAILED -> if (Outbox.entry(item.meta)?.let { Outbox.waitsForSignal(it) && System.currentTimeMillis() - it.sentAt < Outbox.AUTO_RESEND_MS } == true) Row(
            // No computer could be reached: it is queued and leaves by itself when the link is back. A tap sends it now.
            Modifier.fillMaxWidth().heightIn(min = 32.dp)
                .clickable(onClickLabel = "Send now", role = Role.Button) { RemoteHub.session.value?.retryQueued(item.id) }
                .padding(top = 2.dp, end = 6.dp).testTag("outbox-queued"),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.CloudOff, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text("Queued · sends when you're back online", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp)
                .clickable(onClickLabel = "Send again", role = Role.Button) { RemoteHub.session.value?.retryQueued(item.id) }
                .padding(top = 2.dp, end = 6.dp).testTag("outbox-failed"),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(4.dp))
            Text("Not sent · Tap to retry", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
    }
}
