package com.past9.phoneaos.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.past9.phoneaos.remote.RemoteHub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import org.json.JSONArray

internal fun interface VaultCall {
    suspend fun call(method: String, args: List<String>): Any?
}

internal val LocalVaultCall = staticCompositionLocalOf<VaultCall?> { null }

/** Plain surfaces keep their existing typography and truncation unless a chip needs space. */
@Composable
internal fun AgentText(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified,
                       style: TextStyle = LocalTextStyle.current, maxLines: Int = Int.MAX_VALUE,
                       overflow: TextOverflow = TextOverflow.Clip, textAlign: androidx.compose.ui.text.style.TextAlign? = null) {
    if (VaultRef.contains(text)) Markdown(text, modifier, style, color)
    else Text(text, modifier, color = color, style = style, maxLines = maxLines, overflow = overflow, textAlign = textAlign)
}

@Composable
internal fun VaultLine(text: String, modifier: Modifier, style: TextStyle, color: Color,
                       format: @Composable (String) -> Unit = { Text(it, style = style, color = color) }) {
    val runs = remember(text) { VaultRef.split(text) }
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        runs.forEach { run ->
            when (run) {
                is VaultRef.Run.Key -> key(run.ref) { VaultChip(run.ref) }
                is VaultRef.Run.Plain -> if (run.text.isNotBlank()) format(run.text)
            }
        }
    }
}

private val LocalItems = compositionLocalOf<List<VaultItem>?> { null }

/** One metadata request for all references in the message, even as the reply streams. */
@Composable
internal fun VaultContent(content: @Composable () -> Unit) {
    val session by RemoteHub.session.collectAsState()
    val link = session?.state?.collectAsState()?.value
    val call = LocalVaultCall.current ?: remember(session, link) {
        session?.let { remote -> VaultCall { method, args -> remote.call(method, args) } }
    }
    key(call) {
        var items by remember { mutableStateOf<List<VaultItem>?>(null) }
        LaunchedEffect(call) {
            if (call != null) items = metadata(call)
        }
        CompositionLocalProvider(LocalVaultCall provides call, LocalItems provides items, content = content)
    }
}

@Composable
private fun VaultChip(ref: VaultRef) {
    val call = LocalVaultCall.current
    val items = LocalItems.current
    val item = remember(items, ref) { items?.let(ref::find) }
    var open by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { onPauseOrDispose { open = false } }
    val name = ref.label(item)
    val cs = MaterialTheme.colorScheme
    Surface(onClick = { open = true }, shape = MaterialTheme.shapes.small,
        color = cs.primaryContainer, contentColor = cs.onPrimaryContainer) {
        Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Key, "Show from Vault", Modifier.size(18.dp))
            Text(name, style = MaterialTheme.typography.labelLarge)
        }
    }
    if (open) VaultSheet(ref, call, item) { open = false }
}

private suspend fun metadata(call: VaultCall): List<VaultItem>? = try {
    withTimeoutOrNull(12_000) { VaultItem.read(call.call("vault.list", emptyList()) as JSONArray) }
} catch (e: CancellationException) { throw e } catch (_: Exception) { null }

/** A secure window owns the single displayed value. Dismissal cancels pending calls and
 * drops it. Copy requires a fresh grant and writes only to the phone clipboard. */
@Composable
private fun VaultSheet(ref: VaultRef, call: VaultCall?, initial: VaultItem?, close: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var shown by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var item by remember { mutableStateOf(initial) }
    LaunchedEffect(Unit) {
        if (call == null) { note = "Connect to your computer to open the Vault."; return@LaunchedEffect }
        val target = item ?: metadata(call)?.let(ref::find)
        if (target == null) { note = "Couldn’t find this item. Check the Vault on your computer."; return@LaunchedEffect }
        item = target
        if (!target.hasValue) { note = "No value saved"; return@LaunchedEffect }
        try {
            shown = phoneField(call, target, ref.fieldFor(target), "reveal") { payload, label ->
                context.signField(payload, label, "reveal")
            }
            delay(30_000)
            close()
        } catch (_: EnrolPhone) { note = "Set up phone confirmation in Settings › Vault on your computer." }
        catch (_: kotlinx.coroutines.TimeoutCancellationException) { note = "Vault timed out. Close and try again." }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { note = "Can’t show this item here. Open the Vault on your computer." }
    }
    AgentSheet(close, securePolicy = SecureFlagPolicy.SecureOn) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SheetHead(Icons.Rounded.Key, "Vault", ref.label(item))
            if (shown == null && note.isEmpty()) CircularProgressIndicator()
            shown?.let { value ->
                Text(value, Modifier.clearAndSetSemantics { contentDescription = "Vault value" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            }
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = close) { Text("Close") }
                val target = item
                if (shown != null && target != null && call != null) {
                    Button(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val value = phoneField(call, target, ref.fieldFor(target), "copy") { payload, label ->
                                    context.signField(payload, label, "copy")
                                }
                                context.copyField(value)
                                note = "Copied"
                            } catch (_: kotlinx.coroutines.TimeoutCancellationException) { note = "Vault timed out." }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { note = "Couldn’t copy this item." }
                            finally { busy = false }
                        }
                    }) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Copy")
                    }
                }
            }
        }
    }
}
