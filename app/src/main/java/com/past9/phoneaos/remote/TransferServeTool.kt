package com.past9.phoneaos.remote

import android.content.Context
import android.os.Environment
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.tools.PhoneFileOps
import com.past9.phoneaos.tools.askForFilesAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The phone's half of a PULL in the ONE file transfer (11 Dec 2026): a linked computer asks for chunk `index` of a
 * file on the phone and gets exactly that, with the whole file's name, size, sha256 and chunk count on index 0. It is
 * the same chunk frame as the push ([ReceiveFileTool]) the other way, so a pulled file is resumable by index and
 * checked against the same sha256 at the far end - and a 200 MB video is pulled in 256 KB pieces without a timeout.
 *
 * Nothing here is stateful on the phone: the far end keeps what it has, so a dropped link just asks again.
 */
object TransferSourceChunks {
    const val CHUNK = 256 * 1024

    data class Meta(val size: Long, val mtime: Long, val sha256: String, val total: Int)

    private val lock = Any()
    private val known = HashMap<String, Meta>()

    /** Tests start from nothing (a cached sha256 would hide a changed file). */
    fun clear() = synchronized(lock) { known.clear() }

    fun metaOf(f: File): Meta = synchronized(lock) {
        val path = f.canonicalPath
        val seen = known[path]
        if (seen != null && seen.size == f.length() && seen.mtime == f.lastModified()) return seen
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val total = if (f.length() == 0L) 1 else ((f.length() + CHUNK - 1) / CHUNK).toInt()
        Meta(f.length(), f.lastModified(), sha, total).also { known[path] = it }
    }

    /** One chunk (index 0 carries the whole file's facts), or `end` when the asker already has all of it. */
    fun read(f: File, index: Int): Served {
        if (!f.exists()) throw IllegalArgumentException("There is no file at ${f.path} on the phone.")
        if (f.isDirectory) throw IllegalArgumentException("${f.path} is a folder: pull its files one at a time.")
        if (index < 0) throw IllegalArgumentException("A chunk index starts at 0.")
        val meta = metaOf(f)
        if (index >= meta.total) return Served(true, index, ByteArray(0), meta, f.name)
        val offset = index.toLong() * CHUNK
        val length = minOf(CHUNK.toLong(), meta.size - offset).toInt()
        val bytes = ByteArray(maxOf(0, length))
        RandomAccessFile(f, "r").use { raf ->
            raf.seek(offset)
            raf.readFully(bytes)
        }
        return Served(false, index, bytes, meta, f.name)
    }

    /** What one ask answered: the whole file's facts, and its bytes unless it was the end. */
    data class Served(val end: Boolean, val index: Int, val bytes: ByteArray, val meta: Meta, val name: String) {
        fun toJson(encode: (ByteArray) -> String): String {
            val json = JSONObject().put("status", if (end) "end" else "chunk").put("index", index)
                .put("size", meta.size).put("sha256", meta.sha256).put("total", meta.total)
            if (end) return json.toString()
            return json.put("dataBase64", encode(bytes)).put("name", name).toString()
        }
    }
}

class TransferServeTool(
    private val context: Context,
    private val root: () -> File = { Environment.getExternalStorageDirectory() },
    private val access: suspend (ToolContext) -> String? = { askForFilesAccess(context, it) },
) : Tool {
    override val spec = ToolSpec(
        "transfer_serve",
        "The pull half of a file transfer: give a linked computer one 256 KB chunk of a file on this phone. The computer sends path and index; index 0 also answers the whole file's name, size, sha256 and chunk count, and an index past the end answers 'end'. A big file is pulled in pieces and resumes where it stopped.",
        schema(listOf("path", "index"),
            "path" to str("The file on the phone, e.g. Download/invoice.pdf or its full path"),
            "index" to JSONObject().put("type", "integer").put("description", "Zero-based chunk index"),
            "transferId" to str("The transfer this chunk belongs to (optional here: the asker keeps the progress)")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        access(ctx)?.let { return it }
        val ops = PhoneFileOps(root())
        val f = try { ops.resolve(input.optString("path")) } catch (e: PhoneFileOps.Refused) { return e.message.orEmpty() }
        if (!f.exists()) return "Nothing at ${ops.shown(f)} on the phone."
        val index = input.optInt("index", 0)
        if (index < 0) return "A chunk index starts at 0."
        return withContext(Dispatchers.IO) {
            runCatching {
                TransferSourceChunks.read(f, index).toJson { bytes ->
                    android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                }
            }.getOrElse { return@withContext "Couldn't read ${ops.shown(f)}: ${it.message}" }
        }
    }
}
