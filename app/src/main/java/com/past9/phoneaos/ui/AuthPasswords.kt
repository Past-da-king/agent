package com.past9.phoneaos.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.LocalExtra
import com.past9.phoneaos.ui.theme.Radius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A saved login from the computer's Vault (vault.login.list). Never carries the password. */
internal data class LoginRow(
    val id: String, val name: String, val host: String, val username: String,
    val hasPassword: Boolean, val hasTotp: Boolean, val locked: Boolean,
) {
    val title get() = name.ifBlank { host }.ifBlank { "Login" }
    fun matches(q: String) = name.contains(q, true) || host.contains(q, true) || username.contains(q, true)

    companion object {
        fun parse(a: JSONArray): List<LoginRow> = (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            LoginRow(o.optString("id"), o.optString("name"), o.optString("host"), o.optString("username"),
                o.optBoolean("hasPassword"), o.optBoolean("hasTotp"), o.optBoolean("locked"))
        }.filter { it.id.isNotBlank() }
    }
}

/** What the Passwords tab is showing. */
internal sealed interface LoginsState {
    data object Loading : LoginsState
    data object Offline : LoginsState
    data object OldComputer : LoginsState
    data class Ready(val rows: List<LoginRow>) : LoginsState
}

/** Logins live in memory for the process, so switching tabs or reopening is instant; the list refreshes behind it. */
internal object LoginsCache {
    @Volatile var rows: List<LoginRow>? = null
}

// ---- site icons -----------------------------------------------------------------------------------

/**
 * A site's own icon, fetched straight from that site (no third-party favicon service sees his list), cached on disk
 * for a month. Anything that fails falls back to the monogram.
 */
private object SiteIcons {
    private val memory = LruCache<String, Bitmap>(64)
    private val missing = HashSet<String>()

    fun cached(host: String): Bitmap? = memory.get(host)

    suspend fun load(context: Context, host: String): Bitmap? = withContext(Dispatchers.IO) {
        memory.get(host)?.let { return@withContext it }
        if (host.isBlank() || host in missing || !Regex("^[a-z0-9.-]+\\.[a-z]{2,}$").matches(host)) return@withContext null
        val dir = File(context.cacheDir, "site-icons").apply { mkdirs() }
        val file = File(dir, host.replace(Regex("[^a-z0-9.-]"), "_") + ".png")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < 30L * 86_400_000L
        if (fresh) BitmapFactory.decodeFile(file.path)?.let { memory.put(host, it); return@withContext it }
        val bitmap = listOf("https://$host/apple-touch-icon.png", "https://$host/favicon.ico").firstNotNullOfOrNull { fetch(it) }
        if (bitmap == null) { missing += host; return@withContext null }
        runCatching { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        memory.put(host, bitmap)
        bitmap
    }

    private fun fetch(url: String): Bitmap? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3_000; c.readTimeout = 3_000; c.instanceFollowRedirects = true
        c.setRequestProperty("Accept", "image/*")
        try {
            if (c.responseCode !in 200..299) return@runCatching null
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.size > 512_000) return@runCatching null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.takeIf { it.width >= 16 && it.height >= 16 }
        } finally { c.disconnect() }
    }.getOrNull()
}

/** The site's own icon on a soft tile, or its monogram while loading and when it has none. */
@Composable
internal fun SiteIcon(name: String, host: String, fetch: Boolean, size: Dp = 44.dp) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val icon by produceState(SiteIcons.cached(host), host, fetch) { if (fetch && value == null) value = SiteIcons.load(context.applicationContext, host) }
    AnimatedContent(icon, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "site-icon") { bmp ->
        if (bmp == null) Monogram(name, size)
        else Box(Modifier.size(size).clip(RoundedCornerShape(Radius.sm)).background(cs.surfaceContainerLowest), contentAlignment = Alignment.Center) {
            Image(bmp.asImageBitmap(), null, Modifier.size(size * 0.66f).clip(RoundedCornerShape(Radius.xs)), contentScale = ContentScale.Fit)
        }
    }
}

// ---- list ---------------------------------------------------------------------------------------

