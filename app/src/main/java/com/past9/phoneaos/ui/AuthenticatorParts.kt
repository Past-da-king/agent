package com.past9.phoneaos.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import com.past9.phoneaos.R
import com.past9.phoneaos.auth.OtpAccount
import com.past9.phoneaos.auth.Totp
import com.past9.phoneaos.auth.VaultRow
import com.past9.phoneaos.ui.theme.AuthType
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.LocalExtra
import com.past9.phoneaos.ui.theme.Radius

/** One row on the Authenticator: a key on this phone, or an account that lives only in the computer's Vault. */
internal sealed interface AuthItem {
    val key: String; val title: String; val sub: String; val period: Int; val digits: Int

    data class Phone(val a: OtpAccount) : AuthItem {
        override val key get() = "p:" + a.id
        override val title get() = a.title
        override val sub get() = if (a.label.isBlank()) a.account else listOf(a.issuer, a.account).filter { it.isNotBlank() }.joinToString(" · ")
        override val period get() = a.period
        override val digits get() = a.digits
    }

    data class Vault(val r: VaultRow) : AuthItem {
        override val key get() = "v:" + r.ref
        override val title get() = r.title
        override val sub get() = r.account.takeIf { it.isNotBlank() && !r.title.contains(it) }.orEmpty()
        override val period get() = r.period
        override val digits get() = r.digits
    }
}

internal fun AuthItem.codeAt(now: Long): String = when (this) {
    is AuthItem.Phone -> a.code(now)
    is AuthItem.Vault -> r.codeAt(now)
}

internal fun AuthItem.nextAt(now: Long): String = when (this) {
    is AuthItem.Phone -> a.code(now + period * 1000L)
    is AuthItem.Vault -> if (now < r.expiresAt) r.nextCode else ""
}

internal fun AuthItem.remaining(now: Long): Int = when (this) {
    is AuthItem.Phone -> Totp.remaining(now, period)
    is AuthItem.Vault -> ((r.expiresAt(now) - now + 999L) / 1000L).toInt().coerceIn(0, period)
}

/** Animations off in the system settings: everything snaps. */
@Composable
internal fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

internal fun View.confirmHaptic() { performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP) }
internal fun View.rejectHaptic() { performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS) }

private val monogramShapes = listOf(
    MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Gem,
    MaterialShapes.Cookie7Sided, MaterialShapes.SoftBurst, MaterialShapes.Pentagon, MaterialShapes.Arch,
)

/** The service's first letter on its own expressive shape; the same name always gets the same shape and tone. */
@Composable
internal fun Monogram(name: String, size: Dp = 48.dp) {
    val cs = MaterialTheme.colorScheme
    val h = Math.floorMod(name.trim().lowercase().hashCode(), 1 shl 16)
    val shape = monogramShapes[h % monogramShapes.size].toShape()
    val (bg, fg) = if ((h / monogramShapes.size) % 2 == 0) cs.primaryContainer to cs.onPrimaryContainer else cs.secondaryContainer to cs.onSecondaryContainer
    Box(Modifier.size(size).clip(shape).background(bg), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase().ifBlank { "•" }, style = AuthType.monogram, color = fg)
    }
}

/**
 * The countdown: a ring that drains smoothly over each second, around a soft circle. In the last five seconds the ring
 * turns to the error tone and the circle morphs into a wavy cookie that ticks round, so "hurry" reads without reading.
 */
@Composable
internal fun CountdownRing(remaining: Int, period: Int, reduce: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val urgent = remaining in 1..5
    val frac = remember { Animatable(remaining / period.toFloat()) }
    LaunchedEffect(remaining, period) {
        val start = remaining / period.toFloat()
        val end = (remaining - 1).coerceAtLeast(0) / period.toFloat()
        if (reduce) { frac.snapTo(start); return@LaunchedEffect }
        // A new cycle refills with a spring; otherwise drain linearly through this second.
        if (start > frac.value + 0.05f) frac.animateTo(start, androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 400f))
        else frac.snapTo(start)
        frac.animateTo(end, tween(1000, easing = LinearEasing))
    }
    val urgentP by animateFloatAsState(if (urgent) 1f else 0f, MaterialTheme.motionScheme.slowSpatialSpec(), label = "urgent")
    val arc by animateColorAsState(if (urgent) cs.error else cs.primary, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "arc")
    val fill by animateColorAsState(if (urgent) cs.errorContainer else cs.primaryContainer, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "fill")
    val ink by animateColorAsState(if (urgent) cs.onErrorContainer else cs.onPrimaryContainer, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "ink")
    val spin by animateFloatAsState(if (urgent && !reduce) remaining * 40f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "spin")
    val morph = remember { Morph(MaterialShapes.Circle.unit(), MaterialShapes.Cookie9Sided.unit()) }
    val track = cs.surfaceContainerHighest
    Box(modifier.size(52.dp).clearAndSetSemantics {}.drawBehind {
        val w = 4.dp.toPx()
        val inset = w / 2
        val box = Size(size.width - w, size.height - w)
        drawArc(track, 0f, 360f, false, Offset(inset, inset), box, style = Stroke(w))
        drawArc(arc, -90f, 360f * frac.value, false, Offset(inset, inset), box, style = Stroke(w, cap = StrokeCap.Round))
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(38.dp).rotate(spin).clip(MorphShape(morph, urgentP)).background(fill))
        Text(remaining.toString(), style = AuthType.ringSeconds, color = ink)
    }
}

