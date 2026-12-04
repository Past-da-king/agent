package com.past9.phoneaos.assist

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.past9.phoneaos.screen.Screens
import com.past9.phoneaos.voice.LiveSession
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Gemini Live's one look at the screen, taken only when something asked for it, through the phone's own assistant path
 * (the same one the side key uses, no screen sharing). Nothing is streamed: a picture arriving on its own makes the
 * model talk about it.
 *
 * Never when "read the screen" is off, never a banking or money app (the assistant's list and the background screen's),
 * never a protected window. Nothing is kept: each picture is deleted as soon as it has been shrunk.
 */
class LiveFrames(
    private val context: Context,
    private val session: () -> LiveSession?,
) {
    @Volatile private var lastOther = AssistHub.screen.value?.pkg?.takeIf { it != context.packageName }.orEmpty()

    /** One look he asked for. */
    sealed interface Look {
        data class Seen(val jpeg: ByteArray, val app: String, val words: String) : Look
        /** Why there is no picture, in words for the voice. */
        data class No(val why: String) : Look
    }

    /**
     * One fresh look. [send] puts the picture into the session: only while a tool call of Live's is open, so it is read
     * with that tool's answer and never starts a turn by itself.
     */
    suspend fun look(send: Boolean): Look {
        if (!AssistPrefs.readScreen(context)) return Look.No("\"Let the assistant read the screen\" is off in the assistant's settings.")
        val ctx = AssistScreenNow.captureFrame(context, asked = true)
            ?: return Look.No("The phone gave no picture. The agent must be the phone's digital assistant to see the screen.")
        val top = ctx.pkg
        if (top.isNotBlank() && top != context.packageName) lastOther = top
        val app = FrameGate.appToJudge(top, context.packageName, lastOther.ifBlank { AssistHub.screen.value?.pkg.orEmpty() })
        val label = if (app == top) ctx.label else ""
        return when (FrameGate.verdict(ctx, app, label) { p, l -> blocked(p, l) }) {
            FrameGate.Verdict.SEND -> {
                val f = encode(ctx.screenshot) ?: return Look.No("The picture could not be read.")
                if (send) session()?.takeIf { it.isReady }?.sendImage(f.base64, "image/jpeg")
                Look.Seen(f.jpeg, label.ifBlank { app }, ctx.text.take(1_500))
            }
            FrameGate.Verdict.PRIVATE -> { drop(ctx); Look.No("The screen is private right now (a banking or money app, or a protected window).") }
            FrameGate.Verdict.NOTHING -> { drop(ctx); Look.No("Nothing readable came back from the screen.") }
        }
    }

    private fun drop(ctx: ScreenContext) { ctx.screenshot.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } } }

    private fun blocked(pkg: String, label: String): Boolean =
        ScreenGuard.blocked(pkg, label) || runCatching { Screens.config(context).blocklist.blocked(pkg, label) != null }.getOrDefault(false)

    class Frame(val base64: String, val grid: IntArray, val jpeg: ByteArray)

    companion object {
        private const val TAG = "LiveFrames"
        const val LONG_SIDE = 768
        const val JPEG_QUALITY = 60

        /** Shrinks the picture at [path] to about [LONG_SIDE] px and a small brightness grid for the change check, and deletes the file. */
        fun encode(path: String): Frame? = runCatching {
            val f = File(path)
            val bmp = BitmapFactory.decodeFile(path) ?: return null
            f.delete()
            val scale = LONG_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
            val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val tiny = Bitmap.createScaledBitmap(small, FrameDiff.SIDE, FrameDiff.SIDE, true)
            val px = IntArray(FrameDiff.SIDE * FrameDiff.SIDE)
            tiny.getPixels(px, 0, FrameDiff.SIDE, 0, 0, FrameDiff.SIDE, FrameDiff.SIDE)
            val grid = IntArray(px.size) { FrameDiff.luma(px[it]) }
            val bytes = out.toByteArray()
            Frame(Base64.encodeToString(bytes, Base64.NO_WRAP), grid, bytes)
        }.getOrNull()
    }
}
