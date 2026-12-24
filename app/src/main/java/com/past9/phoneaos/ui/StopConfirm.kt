package com.past9.phoneaos.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable

/**
 * Asked before anything running is stopped: a stray swipe or tap must never end a helper's work. A slide-up sheet that
 * names what stops. Stateless, so a screenshot test can draw it under [LocalSheetPreview].
 */
@Composable
fun StopConfirmSheet(eyebrow: String, title: String, line: String, confirm: String, cancel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmSheet(icon = Icons.Rounded.Stop, eyebrow = eyebrow, title = title, line = line, confirm = confirm, onConfirm = onConfirm, onDismiss = onDismiss, cancel = cancel, destructive = true)
}