/**
 * An account card. The code is the hero (big, tabular, grouped 3+3); tap copies with a haptic and the card blooms into
 * the accent container for a moment; long-press or the ⋯ opens its sheet. Codes roll in from below when they change.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AccountCard(
    item: AuthItem, now: Long, copied: Boolean, highlight: Boolean, reduce: Boolean, revealed: String?,
    onCopy: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val locked = item is AuthItem.Vault && item.r.locked
    val code = if (locked) revealed.orEmpty() else item.codeAt(now)
    val remaining = item.remaining(now)
    val urgent = remaining in 1..5 && code.isNotEmpty()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    val bloom = copied || highlight
    val container by animateColorAsState(if (bloom) cs.primaryContainer else cs.surfaceContainerHigh, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "card")
    val corner by animateFloatAsState(if (bloom) Radius.xl.value else Radius.lg.value, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
    val digitsColor by animateColorAsState(when { copied -> cs.onPrimaryContainer; urgent -> cs.error; else -> cs.primary },
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "digits")
    val copyLabel = stringResource(R.string.auth_copy_label)
    val moreLabel = stringResource(R.string.auth_more, item.title)
    val spoken = if (code.isEmpty()) item.title else "${item.title}, ${code.toCharArray().joinToString(" ")}, " + stringResource(R.string.auth_seconds_left, remaining)
    Surface(color = container, contentColor = if (bloom) cs.onPrimaryContainer else cs.onSurface, shape = RoundedCornerShape(corner.dp),
        modifier = modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }) {
        Column(Modifier.combinedClickable(interactionSource = interaction, indication = ripple(), onClickLabel = copyLabel,
            onLongClickLabel = moreLabel, onClick = onCopy, onLongClick = onMore).semantics { contentDescription = spoken }
            .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Monogram(item.title, 44.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val line = item.sub
                    val sourceIcon = when {
                        item is AuthItem.Vault -> Icons.Rounded.Cloud
                        item is AuthItem.Phone && !item.a.synced -> Icons.Rounded.CloudUpload
                        else -> null
                    }
                    if (line.isNotBlank() || sourceIcon != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (sourceIcon != null) {
                            Icon(sourceIcon, null, Modifier.size(14.dp), tint = cs.onSurfaceVariant)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(line.ifBlank { stringResource(if (item is AuthItem.Vault) R.string.auth_from_vault else R.string.auth_waiting_sync) },
                            style = MaterialTheme.typography.bodySmall, color = if (bloom) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = onMore) { Icon(Icons.Rounded.MoreVert, moreLabel, tint = cs.onSurfaceVariant) }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp)) {
                Column(Modifier.weight(1f)) {
                    AnimatedContent(code, transitionSpec = {
                        if (reduce) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        else (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut())
                    }, label = "code") { c ->
                        Text(when {
                            c.isNotEmpty() -> Totp.group(c)
                            locked -> if (item.digits == 8) "•••• ••••" else "••• •••"
                            else -> if (item.digits == 8) "–––– ––––" else "––– –––"
                        }, style = AuthType.code, color = if (c.isEmpty()) cs.onSurfaceVariant.copy(alpha = 0.6f) else digitsColor, maxLines = 1)
                    }
                    val hint = when {
                        copied -> stringResource(R.string.auth_copied)
                        locked && code.isEmpty() -> stringResource(R.string.auth_tap_reveal)
                        code.isEmpty() -> stringResource(R.string.auth_refreshing)
                        urgent -> item.nextAt(now).takeIf { it.isNotEmpty() }?.let { stringResource(R.string.auth_next, Totp.group(it)) }.orEmpty()
                        else -> ""
                    }
                    AnimatedContent(hint, transitionSpec = { fadeIn(tween(if (reduce) 0 else 180)) togetherWith fadeOut(tween(if (reduce) 0 else 120)) }, label = "hint") { h ->
                        Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (h.isNotEmpty() && copied) { Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp), tint = cs.primary); Spacer(Modifier.width(6.dp)) }
                            if (h.isNotEmpty() && locked && !copied) { Icon(Icons.Rounded.Fingerprint, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant); Spacer(Modifier.width(6.dp)) }
                            Text(h, style = MaterialTheme.typography.labelLarge, color = if (copied) cs.primary else cs.onSurfaceVariant)
                        }
                    }
                }
                when {
                    copied -> Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        var shown by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { shown = true }
                        val pop by animateFloatAsState(if (shown) 1f else 0.4f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "pop")
                        Box(Modifier.size(44.dp).graphicsLayer { scaleX = pop; scaleY = pop }.clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primary), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Check, null, tint = cs.onPrimary)
                        }
                    }
                    locked && code.isEmpty() -> Box(Modifier.size(52.dp).clip(CircleShape).background(cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Lock, null, tint = cs.onSurfaceVariant)
                    }
                    code.isEmpty() -> Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        LoadingIndicator(Modifier.size(40.dp))
                    }
                    else -> CountdownRing(remaining, item.period, reduce)
                }
            }
        }
    }
}

/** The empty state's picture, made only of Material shapes: a burst, a clover, a cookie carrying the key, satellites. */
@Composable
internal fun AuthEmptyArt(reduce: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val extra = LocalExtra.current
    val turn = if (reduce) 0f else rememberInfiniteTransition(label = "art").animateFloat(0f, 360f, infiniteRepeatable(tween(60_000, easing = LinearEasing)), label = "turn").value
    val bob = if (reduce) 0f else rememberInfiniteTransition(label = "bob").animateFloat(-4f, 4f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "y").value
    Box(modifier.size(240.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(212.dp).rotate(turn).clip(MaterialShapes.SoftBurst.toShape()).background(cs.primaryContainer))
        Box(Modifier.size(128.dp).rotate(20f - turn * 0.5f).clip(MaterialShapes.Clover4Leaf.toShape()).background(cs.secondaryContainer))
        Box(Modifier.size(84.dp).graphicsLayer { translationY = bob * density }.clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primary), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Key, null, tint = cs.onPrimary, modifier = Modifier.size(40.dp))
        }
        Box(Modifier.align(Alignment.TopEnd).offset(x = (-12).dp, y = 10.dp).size(44.dp).clip(MaterialShapes.Pentagon.toShape()).background(extra.successContainer))
        Box(Modifier.align(Alignment.BottomStart).offset(x = 14.dp, y = (-24).dp).size(30.dp).clip(MaterialShapes.Gem.toShape()).background(cs.surfaceContainerHighest))
        Box(Modifier.align(Alignment.BottomEnd).offset(x = (-24).dp, y = (-18).dp).size(36.dp).rotate(-turn).clip(MaterialShapes.Sunny.toShape()).background(cs.inversePrimary))
    }
}

