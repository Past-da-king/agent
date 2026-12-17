package com.past9.phoneaos.ui

import android.content.ClipboardManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.auth.AuthState
import com.past9.phoneaos.auth.Base32
import com.past9.phoneaos.auth.OtpAccount
import com.past9.phoneaos.auth.OtpAlgorithm
import com.past9.phoneaos.auth.OtpParse
import com.past9.phoneaos.auth.OtpUri
import com.past9.phoneaos.auth.Totp
import com.past9.phoneaos.ui.theme.AuthType
import com.past9.phoneaos.ui.theme.Eyebrow
import com.past9.phoneaos.ui.theme.Radius

internal fun clipboardText(context: android.content.Context): String? =
    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.ifBlank { null }

/** Scan (the hero), type a key, import from Google Authenticator, or paste a link. */
@Composable
internal fun AuthAddSheet(onDismiss: () -> Unit, onScan: () -> Unit, onManual: () -> Unit, onImport: () -> Unit, onPaste: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val hasClip = remember { context.getSystemService(ClipboardManager::class.java)?.hasPrimaryClip() == true }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.Add, stringResource(R.string.auth_add_eyebrow), stringResource(R.string.auth_add_title), shape = MaterialShapes.Clover4Leaf)
            Spacer(Modifier.height(24.dp))
            Surface(onClick = onScan, shape = RoundedCornerShape(Radius.lg), color = cs.primary, contentColor = cs.onPrimary, modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp)) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(64.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.onPrimary), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.QrCodeScanner, null, tint = cs.primary, modifier = Modifier.size(32.dp))
                    }
                    Spacer(Modifier.width(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.auth_scan_qr), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(R.string.auth_scan_line), style = MaterialTheme.typography.bodyMedium, color = cs.onPrimary.copy(alpha = 0.85f))
                    }
                    Icon(ChevronEnd, null)
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceRow(SheetChoice("manual", stringResource(R.string.auth_enter_key), stringResource(R.string.auth_enter_key_line), Icons.Rounded.Keyboard)) { onManual() }
                ChoiceRow(SheetChoice("import", stringResource(R.string.auth_import_google), stringResource(R.string.auth_import_google_line), Icons.Rounded.SwapHoriz)) { onImport() }
                if (hasClip) ChoiceRow(SheetChoice("paste", stringResource(R.string.auth_paste_link), stringResource(R.string.auth_paste_link_line), Icons.Rounded.ContentPaste)) { onPaste() }
            }
        }
    }
}

/**
 * Type a key by hand: service, account, the key (validated as Base32 while typing, with paste), a live code preview to
 * compare with the site, and the rarely needed digits, period and algorithm folded under Advanced. A pasted
 * otpauth:// link fills everything in.
 */
