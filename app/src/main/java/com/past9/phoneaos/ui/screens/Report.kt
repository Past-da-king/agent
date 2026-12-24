package com.past9.phoneaos.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.SubScreen
import java.io.File
import com.past9.phoneaos.data.ChatDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R

internal data class ReportContent(val title: String, val body: String, val text: String)

internal fun readReport(meta: JSONObject, reports: File): ReportContent? {
    val title = (meta.opt("title") as? String).orEmpty().ifBlank { "Report" }
    val inline = meta.opt("markdown") as? String
    if (!inline.isNullOrBlank()) return ReportContent(title, inline, "# $title\n\n$inline\n")
    // Only phone-created reports have a local path. Never share an arbitrary path from a synced row.
    val file = File(meta.optString("path")).canonicalFile
    if (file.parentFile != reports.canonicalFile || !file.isFile) return null
    val text = file.readText()
    val heading = text.lineSequence().first().takeIf { it.startsWith("# ") }
    val body = if (heading == null) text else text.substringAfter("\n", "").trimStart()
    if (body.isBlank()) return null
    return ReportContent(heading?.removePrefix("# ")?.trim() ?: title, body, text)
}

@Composable
fun ReportScreen(id: Long, chat: ChatDao, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var attempt by remember(id) { mutableIntStateOf(0) }
    var loading by remember(id) { mutableStateOf(true) }
    var content by remember(id) { mutableStateOf<ReportContent?>(null) }
    LaunchedEffect(id, attempt) {
        loading = true
        content = withContext(Dispatchers.IO) {
            try {
                val row = chat.get(id)?.takeIf { it.kind == "report" } ?: return@withContext null
                readReport(JSONObject(row.meta), File(ctx.filesDir, "reports"))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        loading = false
    }
    ReportReader(content, loading, { attempt++ }, onBack)
}

@Composable
internal fun ReportReader(content: ReportContent?, loading: Boolean, retry: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val title = content?.title ?: stringResource(R.string.report_title)
    val text = content?.text.orEmpty()
    val body = content?.body.orEmpty()
    val words = remember(body) { body.split(Regex("\\s+")).count { it.isNotBlank() } }
    var note by remember { mutableStateOf<String?>(null) }
    val savedNote = stringResource(R.string.report_saved)
    SubScreen(title, stringResource(R.string.report_min_read, (words / 220).coerceAtLeast(1)), onBack, actions = {
        IconButton(onClick = {
            runCatching {
                val file = File(ctx.cacheDir, "report-${java.util.UUID.nameUUIDFromBytes(text.toByteArray())}.md")
                file.writeText(text)
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                val send = Intent(Intent.ACTION_SEND).setType("text/markdown").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { note = ctx.getString(R.string.report_share_failed, it.message) }
        }, enabled = content != null) { Icon(Icons.Rounded.Share, stringResource(R.string.report_share)) }
        IconButton(onClick = {
            note = runCatching {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, title.replace(Regex("[^A-Za-z0-9 ._-]"), "").ifBlank { "Report" } + ".md")
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/markdown")
                }
                val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no Downloads folder")
                ctx.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
                savedNote
            }.getOrElse { ctx.getString(R.string.report_save_failed, it.message) }
        }, enabled = content != null) { Icon(if (note == savedNote) Icons.Rounded.DownloadDone else Icons.Rounded.Download, stringResource(R.string.report_save)) }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = com.past9.phoneaos.ui.sidePad(20.dp)).padding(bottom = 48.dp)) {
            note?.let {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                }
            }
            if (loading) CircularProgressIndicator()
            else if (content == null) {
                Text(stringResource(R.string.report_gone), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = retry) { Text(stringResource(R.string.sub_try_again)) }
            } else Markdown(body, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