@Composable
internal fun AuthEmptyState(reduce: Boolean, onScan: () -> Unit, onManual: () -> Unit, onImport: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AuthEmptyArt(reduce)
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.auth_empty_title), style = MaterialTheme.typography.headlineMedium, color = cs.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.auth_empty_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth().height(64.dp), shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(24.dp)); Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.auth_scan_qr), style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(onClick = onManual, modifier = Modifier.fillMaxWidth().height(56.dp), shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Rounded.Keyboard, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.auth_enter_key), style = MaterialTheme.typography.titleSmall)
        }
        TextButton(onClick = onImport, modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.auth_import_google), style = MaterialTheme.typography.titleSmall)
        }
    }
}

/** Shown only when the optional lock is on: a morphing lock, one line, one big button. */
@Composable
internal fun AuthLockGate(reduce: Boolean, onUnlock: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val t = if (reduce) 0.5f else rememberInfiniteTransition(label = "lock").animateFloat(0f, 1f, infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "m").value
    val morph = remember { Morph(MaterialShapes.Cookie12Sided.unit(), MaterialShapes.Cookie6Sided.unit()) }
    Column(modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(132.dp).clip(MorphShape(morph, t)).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Lock, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.auth_locked_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.auth_locked_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        Button(onClick = onUnlock, modifier = Modifier.fillMaxWidth().height(64.dp), shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Rounded.Fingerprint, null); Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.auth_unlock), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** The eyebrow + loud title + quiet status line at the top of the list. */
@Composable
internal fun AuthHeader(count: Int, pending: Int) {
    val cs = MaterialTheme.colorScheme
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 4.dp, bottom = 16.dp)) {
        Text(stringResource(R.string.auth_eyebrow).uppercase(), style = Eyebrow, color = cs.primary)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.auth_title), style = AuthType.title, color = cs.onSurface)
        if (count > 0) {
            Spacer(Modifier.height(6.dp))
            val parts = listOfNotNull(res.getQuantityString(R.plurals.auth_count, count, count),
                stringResource(R.string.auth_status_offline).takeIf { pending == 0 },
                pending.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.auth_status_pending, it, it) })
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
    }
}