@Composable
internal fun AuthManualSheet(now: Long, reduce: Boolean, onDismiss: () -> Unit, onAdd: (OtpAccount) -> Unit, onLink: (String) -> Unit, initial: String? = null) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    var issuer by remember { mutableStateOf("") }
    var account by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var digits by remember { mutableIntStateOf(6) }
    var period by remember { mutableStateOf("30") }
    var custom by remember { mutableStateOf("") }
    var algorithm by remember { mutableStateOf(OtpAlgorithm.SHA1) }
    var advanced by remember { mutableStateOf(false) }
    var fromLink by remember { mutableStateOf(false) }

    fun take(text: String) {
        if (!OtpUri.isOtp(text)) { secret = text; fromLink = false; return }
        if (text.trim().startsWith("otpauth-migration://", true)) { onLink(text); return }
        val a = (OtpUri.parse(text) as? OtpParse.Ok)?.accounts?.singleOrNull()
        if (a == null) { secret = text; return }
        issuer = a.issuer; account = a.account; secret = Base32.encode(a.secret).chunked(4).joinToString(" ")
        digits = a.digits; algorithm = a.algorithm
        if (a.period == 30 || a.period == 60) period = a.period.toString() else { period = "other"; custom = a.period.toString() }
        advanced = a.digits != 6 || a.period != 30 || a.algorithm != OtpAlgorithm.SHA1
        fromLink = true
    }

    remember { initial?.let { take(it) } }
    val key = remember(secret) { Base32.decode(secret) }
    val periodS = (if (period == "other") custom.toIntOrNull() else period.toIntOrNull())?.takeIf { it in 1..3600 }
    val valid = key != null && periodS != null && (issuer.isNotBlank() || account.isNotBlank())
    AppSheet(Icons.Rounded.Keyboard, stringResource(R.string.auth_manual_eyebrow), stringResource(R.string.auth_manual_title), onDismiss,
        primary = stringResource(R.string.auth_add), primaryEnabled = valid, shape = MaterialShapes.Gem, onPrimary = {
            if (key != null) onAdd(OtpAccount(java.util.UUID.randomUUID().toString(), issuer.trim(), account.trim(), key, algorithm, digits, periodS ?: 30, addedAt = System.currentTimeMillis()))
        }) {
        SheetField(issuer, { issuer = it }, stringResource(R.string.auth_field_issuer), stringResource(R.string.auth_field_issuer_hint), singleLine = true,
            keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
        Spacer(Modifier.height(16.dp))
        SheetField(account, { account = it }, stringResource(R.string.auth_field_account), stringResource(R.string.auth_field_account_hint), singleLine = true,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false))
        Spacer(Modifier.height(16.dp))
        SheetField(secret, { take(it) }, stringResource(R.string.auth_field_secret), stringResource(R.string.auth_field_secret_hint), singleLine = true, mono = true,
            keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val (icon, line, tone) = when {
                secret.isBlank() -> Triple(null, "", cs.onSurfaceVariant)
                key != null -> Triple(Icons.Rounded.CheckCircle, if (fromLink) stringResource(R.string.auth_key_link_filled) else stringResource(R.string.auth_key_ok, key.size * 8), cs.primary)
                else -> Triple(Icons.Rounded.ErrorOutline, stringResource(R.string.auth_key_bad), cs.error)
            }
            if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = tone); Spacer(Modifier.width(6.dp)) }
            Text(line, style = MaterialTheme.typography.bodySmall, color = tone, modifier = Modifier.weight(1f))
            AssistChip(onClick = { clipboardText(context)?.let { take(it) } }, label = { Text(stringResource(R.string.auth_paste)) },
                leadingIcon = { Icon(Icons.Rounded.ContentPaste, null, Modifier.size(18.dp)) }, shape = RoundedCornerShape(50))
        }
        AnimatedVisibility(key != null && periodS != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            if (key != null && periodS != null) Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                Row(Modifier.padding(start = 20.dp, end = 14.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.auth_preview).uppercase(), style = Eyebrow, color = cs.onSurfaceVariant)
                        Text(Totp.group(Totp.code(key, now, periodS, digits, algorithm)), style = AuthType.code, color = cs.primary)
                    }
                    CountdownRing(Totp.remaining(now, periodS), periodS, reduce)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val turn by animateFloatAsState(if (advanced) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "adv")
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { advanced = !advanced }.heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Tune, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.auth_advanced), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.ExpandMore, null, Modifier.rotate(turn), tint = cs.onSurfaceVariant)
        }
        AnimatedVisibility(advanced, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ChoiceChips(listOf(6, 7, 8).map { Triple(it.toString(), it.toString(), null) }, digits.toString(), { digits = it.toInt() }, stringResource(R.string.auth_digits))
                ChoiceChips(listOf(Triple("30", stringResource(R.string.auth_period_s, 30), null), Triple("60", stringResource(R.string.auth_period_s, 60), null),
                    Triple("other", stringResource(R.string.auth_period_other), null)), period, { period = it }, stringResource(R.string.auth_period))
                if (period == "other") SheetField(custom, { v -> custom = v.filter { it.isDigit() }.take(4) }, stringResource(R.string.auth_period_custom), "45", singleLine = true,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
                ChoiceChips(OtpAlgorithm.entries.map { Triple(it.name, it.name.replace("SHA", "SHA-"), null) }, algorithm.name,
                    { algorithm = OtpAlgorithm.valueOf(it) }, stringResource(R.string.auth_algorithm))
            }
        }
    }
}