/** One login on the list: icon, site, account; a one-tap copy of the password at the end. */
@Composable
internal fun LoginCard(
    row: LoginRow, copied: Boolean, busy: Boolean, fetchIcons: Boolean,
    onOpen: () -> Unit, onCopyPassword: () -> Unit, modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    val container by animateColorAsState(if (copied) cs.primaryContainer else cs.surfaceContainerHigh, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "login")
    val sub = listOf(row.username, row.host.takeIf { !row.title.contains(it, true) }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
    Surface(onClick = onOpen, interactionSource = interaction, color = container, shape = RoundedCornerShape(Radius.lg),
        contentColor = if (copied) cs.onPrimaryContainer else cs.onSurface,
        modifier = modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            SiteIcon(row.title, row.host, fetchIcons)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (row.locked) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.Lock, stringResource(R.string.pw_locked_badge), Modifier.size(14.dp), tint = cs.onSurfaceVariant) }
                    if (row.hasTotp) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.Pin, stringResource(R.string.pw_has_code), Modifier.size(14.dp), tint = cs.onSurfaceVariant) }
                }
                AnimatedContent(if (copied) stringResource(R.string.pw_copied_password) else sub, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) }, label = "sub") { line ->
                    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (copied) cs.primary else cs.onSurfaceVariant)
                }
            }
            if (row.hasPassword) Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                when {
                    busy -> LoadingIndicator(Modifier.size(36.dp))
                    copied -> Box(Modifier.size(40.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primary), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Check, null, tint = cs.onPrimary)
                    }
                    else -> FilledTonalIconButton(onClick = onCopyPassword, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Password, stringResource(R.string.pw_copy_password_for, row.title))
                    }
                }
            }
        }
    }
}

/** Placeholder rows while the list arrives the first time: the shape of what is coming, softly pulsing. */
@Composable
internal fun LoginSkeleton(reduce: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val a = if (reduce) 0.6f else rememberInfiniteTransition(label = "sk").animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a").value
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(5) { i ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.lg)).background(cs.surfaceContainerHigh).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(Radius.sm)).background(cs.surfaceContainerHighest.copy(alpha = a)))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth(0.35f + (i % 3) * 0.15f).height(14.dp).clip(CircleShape).background(cs.surfaceContainerHighest.copy(alpha = a)))
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth(0.55f).height(10.dp).clip(CircleShape).background(cs.surfaceContainerHighest.copy(alpha = a * 0.7f)))
                }
            }
        }
    }
}

