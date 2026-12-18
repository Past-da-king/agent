package com.past9.phoneaos.remote

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.system.AndroidPhone
import org.json.JSONObject
import java.io.File

class ReceiveFileTool(private val context: Context) : Tool {
    override val spec = ToolSpec("receive_file", "Send a file to this phone. Best for anything big (an APK, a video): give url, and the phone fetches it itself in the background, resuming after a dropped network, so nothing has to pass through your tool calls. url is an https address, or a path on the computer this phone is linked to (a file in a project folder or one named in the chat). Call again with the same transferId to see how far it got (status downloading, received or failed). Small files can still go in ordered base64 chunks: transferId, index and dataBase64; index 0 also includes name, size, sha256 and total. Resume at nextIndex.",
        schema(listOf("transferId"),
            "transferId" to str("Stable unique transfer ID"),
            "url" to str("Fetch the file from here instead of chunks: https://... or a path on the linked computer"),
            "index" to JSONObject().put("type", "integer").put("description", "Zero-based chunk index"),
            "total" to JSONObject().put("type", "integer").put("description", "Number of chunks, required on first chunk"),
            "dataBase64" to str("Base64 encoded chunk, at most 1 MiB decoded"),
            "name" to str("File name, required on first chunk (with url: optional, taken from the address)"),
            "size" to JSONObject().put("type", "integer").put("description", "Total bytes, required on first chunk"),
            "sha256" to str("SHA-256 hex digest, required on first chunk (with url: optional, checked when given)")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("transferId")
        // A file the phone fetches itself (18 Dec 2026): a helper's tool calls are cut at about 12 KB, so a 50 MB APK
        // in base64 chunks through a helper never arrived. With a url nothing passes through the agent at all.
        if (input.optString("url").isNotBlank() || (!input.has("dataBase64") && UrlReceives.known(id))) {
            return UrlReceives.start(context, id, input.optString("url"), input.optString("name").ifBlank { null },
                input.optString("sha256").ifBlank { null }, ::save) { name, file -> card(name, file) }
        }
        if (!input.has("dataBase64")) return "Give url (the phone fetches the file itself) or dataBase64 chunks."
        val data = android.util.Base64.decode(input.getString("dataBase64"), android.util.Base64.DEFAULT)
        val store = ReceiveFileStore(File(context.cacheDir, "received-transfers"), ::save)
        val result = store.accept(input.getString("transferId"), input.getInt("index"),
            if (input.has("total")) input.getInt("total") else null, data,
            if (input.has("name")) input.getString("name") else null,
            if (input.has("size")) input.getLong("size") else null,
            if (input.has("sha256")) input.getString("sha256") else null)
        // Only when this chunk finished the file: a repeat of the last chunk (its answer was lost) reports "received"
        // again without a name, and must not put a second card in the chat.
        if (result.status == "received" && result.name != null) {
            // The same card the chat draws for any file handed over (7 Dec 2026): a file that only lands in
            // Downloads is a file he never sees.
            card(result.name ?: input.optString("name").ifBlank { "file" })
        }
        return JSONObject().put("status", result.status).put("bytes", result.bytes)
            .apply { result.path?.let { put("path", it) }; result.nextIndex?.let { put("nextIndex", it) } }.toString()
    }

    /** The card in the chat he is looking at, for a file that just landed. */
    private suspend fun card(name: String, @Suppress("UNUSED_PARAMETER") file: File? = null) {
        runCatching {
            val source = File(context.filesDir, "received/" + name.replace(Regex("[\\\\/]"), "_"))
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            // Into the chat he is looking at: the linked computer's copy while linked (8 Dec 2026: the card went into
            // the phone's own database, which the chat does not show while the phone is linked).
            if (source.exists()) FileCards.added(RemoteHub.session.value?.db ?: App.graph(context).db, source, name, mime, "")
        }
    }

    private fun save(name: String, file: File): String {
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        val uri: Uri = if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Downloads is not available")
            try {
                resolver.openOutputStream(target)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("Cannot write to Downloads")
                resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { resolver.delete(target, null, null); throw e }
            target
        } else {
            val target = File(context.filesDir, "downloads/linked/" + name).apply { parentFile?.mkdirs() }
            file.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
            FileProvider.getUriForFile(context, "${context.packageName}.files", target)
        }
        runCatching { FileCards.copy(context, name, file) }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(context, uri.hashCode(), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = NotificationCompat.Builder(context, AndroidPhone.CH_MESSAGES)
            .setSmallIcon(com.past9.phoneaos.system.Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
            .setContentTitle(name).setContentText(context.getString(com.past9.phoneaos.R.string.link_saved_downloads))
            .setContentIntent(pi).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(context).notify(uri.hashCode(), notice) }
        return uri.toString()
    }
}