/** Rename or remove one account; removal asks once more, in the same sheet. */
@Composable
internal fun AuthAccountSheet(item: AuthItem, onDismiss: () -> Unit, onRename: (String) -> Unit, onRemove: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var name by remember(item.key) { mutableStateOf(item.title) }
    var confirming by remember { mutableStateOf(false) }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 24.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Monogram(item.title, 56.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.auth_account_eyebrow).uppercase(), style = Eyebrow, color = cs.primary)
                    Text(item.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2)
                    if (item.sub.isNotBlank()) Text(item.sub, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1)
                }
            }
            Spacer(Modifier.height(20.dp))
            val (whereIcon, where) = when {
                item is AuthItem.Vault -> Icons.Rounded.Cloud to stringResource(R.string.auth_where_vault)
                item is AuthItem.Phone && item.a.synced -> Icons.Rounded.CloudDone to stringResource(R.string.auth_where_phone)
                else -> Icons.Rounded.CloudUpload to stringResource(R.string.auth_where_phone_pending)
            }
            Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    InfoLine(whereIcon, where)
                    val alg = (item as? AuthItem.Phone)?.a?.algorithm?.name?.replace("SHA", "SHA-") ?: "TOTP"
                    InfoLine(Icons.Rounded.Timer, stringResource(R.string.auth_details, alg, item.digits, item.period))
                    if (item is AuthItem.Vault) InfoLine(Icons.Rounded.Fingerprint, stringResource(R.string.auth_vault_needs_finger))
                }
            }
            Spacer(Modifier.height(20.dp))
            AnimatedContent(confirming, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "confirm") { sure ->
                if (!sure) Column {
                    SheetField(name, { name = it }, stringResource(R.string.auth_field_name), item.title, singleLine = true,
                        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { onRename(name.trim()) }, enabled = name.isNotBlank() && name.trim() != item.title,
                        modifier = Modifier.fillMaxWidth().height(60.dp), shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.auth_save_name), style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { confirming = true }, modifier = Modifier.fillMaxWidth().height(56.dp), shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error)) {
                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.auth_remove), style = MaterialTheme.typography.titleSmall)
                    }
                } else Surface(color = cs.errorContainer, contentColor = cs.onErrorContainer, shape = MaterialTheme.shapes.large) {
                    Column(Modifier.padding(20.dp)) {
                        Text(stringResource(R.string.auth_remove_title, item.title), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.auth_remove_body), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(18.dp))
                        Button(onClick = onRemove, modifier = Modifier.fillMaxWidth().height(60.dp), shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError)) {
                            Text(stringResource(R.string.auth_remove_confirm), style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { confirming = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.auth_keep), style = MaterialTheme.typography.titleSmall, color = cs.onErrorContainer)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoLine(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The optional lock (off by default), how keys are kept, and the sync queue. */
@Composable
internal fun AuthSettingsSheet(state: AuthState, onLock: (Boolean) -> Unit, onSync: () -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val res = LocalContext.current.resources
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            SheetHead(Icons.Rounded.Tune, stringResource(R.string.auth_settings_eyebrow), stringResource(R.string.auth_settings_title), shape = MaterialShapes.Sunny)
            Spacer(Modifier.height(24.dp))
            Surface(onClick = { onLock(!state.lockOn) }, color = if (state.lockOn) cs.primaryContainer else cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconTile(Icons.Rounded.Fingerprint)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.auth_lock_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.auth_lock_line), style = MaterialTheme.typography.bodySmall, color = if (state.lockOn) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(state.lockOn, onLock, thumbContent = if (state.lockOn) { { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) } } else null)
                }
            }
            Spacer(Modifier.height(10.dp))
            Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.pending > 0) {
                        IconTile(Icons.Rounded.CloudUpload)
                        Spacer(Modifier.width(14.dp))
                        Text(res.getQuantityString(R.plurals.auth_status_pending, state.pending, state.pending).replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        FilledTonalButton(onClick = onSync, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.auth_sync_now)) }
                    } else {
                        IconTile(Icons.Rounded.CloudDone)
                        Spacer(Modifier.width(14.dp))
                        Text(stringResource(R.string.auth_synced_all), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Surface(color = cs.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp)) {
                    IconTile(Icons.Rounded.Shield)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.auth_safe_title), style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(R.string.auth_safe_line), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().height(60.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.auth_done), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun IconTile(icon: ImageVector) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.size(40.dp).clip(MaterialTheme.shapes.small).background(cs.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = cs.onSecondaryContainer)
    }
}
