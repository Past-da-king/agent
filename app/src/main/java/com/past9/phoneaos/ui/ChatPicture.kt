package com.past9.phoneaos.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A picture of the chat: [image] once it is decoded; [aspect] (width / height) at once, 0 when there is no picture. */
class ChatPicture(val image: ImageBitmap?, val aspect: Float)

/** The pictures decoded last, by path, size and date: scrolling back to one draws it at once. */
private val decoded = object : LruCache<String, ImageBitmap>(24 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = (value.width * value.height * 4 / 1024).coerceAtLeast(1)
}

/**
 * The picture at [path], decoded off the UI thread and no bigger than the screen needs. Decoding a full screenshot while
 * drawing held up the keyboard each time one came into view (31 Dec 2026). [key]: read again when the row changes.
 */
@Composable
fun rememberChatPicture(path: String, key: Any?): ChatPicture {
    val wide = LocalContext.current.resources.displayMetrics.widthPixels
    val file = remember(path, key) { java.io.File(path) }
    val id = remember(path, key, wide) { "$path|${file.length()}|${file.lastModified()}|$wide" }
    val bounds = remember(id) { BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { o -> runCatching { BitmapFactory.decodeFile(path, o) } } }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ChatPicture(null, 0f)
    // Null while it decodes; a file that has a size but no picture in it ends as "gone".
    var done by remember(id) { mutableStateOf(decoded.get(id)?.let { Result.success(it) }) }
    LaunchedEffect(id) {
        if (done == null) done = withContext(Dispatchers.IO) {
            runCatching { decodeFor(path, bounds.outWidth, wide)!!.also { decoded.put(id, it) } }
        }
    }
    return if (done?.isFailure == true) ChatPicture(null, 0f) else ChatPicture(done?.getOrNull(), bounds.outWidth.toFloat() / bounds.outHeight)
}

/** The smallest power-of-two reduction that is still at least [wide] pixels across. */
internal fun sampleFor(width: Int, wide: Int): Int { var s = 1; while (width / (s * 2) >= wide) s *= 2; return s }

private fun decodeFor(path: String, width: Int, wide: Int): ImageBitmap? =
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sampleFor(width, wide) })?.asImageBitmap()
