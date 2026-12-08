package com.past9.phoneaos.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.tools.PhoneFileOps
import com.past9.phoneaos.tools.askForFilesAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * An agent on a linked computer takes a file FROM the phone (8 Dec 2026: "agents must be able to pull files from the
 * phone").
 *
 * Up to [DeviceTools.MAX_INLINE_FILE] (about 1.1 MB) the file goes back IN the answer as a file part ({ type: "file",
 * name, mime, size, data }, the desktop's device-file contract): the computer that asked, whichever it is, saves it in
 * its attachments/from-devices and gives its agent the path. A bigger file (up to [MAX_BYTES]) is uploaded to the
 * computer this phone is linked to with files.savePasted, the call that carries his own attachments, and the answer
 * says which computer has it and where. Beyond that it is refused with the reason rather than half sent. With look
 * true a picture also comes back small enough for the agent to see it.
 */
class PhoneFileGetTool(
    private val context: Context,
    private val session: () -> RemoteSession? = { RemoteHub.session.value },
    private val root: () -> File = { Environment.getExternalStorageDirectory() },
    private val access: suspend (ToolContext) -> String? = { askForFilesAccess(context, it) },
    private val upload: suspend (RemoteSession, File) -> JSONObject? = { s, f -> s.uploadFile(f) },
) : Tool {
    override val spec = ToolSpec("phone_file_get",
        "Take a file FROM the user's phone (its Download, DCIM, Documents, recordings, WhatsApp media...). Give its path (from phone_files: relative like Download/cv.pdf, or full). Up to 1 MB it comes back attached (you get its path); bigger, up to 20 MB, it is uploaded to the computer the phone is linked to. look true: a photo also comes back as a picture you can see.",
        schema(listOf("path"), "path" to str("The file on the phone, e.g. Download/invoice.pdf or DCIM/Camera/IMG_0042.jpg"), "look" to bool("For a photo: also show it to you")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        access(ctx)?.let { return it }
        val ops = PhoneFileOps(root())
        val f = try { ops.resolve(input.optString("path")) } catch (e: PhoneFileOps.Refused) { return e.message.orEmpty() }
        if (!f.exists()) return "Nothing at ${ops.shown(f)} on the phone. Find it with phone_files first."
        if (f.isDirectory) return "${ops.shown(f)} is a folder: take its files one at a time (phone_files lists them)."
        if (f.length() > MAX_BYTES) return "${ops.shown(f)} is ${PhoneFileOps.size(f.length())}: a file goes to a computer up to ${PhoneFileOps.size(MAX_BYTES)} for now. Ask the user to share it from the phone instead."
        if (f.length() <= DeviceTools.MAX_INLINE_FILE) {
            ctx.activity("Sent ${f.name} from the phone", JSONObject().put("tool", "files"))
            val line = "${ops.shown(f)} (${PhoneFileOps.size(f.length())}) from the phone, attached.\n[[file:${f.path}]]"
            val preview = if (input.optBoolean("look") && isPicture(f.name)) withContext(Dispatchers.IO) { preview(f) } else null
            return if (preview == null) line else "$line\n[[image:${preview.path}]]"
        }
        // Too big to go in the answer: up to the computer this phone is linked to, in one upload.
        val s = session() ?: return "The phone isn't linked to a computer right now, so there is nowhere to put the file."
        val saved = try { upload(s, f) } catch (e: Exception) { return "Couldn't send ${f.name} to the computer: ${e.message}" }
            ?: return "The computer didn't keep ${f.name}."
        val where = saved.optString("path")
        ctx.activity("Sent ${f.name} from the phone to ${s.answeringName()}", JSONObject().put("tool", "files"))
        val line = "${ops.shown(f)} (${PhoneFileOps.size(f.length())}) is too big to attach, so the phone uploaded it to ${s.answeringName()}, the computer it is linked to: $where"
        if (!input.optBoolean("look") || !isPicture(f.name)) return line
        val preview = withContext(Dispatchers.IO) { preview(f) } ?: return line
        return "$line\n[[image:${preview.path}]]"
    }

    private fun isPicture(name: String) = listOf(".jpg", ".jpeg", ".png", ".webp", ".heic").any { name.endsWith(it, ignoreCase = true) }

    /** A copy small enough to travel back as a picture (the whole photo already went up as a file). */
    private fun preview(f: File): File? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > PREVIEW_PX * 2) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = minOf(1f, PREVIEW_PX.toFloat() / maxOf(bmp.width, bmp.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val out = File(context.cacheDir, "pulled-previews/${f.nameWithoutExtension.take(40)}-${System.currentTimeMillis()}.jpg").apply { parentFile?.mkdirs() }
        out.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        out
    }.getOrNull()

    companion object {
        /** What one files.savePasted keeps on the computer (desktop MAX_ATTACHMENT_BYTES). */
        const val MAX_BYTES = 20L * 1024 * 1024
        const val PREVIEW_PX = 1280
    }
}
