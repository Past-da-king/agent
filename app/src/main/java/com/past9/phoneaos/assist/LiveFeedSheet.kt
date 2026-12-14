package com.past9.phoneaos.assist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R

/**
 * The slide-up sheet over whatever app he is in: the job, what the agent is doing right now, and the result.
 * Drawn in the overlay window by [LiveBubble]; tapping above it puts it away.
 */
@Composable
fun LiveFeedSheet(view: LiveView, feed: Feed, onDismiss: () -> Unit, onOpen: () -> Unit, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = cs.surfaceContainerHigh, contentColor = cs.onSurface, shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().clickable(onClick = onDismiss).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).clip(CircleShape).background(cs.outlineVariant))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveFace(view, size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (feed.items.any { it.state == FeedState.NEEDS_YOU }) R.string.live_feed_needs_you else if (feed.working) R.string.live_feed_working else if (feed.result.isNotEmpty()) R.string.live_feed_done else R.string.live_feed_quiet),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    feed.job?.let {
                        Text(
                            if (it.sent == false) stringResource(R.string.live_feed_not_sent, it.request) else it.request,
                            style = MaterialTheme.typography.bodyMedium, color = if (it.sent == false) cs.error else cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (feed.working) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            Spacer(Modifier.height(12.dp))
            val list = rememberLazyListState()
            LaunchedEffect(feed.items.size) { if (feed.items.isNotEmpty()) list.scrollToItem(feed.items.size - 1) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (feed.items.isEmpty()) item { Text(stringResource(R.string.live_feed_empty), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant) }
                items(feed.items, key = { it.key }) { i -> FeedLine(i) }
            }
            if (feed.result.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = cs.secondaryContainer, contentColor = cs.onSecondaryContainer) {
                    com.past9.phoneaos.ui.AgentText(feed.result, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text(stringResource(R.string.live_feed_open), style = MaterialTheme.typography.titleMedium) }
            TextButton(onClick = onEnd, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.live_end_session), color = cs.error) }
        }
    }
}

@Composable
private fun FeedLine(item: FeedItem) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (item.state) {
                FeedState.RUNNING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                FeedState.DONE -> Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), tint = cs.primary)
                FeedState.FAILED -> Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(18.dp), tint = cs.error)
                FeedState.NEEDS_YOU -> Icon(Icons.Rounded.PanTool, null, Modifier.size(18.dp), tint = cs.tertiary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (item.who.isNotEmpty()) Text(item.who, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            com.past9.phoneaos.ui.AgentText(item.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
