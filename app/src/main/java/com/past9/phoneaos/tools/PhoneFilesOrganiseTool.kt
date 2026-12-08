package com.past9.phoneaos.tools

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * An agent tidies his phone's folders (8 Dec 2026: "agents must be able to organise phone folders"): make a folder,
 * move, rename, copy, delete. Deleting always asks him first, on a card with Delete and Keep, and says exactly what
 * goes. Lent to linked computers in the files group. Needs All files access; asks for it the first time.
 */
class PhoneFilesOrganiseTool(
    private val context: Context,
    private val root: () -> File = { Environment.getExternalStorageDirectory() },
    private val access: suspend (ToolContext) -> String? = { askForFilesAccess(context, it) },
) : Tool {
    override val spec = ToolSpec("phone_files_organise",
        "Organise files and folders on the user's phone storage: action mkdir (path), move (path, to), rename (path, name), copy (path, to), delete (path; asks the user on a card first; recursive true for a folder with things in it). Paths are relative to the phone's storage (Download/report.pdf, DCIM/Camera) or full (/storage/emulated/0/...). 'to' that is a folder (or ends in /) keeps the name. Never overwrites. Find paths with phone_files.",
        schema(listOf("action", "path"),
            "action" to enumOf("What to do", "mkdir", "move", "rename", "copy", "delete"),
            "path" to str("The file or folder, e.g. Download/IMG_0042.jpg"),
            "to" to str("For move and copy: the new path, or a folder to put it in"),
            "name" to str("For rename: the new name only"),
            "recursive" to bool("For delete: also a folder that is not empty")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        access(ctx)?.let { return it }
        val ops = PhoneFileOps(root())
        val path = input.optString("path")
        return try {
            when (input.optString("action").lowercase().trim()) {
                "mkdir" -> withContext(Dispatchers.IO) { ops.mkdir(path) }.also { ctx.activity(it, JSONObject().put("tool", "files")) }
                "move" -> {
                    val (a, b) = withContext(Dispatchers.IO) { ops.move(path, input.optString("to")) }
                    scan(a, b); "Moved ${ops.shown(a)} to ${ops.shown(b)}.".also { ctx.activity(it, JSONObject().put("tool", "files")) }
                }
                "rename" -> {
                    val (a, b) = withContext(Dispatchers.IO) { ops.rename(path, input.optString("name")) }
                    scan(a, b); "Renamed ${ops.shown(a)} to ${b.name}.".also { ctx.activity(it, JSONObject().put("tool", "files")) }
                }
                "copy" -> {
                    val (_, b) = withContext(Dispatchers.IO) { ops.copy(path, input.optString("to")) }
                    scan(b); "Copied to ${ops.shown(b)}.".also { ctx.activity(it, JSONObject().put("tool", "files")) }
                }
                "delete" -> {
                    val what = withContext(Dispatchers.IO) { ops.describe(path) }
                    // Never without him: the card says exactly what goes. No answer is a no.
                    val answer = ctx.ask("Delete $what from your phone? This can't be undone.", listOf("Delete", "Keep"))
                    if (answer?.trim()?.equals("Delete", ignoreCase = true) != true) return if (answer == null) "Not deleted: nobody answered the question on the phone." else "Not deleted: the user chose to keep $what."
                    val gone = withContext(Dispatchers.IO) { ops.delete(path, input.optBoolean("recursive")) }
                    scan(gone); "Deleted $what.".also { ctx.activity(it, JSONObject().put("tool", "files")) }
                }
                else -> "Say what to do: action mkdir, move, rename, copy or delete."
            }
        } catch (e: PhoneFileOps.Refused) {
            e.message.orEmpty()
        }
    }

    /** The gallery and other apps read files through Android's media index: tell it what moved, so they see it at once. */
    private fun scan(vararg files: File) {
        val paths = files.flatMap { f -> if (f.isDirectory) f.walkTopDown().filter { it.isFile }.take(500).map { it.path }.toList() else listOf(f.path) }
        if (paths.isNotEmpty()) runCatching { MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null) }
    }
}