/** No logins, no computer, or a computer too old to answer: a picture made of Material shapes, one line, one action. */
@Composable
internal fun PasswordsEmpty(state: LoginsState, reduce: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val extra = LocalExtra.current
    val turn = if (reduce) 0f else rememberInfiniteTransition(label = "pw-art").animateFloat(0f, 360f, infiniteRepeatable(tween(60_000, easing = LinearEasing)), label = "turn").value
    val bob = if (reduce) 0f else rememberInfiniteTransition(label = "pw-bob").animateFloat(-4f, 4f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "y").value
    val (icon, title, body) = when (state) {
        LoginsState.Offline -> Triple(Icons.Rounded.CloudOff, R.string.pw_offline_title, R.string.pw_offline_body)
        LoginsState.OldComputer -> Triple(Icons.Rounded.SystemUpdate, R.string.pw_old_title, R.string.pw_old_body)
        else -> Triple(Icons.Rounded.Password, R.string.pw_empty_title, R.string.pw_empty_body)
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(196.dp).rotate(turn).clip(MaterialShapes.Cookie12Sided.toShape()).background(cs.secondaryContainer))
            Box(Modifier.size(120.dp).rotate(-turn * 0.5f).clip(MaterialShapes.Gem.toShape()).background(cs.tertiaryContainer))
            Box(Modifier.size(80.dp).graphicsLayer { translationY = bob * density }.clip(MaterialShapes.Cookie7Sided.toShape()).background(cs.primary), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = cs.onPrimary, modifier = Modifier.size(38.dp))
            }
            Box(Modifier.align(Alignment.TopStart).offset(x = 18.dp, y = 16.dp).size(36.dp).clip(MaterialShapes.Clover4Leaf.toShape()).background(extra.successContainer))
            Box(Modifier.align(Alignment.BottomEnd).offset(x = (-20).dp, y = (-14).dp).size(30.dp).rotate(turn).clip(MaterialShapes.Sunny.toShape()).background(cs.inversePrimary))
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(title), style = MaterialTheme.typography.headlineMedium, color = cs.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
        if (state != LoginsState.OldComputer) {
            Spacer(Modifier.height(24.dp))
            FilledTonalButton(onClick = onRetry, modifier = Modifier.height(56.dp), shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.pw_refresh), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

// ---- detail sheet -------------------------------------------------------------------------------

/**
 * One login, slid up: who it is, then the username and password each on their own row with copy, the password behind
 * an eye. Showing or copying the password asks for a fingerprint each time (the computer checks the signature).
 */
@Composable
internal fun LoginSheet(
    row: LoginRow, password: String?, busy: Boolean, copied: String?, fetchIcons: Boolean,
    onDismiss: () -> Unit, onCopyUsername: () -> Unit, onReveal: () -> Unit, onHide: () -> Unit, onCopyPassword: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SiteIcon(row.title, row.host, fetchIcons, 56.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(row.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (row.host.isNotBlank()) Text(row.host, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(24.dp))
            Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(Radius.lg)) {
                Column {
                    FieldRow(Icons.Rounded.Person, stringResource(R.string.pw_username), row.username.ifBlank { stringResource(R.string.pw_no_username) },
                        mono = false, dim = row.username.isBlank()) {
                        if (row.username.isNotBlank()) CopyButton(copied == "user", stringResource(R.string.pw_copy_username), onCopyUsername)
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = cs.outlineVariant.copy(alpha = 0.5f))
                    FieldRow(Icons.Rounded.Key, stringResource(R.string.pw_password),
                        if (!row.hasPassword) stringResource(R.string.pw_no_password) else password ?: "••••••••••",
                        mono = password != null, dim = !row.hasPassword) {
                        if (row.hasPassword) {
                            if (busy) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(32.dp)) }
                            else IconButton(onClick = if (password == null) onReveal else onHide) {
                                Icon(if (password == null) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    stringResource(if (password == null) R.string.pw_show else R.string.pw_hide), tint = cs.onSurfaceVariant)
                            }
                            CopyButton(copied == "pass", stringResource(R.string.pw_copy_password), onCopyPassword)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (row.locked) Icons.Rounded.Lock else Icons.Rounded.Fingerprint, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(if (row.locked) R.string.pw_locked_line else R.string.pw_fingerprint_line), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FieldRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, mono: Boolean, dim: Boolean, actions: @Composable RowScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = cs.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).semantics { contentDescription = label }) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            AnimatedContent(value, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) }, label = "value") { v ->
                Text(v, style = if (mono) MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 0.5.sp) else MaterialTheme.typography.titleMedium,
                    color = if (dim) cs.onSurfaceVariant else cs.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        actions()
    }
}

@Composable
private fun CopyButton(done: Boolean, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    FilledTonalIconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(),
        colors = if (done) IconButtonDefaults.filledTonalIconButtonColors(containerColor = cs.primary, contentColor = cs.onPrimary) else IconButtonDefaults.filledTonalIconButtonColors()) {
        AnimatedContent(done, label = "copy") { d -> Icon(if (d) Icons.Rounded.Check else Icons.Rounded.ContentCopy, label) }
    }
}

/** Codes | Passwords, the connected toggle pair at the top of the Authenticator. */
@Composable
internal fun AuthTabs(tab: Int, onTab: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        listOf(Icons.Rounded.Pin to R.string.pw_tab_codes, Icons.Rounded.Password to R.string.pw_tab_passwords).forEachIndexed { i, (icon, label) ->
            ToggleButton(tab == i, { onTab(i) }, modifier = Modifier.weight(1f).height(52.dp),
                shapes = if (i == 0) ButtonGroupDefaults.connectedLeadingButtonShapes() else ButtonGroupDefaults.connectedTrailingButtonShapes()) {
                Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** "3 in Passwords": a search that found nothing here but something in the other tab. */
@Composable
internal fun OtherTabHint(text: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
        AssistChip(onClick = onClick, label = { Text(text) }, leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50))
    }
}
